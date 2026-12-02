package com.refermate.attribution

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface RefermateStorageReadResult {
    data class Found(val value: String) : RefermateStorageReadResult
    data object NotFound : RefermateStorageReadResult
    data object Unavailable : RefermateStorageReadResult
}

interface RefermateAttributionStorage {
    fun read(): RefermateStorageReadResult
    fun write(value: String): Boolean
    fun remove(): Boolean
}

class InMemoryAttributionStorage(initial: String? = null) : RefermateAttributionStorage {
    @Volatile
    var unavailable: Boolean = false

    @Volatile
    private var stored: String? = initial

    @Synchronized
    override fun read(): RefermateStorageReadResult {
        if (unavailable) return RefermateStorageReadResult.Unavailable
        val value = stored ?: return RefermateStorageReadResult.NotFound
        return RefermateStorageReadResult.Found(value)
    }

    @Synchronized
    override fun write(value: String): Boolean {
        if (unavailable) return false
        stored = value
        return true
    }

    @Synchronized
    override fun remove(): Boolean {
        if (unavailable) return false
        stored = null
        return true
    }
}

sealed interface PlayInstallReferrerResult {
    /** Google Play returned a referrer string (may or may not contain `rm_click`). */
    data class Ok(val referrer: String?) : PlayInstallReferrerResult

    /** Terminal unavailability (`FEATURE_NOT_SUPPORTED`, `DEVELOPER_ERROR`, `PERMISSION_ERROR`). */
    data object TerminalUnavailable : PlayInstallReferrerResult

    /** Transient unavailability (`SERVICE_UNAVAILABLE`, `SERVICE_DISCONNECTED`, IO error). */
    data object TransientError : PlayInstallReferrerResult
}

fun interface PlayInstallReferrerProvider {
    suspend fun readReferrer(): PlayInstallReferrerResult
}

data class RefermateAttributionSnapshot(
    val clickId: String?,
    val captureMethod: RefermateCaptureMethod?,
    val matchConfidence: RefermateMatchConfidence?,
    val playChecked: Boolean,
)

data class RefermateSyncContext(
    val clickId: String,
    val platform: String = "android",
    val captureMethod: RefermateCaptureMethod?,
    val matchConfidence: RefermateMatchConfidence?,
)

enum class RefermateSyncResult {
    ACKNOWLEDGED,
    SKIPPED,
    FAILED,
}

data class RefermateAttributionConfiguration(
    val allowTest: Boolean = true,
)

class RefermateAttributionClient(
    private val storage: RefermateAttributionStorage,
    private val configuration: RefermateAttributionConfiguration = RefermateAttributionConfiguration(),
    private val installTimeProvider: () -> Long? = { null },
    private val playReferrerProvider: PlayInstallReferrerProvider? = null,
) {
    private val mutex = Mutex()
    private var hasReconciledInstall = false
    private var cachedObservedInstallMs: Long? = null
    private var captureRevision: Long = 0L
    private var pendingPlayReferrer: CompletableDeferred<String?>? = null

    suspend fun captureUrl(rawUrl: String?): String? {
        val clickId = RefermateClickParser.extractClickFromUrl(rawUrl, configuration.allowTest)
            ?: return null
        return mutex.withLock {
            val current = readReconciledStateLocked() ?: return@withLock null
            val updated = current.copy(
                click = clickId,
                captureMethod = RefermateCaptureMethod.DEEP_LINK,
                matchConfidence = RefermateMatchConfidence.DETERMINISTIC,
            )
            if (!storage.write(updated.encode())) return@withLock null
            captureRevision += 1L
            clickId
        }
    }

    suspend fun capturePlayInstallReferrer(): String? {
        val provider = playReferrerProvider ?: return null
        val deferredToAwait: CompletableDeferred<String?>
        var isOwner = false

        mutex.withLock {
            val existing = pendingPlayReferrer
            if (existing != null) {
                deferredToAwait = existing
            } else {
                val state = readReconciledStateLocked() ?: return null
                if (state.playChecked || (state.click != null && state.matchConfidence == RefermateMatchConfidence.DETERMINISTIC)) {
                    return state.click
                }
                val created = CompletableDeferred<String?>()
                pendingPlayReferrer = created
                deferredToAwait = created
                isOwner = true
            }
        }

        if (!isOwner) {
            return deferredToAwait.await()
        }

        return try {
            val result = provider.readReferrer()
            val captured = mutex.withLock {
                val latest = readReconciledStateLocked() ?: return@withLock null
                when (result) {
                    is PlayInstallReferrerResult.Ok -> {
                        val parsed = RefermateClickParser.parsePlayInstallReferrerClick(
                            result.referrer,
                            configuration.allowTest,
                        )
                        // Never overwrite an already-captured deterministic deep link.
                        val shouldWriteClick =
                            parsed != null &&
                                (latest.click == null || latest.matchConfidence != RefermateMatchConfidence.DETERMINISTIC)
                        val updated = if (shouldWriteClick) {
                            latest.copy(
                                click = parsed,
                                captureMethod = RefermateCaptureMethod.PLAY_REFERRER,
                                matchConfidence = RefermateMatchConfidence.DETERMINISTIC,
                                playChecked = true,
                            )
                        } else {
                            latest.copy(playChecked = true)
                        }
                        if (storage.write(updated.encode()) && shouldWriteClick) {
                            captureRevision += 1L
                        }
                        updated.click
                    }

                    PlayInstallReferrerResult.TerminalUnavailable -> {
                        if (!latest.playChecked) {
                            storage.write(latest.copy(playChecked = true).encode())
                        }
                        latest.click
                    }

                    PlayInstallReferrerResult.TransientError -> {
                        // Leave `playChecked = false` so a subsequent launch can retry.
                        latest.click
                    }
                }
            }
            deferredToAwait.complete(captured)
            captured
        } catch (t: Throwable) {
            deferredToAwait.complete(null)
            throw t
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    if (pendingPlayReferrer === deferredToAwait) {
                        pendingPlayReferrer = null
                    }
                }
            }
        }
    }

    suspend fun getAttributionState(): RefermateAttributionSnapshot {
        val pending = mutex.withLock { pendingPlayReferrer }
        pending?.await()
        return mutex.withLock {
            val state = readReconciledStateLocked() ?: StoredAttributionState.EMPTY
            RefermateAttributionSnapshot(
                clickId = state.click,
                captureMethod = state.captureMethod,
                matchConfidence = state.matchConfidence,
                playChecked = state.playChecked,
            )
        }
    }

    suspend fun getClickId(): String? = getAttributionState().clickId

    suspend fun syncClickId(handler: suspend (RefermateSyncContext) -> Boolean): RefermateSyncResult {
        val pending = mutex.withLock { pendingPlayReferrer }
        pending?.await()
        val (context, revisionAtStart) = mutex.withLock {
            val state = readReconciledStateLocked() ?: return RefermateSyncResult.SKIPPED
            val clickId = state.click ?: return RefermateSyncResult.SKIPPED
            Pair(
                RefermateSyncContext(
                    clickId = clickId,
                    platform = "android",
                    captureMethod = state.captureMethod,
                    matchConfidence = state.matchConfidence,
                ),
                captureRevision,
            )
        }

        val accepted = try {
            handler(context)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            false
        }
        if (!accepted) return RefermateSyncResult.FAILED

        mutex.withLock {
            if (captureRevision == revisionAtStart) {
                val latest = readReconciledStateLocked()
                if (latest != null && latest.click == context.clickId) {
                    storage.write(
                        latest.copy(
                            click = null,
                            captureMethod = null,
                            matchConfidence = null,
                        ).encode(),
                    )
                }
            }
        }
        return RefermateSyncResult.ACKNOWLEDGED
    }

    private fun readReconciledStateLocked(): StoredAttributionState? {
        val raw = when (val read = storage.read()) {
            is RefermateStorageReadResult.Found -> read.value
            RefermateStorageReadResult.NotFound -> null
            RefermateStorageReadResult.Unavailable -> return null
        }

        var state = StoredAttributionState.decode(raw, configuration.allowTest)

        if (!hasReconciledInstall) {
            val observedInstallMs = installTimeProvider()?.takeIf { it > 0L }
            cachedObservedInstallMs = observedInstallMs
            val storedInstallMs = state.installTimeMs
            if (observedInstallMs != null && storedInstallMs != null && kotlin.math.abs(observedInstallMs - storedInstallMs) > 1_000L) {
                val reset = StoredAttributionState(
                    click = null,
                    captureMethod = null,
                    matchConfidence = null,
                    installTimeMs = observedInstallMs,
                    iosDeferredChecked = false,
                    iosProbabilisticChecked = false,
                    playChecked = false,
                )
                // Only advance `hasReconciledInstall` after reset persists cleanly.
                if (!storage.write(reset.encode())) return null
                state = reset
                hasReconciledInstall = true
            } else {
                if (observedInstallMs != null && storedInstallMs == null) {
                    state = state.copy(installTimeMs = observedInstallMs)
                    if (raw != null && !storage.write(state.encode())) return null
                }
                hasReconciledInstall = true
            }
        } else if (state.installTimeMs == null && cachedObservedInstallMs != null) {
            state = state.copy(installTimeMs = cachedObservedInstallMs)
        }

        return state
    }
}

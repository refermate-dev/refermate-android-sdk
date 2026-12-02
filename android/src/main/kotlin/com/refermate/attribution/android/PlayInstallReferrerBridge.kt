package com.refermate.attribution.android

import android.content.Context
import com.android.installreferrer.api.InstallReferrerClient
import com.android.installreferrer.api.InstallReferrerStateListener
import com.refermate.attribution.PlayInstallReferrerProvider
import com.refermate.attribution.PlayInstallReferrerResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Coroutine-safe bridge around Google Play Install Referrer.
 * - Binds with `context.applicationContext` (never leaks an Activity).
 * - Guards continuation resumption with `AtomicBoolean(false)`.
 * - Enforces a bounded IPC timeout (`timeoutMs`, default 5s).
 * - Reads `client.installReferrer` on `Dispatchers.IO` before calling
 *   `runCatching { client.endConnection() }` in `finally`.
 * - Maps `OK`, `FEATURE_NOT_SUPPORTED`, `DEVELOPER_ERROR`, and `PERMISSION_ERROR`
 *   to terminal outcomes so `playChecked` flips to `true`, while transient
 *   service errors remain retryable.
 */
class PlayInstallReferrerBridge(
    context: Context,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : PlayInstallReferrerProvider {
    private val appContext = context.applicationContext

    override suspend fun readReferrer(): PlayInstallReferrerResult = withContext(Dispatchers.IO) {
        val client = try {
            InstallReferrerClient.newBuilder(appContext).build()
        } catch (_: Exception) {
            return@withContext PlayInstallReferrerResult.TerminalUnavailable
        }

        try {
            val responseCode = withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<Int> { continuation ->
                    val resumed = AtomicBoolean(false)
                    continuation.invokeOnCancellation {
                        runCatching { client.endConnection() }
                    }
                    try {
                        client.startConnection(object : InstallReferrerStateListener {
                            override fun onInstallReferrerSetupFinished(code: Int) {
                                if (resumed.compareAndSet(false, true)) {
                                    continuation.resume(code)
                                }
                            }

                            override fun onInstallReferrerServiceDisconnected() {
                                if (resumed.compareAndSet(false, true)) {
                                    continuation.resume(InstallReferrerClient.InstallReferrerResponse.SERVICE_DISCONNECTED)
                                }
                            }
                        })
                    } catch (_: Exception) {
                        if (resumed.compareAndSet(false, true)) {
                            continuation.resume(InstallReferrerClient.InstallReferrerResponse.SERVICE_UNAVAILABLE)
                        }
                    }
                }
            } ?: return@withContext PlayInstallReferrerResult.TransientError

            when (responseCode) {
                InstallReferrerClient.InstallReferrerResponse.OK -> {
                    val referrer = try {
                        client.installReferrer?.installReferrer
                    } catch (_: Exception) {
                        return@withContext PlayInstallReferrerResult.TransientError
                    }
                    PlayInstallReferrerResult.Ok(referrer)
                }

                InstallReferrerClient.InstallReferrerResponse.FEATURE_NOT_SUPPORTED,
                InstallReferrerClient.InstallReferrerResponse.DEVELOPER_ERROR,
                InstallReferrerClient.InstallReferrerResponse.PERMISSION_ERROR -> {
                    PlayInstallReferrerResult.TerminalUnavailable
                }

                else -> PlayInstallReferrerResult.TransientError
            }
        } finally {
            runCatching { client.endConnection() }
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 5_000L
    }
}

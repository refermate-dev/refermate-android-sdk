package com.refermate.attribution.android

import android.content.Context
import com.refermate.attribution.RefermateAttributionStorage
import com.refermate.attribution.RefermateStorageReadResult
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Stores attribution state in `context.noBackupFilesDir` using atomic
 * temp-file write + rename. Immune to Android Auto Backup & D2D transfer
 * without requiring any host `AndroidManifest.xml` backup rules.
 */
class NoBackupFileStorage(
    context: Context,
    fileName: String = DEFAULT_FILE_NAME,
) : RefermateAttributionStorage {
    private val appContext = context.applicationContext
    private val targetFile = File(appContext.noBackupFilesDir, fileName)
    private val tempFile = File(appContext.noBackupFilesDir, "$fileName.tmp")

    @Synchronized
    override fun read(): RefermateStorageReadResult {
        return try {
            if (!targetFile.exists()) {
                RefermateStorageReadResult.NotFound
            } else {
                RefermateStorageReadResult.Found(targetFile.readText(StandardCharsets.UTF_8))
            }
        } catch (_: Exception) {
            RefermateStorageReadResult.Unavailable
        }
    }

    @Synchronized
    override fun write(value: String): Boolean {
        return try {
            targetFile.parentFile?.mkdirs()
            tempFile.writeText(value, StandardCharsets.UTF_8)
            // Strictly atomic replacement only: never truncate targetFile in place on failure.
            try {
                java.nio.file.Files.move(
                    tempFile.toPath(),
                    targetFile.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
                true
            } catch (_: Exception) {
                if (tempFile.renameTo(targetFile)) {
                    true
                } else {
                    tempFile.delete()
                    false
                }
            }
        } catch (_: Exception) {
            tempFile.delete()
            false
        }
    }

    @Synchronized
    override fun remove(): Boolean {
        return try {
            if (!targetFile.exists()) true else targetFile.delete()
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        const val DEFAULT_FILE_NAME = "refermate_attribution.json"
    }
}

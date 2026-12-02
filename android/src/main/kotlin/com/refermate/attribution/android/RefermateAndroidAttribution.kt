package com.refermate.attribution.android

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.refermate.attribution.RefermateAttributionClient
import com.refermate.attribution.RefermateAttributionConfiguration

object RefermateAndroidAttribution {
    fun create(
        context: Context,
        configuration: RefermateAttributionConfiguration = RefermateAttributionConfiguration(),
    ): RefermateAttributionClient {
        val appContext = context.applicationContext
        return RefermateAttributionClient(
            storage = NoBackupFileStorage(appContext),
            configuration = configuration,
            installTimeProvider = { readFirstInstallTimeMs(appContext) },
            playReferrerProvider = PlayInstallReferrerBridge(appContext),
        )
    }

    private fun readFirstInstallTimeMs(context: Context): Long? {
        return try {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, 0)
            }
            info.firstInstallTime.takeIf { it > 0L }
        } catch (_: Exception) {
            null
        }
    }
}

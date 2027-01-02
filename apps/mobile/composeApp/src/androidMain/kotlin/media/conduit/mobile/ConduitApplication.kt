package media.conduit.mobile

import android.app.ActivityManager
import android.app.Application
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import java.io.File
import media.conduit.mobile.account.DiagnosticLogStore

class ConduitApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // The large heap is for the playback buffer. Without this, Coil would grow its image cache to match.
        SingletonImageLoader.setSafe { context ->
            val manager = getSystemService(ActivityManager::class.java)
            val share = if (manager.isLowRamDevice) 0.15 else 0.2
            ImageLoader.Builder(context)
                .memoryCache { MemoryCache.Builder().maxSizeBytes((manager.memoryClass * 1024L * 1024 * share).toLong()).build() }
                .build()
        }
        @Suppress("DEPRECATION")
        val version = packageManager.getPackageInfo(packageName, 0)
        DiagnosticLogStore.startPersistence(
            AndroidDiagnosticSessionFiles(File(noBackupFilesDir, "diagnostics")),
            "Android ${Build.VERSION.RELEASE} ${Build.MANUFACTURER} ${Build.MODEL} " +
                "app=${version.versionName} build=${PackageInfoCompat.getLongVersionCode(version)}",
        )
    }
}

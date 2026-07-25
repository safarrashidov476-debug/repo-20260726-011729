package uz.safar.ttsproxy

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Copies the voice-data packages bundled under assets/rhvoice-voices/<lang>/<voice>/
 * into internal storage on first run.
 *
 * This has to happen because TTSEngine (native/JNI code) needs real filesystem
 * paths it can open with plain fopen() - it cannot read directly out of the
 * APK's compressed assets. AssetManager can *stream* an asset's bytes, but
 * there's no direct filesystem path into the APK for arbitrary native code to
 * open, so every file has to be copied out to a normal directory once.
 *
 * Layout expected under assets (produced by the "Download voice data" CI step):
 *   assets/rhvoice-voices/uz/Dilnavoz/...
 *   assets/rhvoice-voices/uz/Islom/...
 *   assets/rhvoice-voices/ru/Tatyana/...
 *   assets/rhvoice-voices/ru/Aleksandr/...
 *
 * Copied out to (same relative layout, under the app's private files dir):
 *   filesDir/rhvoice-voices/uz/Dilnavoz/...
 *   filesDir/rhvoice-voices/uz/Islom/...
 *   ...
 */
object VoiceDataInstaller {
    private const val TAG = "VoiceDataInstaller"
    private const val ASSETS_ROOT = "rhvoice-voices"
    private const val MARKER_FILE = ".install_complete"

    /**
     * Ensures voice data is present in internal storage, copying it out of
     * assets the first time this is called. Safe to call on every service
     * start - subsequent calls are a cheap marker-file check.
     *
     * Returns the list of individual voice directories now available on disk
     * (e.g. [filesDir/rhvoice-voices/uz/Dilnavoz, .../uz/Islom, .../ru/Tatyana,
     * .../ru/Aleksandr]), or an empty list if nothing was bundled / extraction
     * failed.
     */
    @Synchronized
    fun ensureInstalled(context: Context): List<File> {
        val root = File(context.filesDir, ASSETS_ROOT)
        val marker = File(root, MARKER_FILE)

        if (!marker.exists()) {
            Log.i(TAG, "Voice data not yet installed, extracting from assets...")
            root.deleteRecursively()
            root.mkdirs()
            val ok = runCatching { copyAssetTree(context, ASSETS_ROOT, root) }
                .onFailure { Log.e(TAG, "Voice data extraction failed", it) }
                .isSuccess
            if (ok) {
                marker.writeText(System.currentTimeMillis().toString())
                Log.i(TAG, "Voice data extraction complete")
            } else {
                root.deleteRecursively()
                return emptyList()
            }
        }

        return listVoiceDirs(root)
    }

    /** Every immediate subdirectory two levels down (lang/voice), e.g. uz/Dilnavoz. */
    private fun listVoiceDirs(root: File): List<File> =
        root.listFiles { f -> f.isDirectory }
            ?.flatMap { langDir ->
                langDir.listFiles { f -> f.isDirectory }?.toList() ?: emptyList()
            }
            ?: emptyList()

    /** Recursively copies an assets subtree to a real directory. AssetManager's
     *  list() returns an empty array for actual files (only directories have
     *  children), which is what we use to tell files and directories apart. */
    private fun copyAssetTree(context: Context, assetPath: String, destDir: File) {
        val am = context.assets
        val children = am.list(assetPath) ?: emptyArray()

        if (children.isEmpty()) {
            // Leaf: assetPath is a file, not a directory.
            destDir.parentFile?.mkdirs()
            am.open(assetPath).use { input ->
                destDir.outputStream().use { output -> input.copyTo(output) }
            }
            return
        }

        destDir.mkdirs()
        for (child in children) {
            copyAssetTree(context, "$assetPath/$child", File(destDir, child))
        }
    }
}

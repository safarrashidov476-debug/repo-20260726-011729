package uz.safar.ttsproxy

import android.app.Application
import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes any uncaught Java-level exception to a plain text file in internal
 * storage, so a crash can be read directly on the phone (MainActivity shows
 * it on next launch) without needing adb/a computer.
 *
 * Limitation: this only catches Java-level exceptions. A native (C/C++, JNI)
 * crash - e.g. a segfault inside TTSEngine - kills the process via a signal
 * and bypasses this entirely; nothing in-app can catch or report that case,
 * only a real crash tool (Play Console, Firebase Crashlytics) reading the
 * OS-level tombstone can.
 */
class CrashLoggerApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { writeCrashLog(this, thread, throwable) }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    companion object {
        private const val CRASH_FILE_NAME = "last_crash.txt"

        private fun writeCrashLog(context: Context, thread: Thread, throwable: Throwable) {
            val sw = StringWriter()
            throwable.printStackTrace(PrintWriter(sw))
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val text = "Vaqt: $timestamp\nOqim: ${thread.name}\n\n${sw}"
            File(context.filesDir, CRASH_FILE_NAME).writeText(text)
        }

        /** Reads and returns the last saved crash log text, or null if there isn't one. */
        fun readLastCrash(context: Context): String? {
            val f = File(context.filesDir, CRASH_FILE_NAME)
            return if (f.exists()) f.readText() else null
        }

        /** Call after showing the crash to the user, so it isn't shown again next launch. */
        fun clearLastCrash(context: Context) {
            File(context.filesDir, CRASH_FILE_NAME).delete()
        }
    }
}

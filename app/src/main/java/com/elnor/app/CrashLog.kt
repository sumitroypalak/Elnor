package com.elnor.app

import android.app.Application
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps the reason of the last crash, so the app can show it at the next start (see
 * CrashReportScreen). Without it, the reason of a crash is only visible with a computer
 * (adb logcat). The user can copy it or share it with the developer.
 *
 * The file is small, stays in the private folder of the app and is deleted when the user
 * continues to the app. Nothing is sent anywhere by the app itself.
 */
object CrashLog {

    private const val FILE_NAME = "last_crash.txt"

    /** The longest report that is kept, so a crash with a huge message cannot fill the phone. */
    internal const val MAX_CHARS = 20_000

    /** How much of the beginning is kept when the report is too long. The end is kept too. */
    private const val HEAD_CHARS = 4_000

    /** The file of the report of this app. */
    fun file(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)

    /**
     * Writes the report of every crash that nothing catches. The system's own handling of the
     * crash still happens afterwards (the "app stopped" message), this only adds the file.
     * Called once from [ElnorApplication].
     */
    fun install(application: Application) {
        val file = file(application)
        val info = "Elnor $APP_VERSION | Android ${Build.VERSION.RELEASE} " +
            "(API ${Build.VERSION.SDK_INT}) | ${Build.MANUFACTURER} ${Build.MODEL}"
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // The app is already crashing: a failure while writing must not hide the real one
            try {
                write(file, format(info, thread.name, error, System.currentTimeMillis()))
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /**
     * The text of a report: the phone, the time, the thread and the whole stack trace including
     * every "Caused by" (that is where the real reason is, at the end). When it is too long the
     * middle is cut, never the end.
     */
    internal fun format(info: String, threadName: String, error: Throwable, timeMillis: Long): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(timeMillis))
        val text = buildString {
            appendLine(info)
            appendLine("Time: $time")
            appendLine("Thread: $threadName")
            appendLine()
            append(error.stackTraceToString())
        }
        if (text.length <= MAX_CHARS) return text
        val marker = "\n... (middle of the report was cut) ...\n"
        return text.take(HEAD_CHARS) + marker + text.takeLast(MAX_CHARS - HEAD_CHARS - marker.length)
    }

    internal fun write(file: File, report: String) {
        file.writeText(report)
    }

    /** The saved report, or null when there is none (or it cannot be read). */
    fun read(file: File): String? {
        if (!file.exists()) return null
        return runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    fun clear(file: File) {
        runCatching { file.delete() }
    }
}

/** Installs [CrashLog] before anything else of the app starts. */
class ElnorApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
    }
}

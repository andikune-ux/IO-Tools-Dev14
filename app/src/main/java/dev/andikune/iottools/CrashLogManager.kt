package dev.andikune.iottools

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

object CrashLogManager {
    private const val FILE_NAME = "last_crash.log"

    private fun logFile(context: Context): File = File(context.filesDir, FILE_NAME)

    fun install(context: Context) {
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val writer = StringWriter()
                error.printStackTrace(PrintWriter(writer))
                logFile(appContext).writeText(
                    "Waktu: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())}\n" +
                        "Thread: ${thread.name}\n\n${writer}"
                )
            } catch (_: Exception) {
                // Jangan sampai kegagalan menulis log menghalangi penanganan crash sistem.
            }
            previous?.uncaughtException(thread, error)
        }
    }

    fun readPending(context: Context): String? =
        logFile(context).takeIf { it.isFile }?.runCatching { readText() }?.getOrNull()

    fun delete(context: Context): Boolean = logFile(context).delete()
}

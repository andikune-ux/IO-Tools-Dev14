package dev.andikune.iottools

import android.content.Context
import android.os.Process
import android.util.AtomicFile
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CrashLogManager {
    private const val FILE_NAME = "last_crash.log"

    @Volatile
    private var installed = false

    private fun logFile(context: Context): File = File(context.filesDir, FILE_NAME)

    fun install(context: Context) {
        synchronized(this) {
            if (installed) return

            val appContext = context.applicationContext
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                val atomicFile = AtomicFile(logFile(appContext))
                var output: FileOutputStream? = null
                try {
                    val writer = StringWriter()
                    error.printStackTrace(PrintWriter(writer))
                    val timestamp = SimpleDateFormat(
                        "yyyy-MM-dd HH:mm:ss.SSS",
                        Locale.getDefault()
                    ).format(Date())
                    val report = buildString {
                        appendLine("Waktu: $timestamp")
                        appendLine("Thread: ${thread.name}")
                        appendLine("Perangkat: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
                        appendLine("Android: ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
                        appendLine()
                        append(writer)
                    }

                    val stream = atomicFile.startWrite()
                    output = stream
                    stream.write(report.toByteArray(Charsets.UTF_8))
                    stream.fd.sync()
                    atomicFile.finishWrite(stream)
                    output = null
                } catch (_: Throwable) {
                    output?.let { runCatching { atomicFile.failWrite(it) } }
                }

                if (previous != null) {
                    previous.uncaughtException(thread, error)
                } else {
                    Process.killProcess(Process.myPid())
                    kotlin.system.exitProcess(10)
                }
            }
            installed = true
        }
    }

    fun readPending(context: Context): String? =
        logFile(context).takeIf { it.isFile }?.runCatching { readText(Charsets.UTF_8) }?.getOrNull()

    fun delete(context: Context): Boolean {
        val atomicFile = AtomicFile(logFile(context))
        return runCatching {
            atomicFile.delete()
            true
        }.getOrDefault(false)
    }
}

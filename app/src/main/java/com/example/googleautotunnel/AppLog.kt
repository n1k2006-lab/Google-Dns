package com.example.googleautotunnel

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * Логи приложения: пишем в logcat + кольцевой буфер в памяти + файл.
 *
 * Logcat стороннему приложению недоступен (READ_LOGS только системным),
 * а разбирать проблемы без логов невозможно. Файл переживает убийство процесса,
 * буфер используется как fallback, если файл недоступен.
 */
object AppLog {
    private const val MAX_LINES = 500
    private const val MAX_FILE_BYTES = 256 * 1024L
    private const val FILE_NAME = "app.log"
    private const val OLD_FILE_NAME = "app.log.1"

    private val buffer = ArrayDeque<String>(MAX_LINES)
    private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    @Volatile
    private var logFile: File? = null

    fun init(context: Context) {
        if (logFile == null) {
            val dir = File(context.applicationContext.filesDir, "logs")
            if (dir.exists() || dir.mkdirs()) {
                logFile = File(dir, FILE_NAME)
            }
        }
    }

    fun i(tag: String, message: String, tr: Throwable? = null) =
        write(Log.INFO, tag, message, tr)

    fun w(tag: String, message: String, tr: Throwable? = null) =
        write(Log.WARN, tag, message, tr)

    fun e(tag: String, message: String, tr: Throwable? = null) =
        write(Log.ERROR, tag, message, tr)

    /** Всё, что есть в файле (включая прошлые запуски); иначе — кольцевой буфер. */
    fun dump(): String {
        val file = logFile
        if (file != null) {
            try {
                // Чтение идёт под тем же замком, что и запись с ротацией:
                // иначе можно прочитать файл ровно между renameTo и appendText.
                val text = synchronized(this) {
                    if (file.exists() && file.length() > 0L) file.readText() else null
                }
                if (text != null) return text
            } catch (_: Exception) {
            }
        }
        return synchronized(buffer) { buffer.joinToString("\n") }
    }

    private fun write(priority: Int, tag: String, message: String, tr: Throwable?) {
        Log.println(priority, tag, message)
        val stamp = synchronized(timeFormat) { timeFormat.format(Date()) }
        val line = buildString {
            append(stamp)
            append(' ')
            append(
                when (priority) {
                    Log.ERROR -> "E"
                    Log.WARN -> "W"
                    else -> "I"
                }
            )
            append('/').append(tag).append(": ").append(message)
            if (tr != null) append('\n').append(Log.getStackTraceString(tr))
        }
        synchronized(buffer) {
            if (buffer.size >= MAX_LINES) {
                buffer.removeFirst()
            }
            buffer.addLast(line)
        }
        val file = logFile ?: return
        try {
            synchronized(this) {
                if (file.length() > MAX_FILE_BYTES) {
                    val old = File(file.parentFile, OLD_FILE_NAME)
                    old.delete()
                    file.renameTo(old)
                }
                file.appendText(line + "\n")
            }
        } catch (_: Exception) {
        }
    }
}

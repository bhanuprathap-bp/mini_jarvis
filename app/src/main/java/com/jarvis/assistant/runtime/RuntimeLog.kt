package com.jarvis.assistant.runtime

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.io.IOException

/** Writes llama-server output to the user's Downloads folder without requesting broad storage access. */
internal class RuntimeLog(context: Context, private val fallback: File) {
    private val app = context.applicationContext
    private val lock = Any()
    private var publicUnavailable = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
    private var publicLogResolved = false
    private var publicLogUri: Uri? = null
    private var publicLogSize = 0L

    fun append(text: String) {
        synchronized(lock) {
            if (publicUnavailable) {
                appendFallback(text)
                return
            }
            try {
                if (!publicLogResolved) {
                    publicLogUri = findLog(LOG_NAME)
                    publicLogSize = publicLogUri?.let(::size) ?: 0L
                    publicLogResolved = true
                }
                var uri = publicLogUri
                if (uri != null && publicLogSize > MAX_BYTES) {
                    findLog(ROTATED_NAME)?.let {
                        if (app.contentResolver.delete(it, null, null) == 0) {
                            throw IOException("Could not remove the previous rotated llama log")
                        }
                    }
                    val renamed = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, ROTATED_NAME) }
                    if (app.contentResolver.update(uri, renamed, null, null) == 0) {
                        throw IOException("Could not rotate the previous llama log")
                    }
                    uri = null
                    publicLogUri = null
                    publicLogSize = 0L
                }
                if (uri == null) {
                    uri = createLog(LOG_NAME)
                    publicLogUri = uri
                }
                val output = app.contentResolver.openOutputStream(uri, "wa")
                    ?: throw IOException("Could not open the Downloads llama log")
                output.bufferedWriter().use { it.write(text) }
                publicLogSize += text.toByteArray(Charsets.UTF_8).size.toLong()
            } catch (e: Exception) {
                Log.e(TAG, "Could not write llama.log to Downloads; using app-private storage", e)
                publicUnavailable = true
                appendFallback(text)
            }
        }
    }

    fun lastLine(): String = synchronized(lock) {
        if (!publicUnavailable) {
            try {
                val uri = findLog(LOG_NAME)
                if (uri != null) {
                    val input = app.contentResolver.openInputStream(uri)
                        ?: throw IOException("Could not open the Downloads llama log")
                    return@synchronized input.bufferedReader().useLines { lines ->
                        lines.lastOrNull { it.isNotBlank() }.orEmpty().take(160)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Could not read llama.log from Downloads; using app-private storage", e)
                publicUnavailable = true
            }
        }
        readFallback()
    }

    private fun findLog(name: String): Uri? {
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/$DIRECTORY/"
        val cursor = app.contentResolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
            arrayOf(name, relativePath),
            null,
        ) ?: throw IOException("Could not search Downloads/JarvisLogs")
        cursor.use {
            if (cursor.moveToFirst()) {
                return Uri.withAppendedPath(collection, cursor.getLong(0).toString())
            }
        }
        return null
    }

    private fun size(uri: Uri): Long {
        app.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) return cursor.getLong(0)
        }
        throw IOException("Could not read the llama log size")
    }

    private fun createLog(name: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$DIRECTORY/")
        }
        return app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Could not create Downloads/JarvisLogs/$name")
    }

    private fun appendFallback(text: String) {
        try {
            fallback.parentFile?.mkdirs()
            val rotated = File(fallback.path + ".1")
            if (fallback.length() > MAX_BYTES) {
                rotated.delete()
                if (!fallback.renameTo(rotated)) throw IOException("Could not rotate ${fallback.path}")
            }
            fallback.appendText(text)
        } catch (e: Exception) {
            Log.e(TAG, "Could not write the app-private llama log", e)
        }
    }

    private fun readFallback(): String {
        if (!fallback.isFile) return ""
        return try {
            fallback.useLines { lines -> lines.lastOrNull { it.isNotBlank() }.orEmpty().take(160) }
        } catch (e: Exception) {
            Log.e(TAG, "Could not read the app-private llama log", e)
            ""
        }
    }

    companion object {
        private const val TAG = "RuntimeLog"
        private const val DIRECTORY = "JarvisLogs"
        private const val LOG_NAME = "llama.log"
        private const val ROTATED_NAME = "llama.log.1"
        private const val MAX_BYTES = 1_000_000L
    }
}

package io.github.nanomuse.media

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.widget.Toast
import com.openminis.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.InputStream

/**
 * makoMuse: a picture, clip or audio file from the chat saved to the phone, where the Gallery
 * or a music app finds it: pictures under Pictures/makoMuse, clips under Movies/makoMuse, audio
 * under Music/makoMuse. The file is copied as it is, never re-encoded. A picture that only has a
 * web address is downloaded first.
 */
object MakoSaveMedia {

    private val http by lazy { OkHttpClient() }

    /** Saves [file] (or downloads [url] when there is no file) and says where in a toast. */
    suspend fun saveAndTell(context: Context, file: File?, url: String) {
        val where = runCatching { save(context, file, url) }.getOrNull()
        withContext(Dispatchers.Main) {
            Toast.makeText(
                context,
                if (where != null) context.getString(R.string.mk_saved_to, where) else context.getString(R.string.mk_save_failed),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    /** Returns the folder it went to ("Movies/makoMuse"), or null when nothing could be saved. */
    suspend fun save(context: Context, file: File?, url: String): String? = withContext(Dispatchers.IO) {
        val local = file?.takeIf { it.isFile }
        val name = (local?.name ?: url.substringBefore('?').trimEnd('/').substringAfterLast('/'))
            .ifBlank { "makoMuse_${System.currentTimeMillis()}" }
        val ext = name.substringAfterLast('.', "").lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        val video = mime.startsWith("video/")
        val audio = mime.startsWith("audio/")
        if (!video && !audio && !mime.startsWith("image/")) return@withContext null
        val publicDir = when {
            video -> Environment.DIRECTORY_MOVIES
            audio -> Environment.DIRECTORY_MUSIC
            else -> Environment.DIRECTORY_PICTURES
        }
        val folder = "$publicDir/makoMuse"
        val open: () -> InputStream = when {
            local != null -> ({ local.inputStream() })
            url.startsWith("https://") || url.startsWith("http://") -> {
                val bytes = http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (!r.isSuccessful) return@withContext null
                    r.body?.bytes() ?: return@withContext null
                }
                ({ bytes.inputStream() })
            }
            else -> return@withContext null
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = when {
                video -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                audio -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                else -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(collection, values) ?: return@withContext null
            try {
                context.contentResolver.openOutputStream(uri)?.use { out -> open().use { it.copyTo(out) } }
                    ?: throw IllegalStateException("no output stream")
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
            } catch (e: Exception) {
                runCatching { context.contentResolver.delete(uri, null, null) }
                return@withContext null
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(publicDir), "makoMuse")
            dir.mkdirs()
            var target = File(dir, name)
            if (target.exists()) target = File(dir, "${name.substringBeforeLast('.')}_${System.currentTimeMillis()}.$ext")
            open().use { input -> target.outputStream().use { input.copyTo(it) } }
            MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mime), null)
        }
        folder
    }
}

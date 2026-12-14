package app.channelplayer.data

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

/** Where a saved file goes. Each one is a "TG Media Player" folder inside the usual place. */
enum class SaveTarget(val label: String) {
    Music("Music"),
    Gallery("Gallery"),
    Downloads("Downloads"),
    Pictures("Pictures"),
}

/**
 * Copies a track or video out of the app into the phone's shared storage, where the gallery,
 * music apps and file managers can see it.
 */
class MediaSaver(private val context: Context, private val telegram: Telegram) {

    /** True when saving needs the storage permission (Android 9 and older). */
    val needsLegacyPermission: Boolean get() = Build.VERSION.SDK_INT < 29

    /** Downloads the file if needed and saves a copy. Returns the folder it was saved in. */
    suspend fun save(chatId: Long, messageId: Long, target: SaveTarget, suggestedName: String): String {
        val tdFile = telegram.audioFile(chatId, messageId)
        val local = if (tdFile.local.isDownloadingCompleted) tdFile
        else tg { telegram.client.downloadFile(tdFile.id, 16, 0, 0, true) }
        val source = File(local.local.path)
        if (!source.exists()) error("The file couldn't be downloaded")

        val name = safeName(suggestedName, source)
        val mime = mimeFor(name)
        return withContext(Dispatchers.IO) {
            if (Build.VERSION.SDK_INT >= 29) saveScoped(source, name, mime, target) else saveLegacy(source, name, mime, target)
        }
    }

    private fun saveScoped(source: File, name: String, mime: String, target: SaveTarget): String {
        val (collection, dir) = when (target) {
            SaveTarget.Music -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_MUSIC
            SaveTarget.Gallery -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_MOVIES
            SaveTarget.Downloads -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_DOWNLOADS
            SaveTarget.Pictures -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_PICTURES
        }
        val relative = "$dir/$FOLDER"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: error("The phone refused to create the file")
        try {
            resolver.openOutputStream(uri)?.use { out -> FileInputStream(source).use { it.copyTo(out) } }
                ?: error("Couldn't write the file")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return relative
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(source: File, name: String, mime: String, target: SaveTarget): String {
        val base = Environment.getExternalStoragePublicDirectory(
            when (target) {
                SaveTarget.Music -> Environment.DIRECTORY_MUSIC
                SaveTarget.Gallery -> Environment.DIRECTORY_MOVIES
                SaveTarget.Downloads -> Environment.DIRECTORY_DOWNLOADS
                SaveTarget.Pictures -> Environment.DIRECTORY_PICTURES
            }
        )
        val dir = File(base, FOLDER).apply { mkdirs() }
        var out = File(dir, name)
        var n = 1
        while (out.exists()) out = File(dir, name.substringBeforeLast('.') + " ($n)." + name.substringAfterLast('.')).also { n++ }
        source.copyTo(out)
        MediaScannerConnection.scanFile(context, arrayOf(out.absolutePath), arrayOf(mime), null)
        return "${base.name}/$FOLDER"
    }

    /** Saves a picture (a video screenshot) to Pictures/TG Media Player. */
    suspend fun saveImage(bitmap: android.graphics.Bitmap, name: String): String = withContext(Dispatchers.IO) {
        val fileName = name.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "_").take(100) + ".jpg"
        if (Build.VERSION.SDK_INT >= 29) {
            val relative = "${Environment.DIRECTORY_PICTURES}/$FOLDER"
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
            }
            val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: error("The phone refused to create the file")
            resolver.openOutputStream(uri)?.use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it) }
            relative
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), FOLDER).apply { mkdirs() }
            val out = File(dir, fileName)
            out.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it) }
            MediaScannerConnection.scanFile(context, arrayOf(out.absolutePath), arrayOf("image/jpeg"), null)
            "Pictures/$FOLDER"
        }
    }

    /** Copies a downloaded file into the app's share folder and returns a content URI other apps can read. */
    suspend fun shareUri(chatId: Long, messageId: Long, name: String): android.net.Uri {
        val tdFile = telegram.audioFile(chatId, messageId)
        val local = if (tdFile.local.isDownloadingCompleted) tdFile
        else tg { telegram.client.downloadFile(tdFile.id, 16, 0, 0, true) }
        val source = File(local.local.path)
        return withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "share").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val out = File(dir, safeName(name, source))
            source.copyTo(out, overwrite = true)
            androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", out)
        }
    }

    private fun safeName(suggested: String, source: File): String {
        val given = suggested.substringAfterLast('.', "").takeIf { it.matches(Regex("[A-Za-z0-9]{2,5}")) }
        val ext = given ?: source.extension.takeIf { it.isNotBlank() } ?: "mp3"
        val base = (if (given != null) suggested.substringBeforeLast('.') else suggested).ifBlank { source.nameWithoutExtension }
            .replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "_").trim().take(120).ifBlank { "file" }
        return "$base.$ext"
    }

    private fun mimeFor(name: String): String =
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.').lowercase())
            ?: "application/octet-stream"

    companion object {
        const val FOLDER = "TG Media Player"
    }
}

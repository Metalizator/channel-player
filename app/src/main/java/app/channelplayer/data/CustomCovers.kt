package app.channelplayer.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Album covers the user picked in the app (found online or from the phone's pictures).
 * Kept only inside the app: the song files and the channel posts are never changed.
 * A custom cover wins over the post's cover and the one inside the file. "Removed" hides all covers.
 */
object CustomCovers {
    private val _version = MutableStateFlow(0)
    /** Bumps whenever a cover changes, so lists and Now Playing redraw. */
    val version: StateFlow<Int> = _version

    private fun dir(ctx: Context) = File(ctx.filesDir, "custom-covers").apply { mkdirs() }
    private fun big(ctx: Context, key: String) = File(dir(ctx), key.replace(':', '_') + ".jpg")
    private fun small(ctx: Context, key: String) = File(dir(ctx), key.replace(':', '_') + ".s.jpg")
    private fun none(ctx: Context, key: String) = File(dir(ctx), key.replace(':', '_') + ".none")

    /** The large custom cover file, if there is one. */
    fun bigPath(ctx: Context, key: String): String? = big(ctx, key).takeIf { it.exists() }?.absolutePath

    /** The small custom cover, if there is one. */
    fun smallBytes(ctx: Context, key: String): ByteArray? = small(ctx, key).takeIf { it.exists() }?.readBytes()

    /** True when the user chose to show no cover for this song. */
    fun isRemoved(ctx: Context, key: String): Boolean = none(ctx, key).exists()

    /** True when the song has a custom cover or the user removed it on purpose. */
    fun isCustom(ctx: Context, key: String): Boolean = big(ctx, key).exists() || none(ctx, key).exists()

    /** Saves a picture as the song's cover. Returns false if the picture couldn't be read. */
    suspend fun set(ctx: Context, key: String, imageBytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        val bmp = decodeScaled(imageBytes, 800) ?: return@withContext false
        big(ctx, key).writeBytes(jpeg(scale(bmp, 800), 88))
        small(ctx, key).writeBytes(jpeg(scale(bmp, 160), 85))
        none(ctx, key).delete()
        _version.value++
        true
    }

    suspend fun setFromUri(ctx: Context, key: String, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val bytes = runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull() ?: return@withContext false
        set(ctx, key, bytes)
    }

    suspend fun setFromUrl(ctx: Context, key: String, url: String): Boolean = withContext(Dispatchers.IO) {
        val bytes = runCatching { download(url) }.getOrNull() ?: return@withContext false
        set(ctx, key, bytes)
    }

    /** Shows no cover for this song. */
    suspend fun remove(ctx: Context, key: String) = withContext(Dispatchers.IO) {
        big(ctx, key).delete(); small(ctx, key).delete()
        none(ctx, key).writeText("")
        _version.value++
    }

    /** Goes back to the song's own cover (from the post or the file). */
    suspend fun reset(ctx: Context, key: String) = withContext(Dispatchers.IO) {
        big(ctx, key).delete(); small(ctx, key).delete(); none(ctx, key).delete()
        _version.value++
    }

    // ---------- Online search (iTunes Search API) ----------

    data class Found(val artist: String, val title: String, val album: String, val year: String, val smallUrl: String, val bigUrl: String)

    /** Free-text search for album covers, e.g. "U2 Surrender War". */
    suspend fun search(term: String, limit: Int = 24): List<Found> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(term.trim(), "UTF-8")
        val text = String(download("https://itunes.apple.com/search?term=$q&media=music&entity=song&limit=$limit"))
        val results = JSONObject(text).optJSONArray("results") ?: return@withContext emptyList()
        val out = ArrayList<Found>()
        val seen = HashSet<String>()
        for (i in 0 until results.length()) {
            val r = results.getJSONObject(i)
            val art = r.optString("artworkUrl100")
            if (art.isEmpty()) continue
            val bigUrl = art.replace("100x100bb", "600x600bb")
            if (!seen.add(bigUrl)) continue
            out += Found(
                artist = r.optString("artistName"),
                title = r.optString("trackName"),
                album = r.optString("collectionName"),
                year = r.optString("releaseDate").take(4),
                smallUrl = art.replace("100x100bb", "200x200bb"),
                bigUrl = bigUrl,
            )
        }
        out
    }

    /**
     * The cover of a close match for this artist and title, or null. Both the artist and the
     * title must match after removing case, punctuation and extras like "(Remastered)" or "feat.".
     */
    suspend fun closeMatch(artist: String, title: String): Found? {
        val a = norm(artist)
        val t = norm(title)
        if (a.isEmpty() || t.isEmpty()) return null
        val found = search("$artist $title", 15)
        return found.firstOrNull { f ->
            val fa = norm(f.artist)
            val ft = norm(f.title)
            (fa == a || fa.startsWith("$a ") || a.startsWith("$fa ")) && (ft == t || ft.startsWith("$t ") && ft.length - t.length <= 12)
        }
    }

    fun norm(s: String): String = s.lowercase()
        .replace(Regex("\\(.*?\\)|\\[.*?]"), " ")
        .replace(Regex("\\b(feat|ft|featuring)\\b.*"), " ")
        .replace("&", " and ")
        .replace(Regex("^the\\s+"), "")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()

    private fun download(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", "TGMediaPlayer/1.0")
        try {
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    private fun decodeScaled(bytes: ByteArray, maxPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxPx && bounds.outHeight / (sample * 2) >= maxPx) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun scale(b: Bitmap, maxPx: Int): Bitmap {
        val s = minOf(1f, maxPx.toFloat() / maxOf(b.width, b.height))
        return if (s < 1f) Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true) else b
    }

    private fun jpeg(b: Bitmap, q: Int): ByteArray = ByteArrayOutputStream().use { o -> b.compress(Bitmap.CompressFormat.JPEG, q, o); o.toByteArray() }
}

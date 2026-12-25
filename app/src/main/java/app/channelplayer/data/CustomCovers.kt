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

    // ---------- Online search (Apple's iTunes catalog, then MusicBrainz) ----------

    /** A cover found online. [sure]: 2 sure, 1 likely, 0 doubtful. */
    data class Found(
        val artist: String, val title: String, val album: String, val year: String,
        val smallUrl: String, val bigUrl: String,
        val sure: Int = 1, val why: String = "", val compilation: Boolean = false,
    )

    private val country: String get() = java.util.Locale.getDefault().country.takeIf { it.length == 2 }?.lowercase() ?: "us"

    /** Free-text search for album covers, e.g. "U2 Surrender War". Albums and songs, local catalog first. */
    suspend fun search(term: String, limit: Int = 24): List<Found> = withContext(Dispatchers.IO) {
        val out = LinkedHashMap<String, Found>()
        val countries = listOf(country, "us").distinct()
        for (c in countries) {
            for (f in itunes(term, "album", c, 12) + itunes(term, "song", c, limit)) out.putIfAbsent(f.bigUrl, f)
            if (out.size >= limit) break
        }
        if (out.isEmpty()) for (f in musicBrainz(term, "", "")) out.putIfAbsent(f.bigUrl, f)
        out.values.take(limit + 12)
    }

    private val compilationWords = Regex(
        "\\b(greatest hits|best of|the best|hits|collection|essential|anthology|gold|definitive|ultimate|platinum|singles|now that's|top \\d+|\\d+s)\\b",
        RegexOption.IGNORE_CASE,
    )

    private fun itunes(term: String, entity: String, country: String, limit: Int): List<Found> {
        val q = URLEncoder.encode(term.trim(), "UTF-8")
        val text = runCatching {
            String(download("https://itunes.apple.com/search?term=$q&media=music&entity=$entity&country=$country&limit=$limit"))
        }.getOrElse { if (it is java.io.FileNotFoundException) return emptyList() else throw it }
        val results = JSONObject(text).optJSONArray("results") ?: return emptyList()
        val out = ArrayList<Found>()
        for (i in 0 until results.length()) {
            val r = results.getJSONObject(i)
            val art = r.optString("artworkUrl100")
            if (art.isEmpty()) continue
            val album = r.optString("collectionName")
            val various = r.optString("collectionArtistName").contains("various", true)
            out += Found(
                artist = r.optString("artistName"),
                title = r.optString("trackName").ifEmpty { album },
                album = album,
                year = r.optString("releaseDate").take(4),
                smallUrl = art.replace("100x100bb", "200x200bb"),
                bigUrl = art.replace("100x100bb", "600x600bb"),
                compilation = various || compilationWords.containsMatchIn(album),
            )
        }
        return out
    }

    /** MusicBrainz and the Cover Art Archive: a second source for artists Apple doesn't have. */
    private fun musicBrainz(term: String, artist: String, title: String): List<Found> {
        val query = if (artist.isNotBlank() && title.isNotBlank()) "recording:\"${title.replace("\"", "")}\" AND artist:\"${artist.replace("\"", "")}\"" else term
        val q = URLEncoder.encode(query, "UTF-8")
        val text = runCatching { String(download("https://musicbrainz.org/ws/2/recording?query=$q&limit=8&fmt=json")) }.getOrNull() ?: return emptyList()
        val recs = JSONObject(text).optJSONArray("recordings") ?: return emptyList()
        val out = ArrayList<Found>()
        for (i in 0 until recs.length()) {
            val r = recs.getJSONObject(i)
            val who = r.optJSONArray("artist-credit")?.optJSONObject(0)?.optString("name").orEmpty()
            val rels = r.optJSONArray("releases") ?: continue
            for (j in 0 until minOf(rels.length(), 3)) {
                val rel = rels.getJSONObject(j)
                val id = rel.optString("id")
                if (id.isEmpty()) continue
                val type = rel.optJSONObject("release-group")?.optString("primary-type").orEmpty()
                val secondary = rel.optJSONObject("release-group")?.optJSONArray("secondary-types")?.toString().orEmpty()
                out += Found(
                    artist = who, title = r.optString("title"), album = rel.optString("title"),
                    year = rel.optString("date").take(4),
                    smallUrl = "https://coverartarchive.org/release/$id/front-250",
                    bigUrl = "https://coverartarchive.org/release/$id/front-500",
                    sure = 0,
                    compilation = type != "Album" || secondary.contains("Compilation"),
                )
            }
        }
        return out
    }

    private var lastCall = 0L

    /** Apple allows about 20 searches a minute, so batch lookups wait between calls. */
    private suspend fun throttle() {
        val wait = lastCall + 3_200 - System.currentTimeMillis()
        if (wait > 0) kotlinx.coroutines.delay(wait)
        lastCall = System.currentTimeMillis()
    }

    private fun artistMatches(a: String, found: String): Boolean {
        val fa = norm(found)
        return fa == a || fa.startsWith("$a ") || a.startsWith("$fa ") || fa.contains(" and $a") || a.split(" and ").any { it == fa }
    }

    private fun titleMatches(t: String, found: String): Boolean {
        val ft = norm(found)
        return ft == t || (ft.startsWith("$t ") && ft.length - t.length <= 12)
    }

    /**
     * The best cover for a song, or null. With an album tag, that album's cover is used. Otherwise
     * a song with the same artist and title is looked for, preferring the original album over
     * compilations, singles and "Best of" records, in the local catalog, then the US one, then
     * MusicBrainz. Artist and title are read from the file name when the tags are missing.
     */
    suspend fun bestMatch(artist0: String, title0: String, album: String, fileName: String): Found? {
        val fixed = TagEdits.suggest(TagEdits.Tags(title0, artist0, album, "", ""), fileName)
        val a = norm(fixed.artist)
        val t = norm(fixed.title)
        if (a.isEmpty()) return null
        val countries = listOf(country, "us").distinct()
        val live = Regex("\\blive\\b", RegexOption.IGNORE_CASE).containsMatchIn(title0)

        // 1. By album, when the song has an album tag.
        val al = norm(fixed.album)
        if (al.isNotEmpty()) for (c in countries) {
            throttle()
            val hit = itunes("${fixed.artist} ${fixed.album}", "album", c, 10)
                .firstOrNull { artistMatches(a, it.artist) && (norm(it.album) == al || norm(it.album).startsWith("$al ")) }
            if (hit != null) return hit.copy(sure = 2, why = "Same album")
        }
        if (t.isEmpty()) return null

        // 2. By artist and title, original album first.
        for (c in countries) {
            throttle()
            val hits = itunes("${fixed.artist} ${fixed.title}", "song", c, 25).filter { artistMatches(a, it.artist) && titleMatches(t, it.title) }
            if (hits.isEmpty()) continue
            val ranked = hits.sortedWith(
                compareBy<Found>(
                    { it.compilation },
                    { it.album.endsWith(" - Single") || it.album.endsWith(" - EP") },
                    { !live && it.album.contains("live", true) },
                    { it.year.ifEmpty { "9999" } },
                ),
            )
            val best = ranked.first()
            val sure = when {
                best.compilation -> 0
                best.album.endsWith(" - Single") -> 1
                norm(best.title) == t -> 2
                else -> 1
            }
            val why = when {
                best.compilation -> "Only found on a compilation"
                best.album.endsWith(" - Single") -> "From the single"
                live && !best.album.contains("live", true) -> "Studio album (song is live)"
                else -> "Same artist and title"
            }
            return best.copy(sure = sure, why = why)
        }

        // 3. MusicBrainz.
        throttle()
        val mb = withContext(Dispatchers.IO) { musicBrainz("", fixed.artist, fixed.title) }
            .filter { artistMatches(a, it.artist) && titleMatches(t, it.title) }
            .sortedWith(compareBy({ it.compilation }, { it.year.ifEmpty { "9999" } }))
            .firstOrNull()
        return mb?.copy(sure = 0, why = "From MusicBrainz")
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
        c.setRequestProperty("User-Agent", "TGMediaPlayer/1.0 (Android music player)")
        c.setRequestProperty("Accept", "application/json, image/*")
        c.instanceFollowRedirects = true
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

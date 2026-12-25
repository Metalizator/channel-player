package app.channelplayer.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File

/**
 * Title and artist the user set in the app. They're shown in place of the post's own, and kept even
 * if the post is read again. (Album, genre and year go into the track_tags table.)
 */
object TagEdits {
    data class Names(val title: String, val artist: String)

    private val _all = MutableStateFlow<Map<String, Names>>(emptyMap())
    val all: StateFlow<Map<String, Names>> = _all
    private var loaded = false

    private fun file(ctx: Context) = File(ctx.filesDir, "tag-edits.json")

    @Synchronized
    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val f = file(ctx)
        if (!f.exists()) return
        runCatching {
            val o = JSONObject(f.readText())
            _all.value = o.keys().asSequence().associateWith { k ->
                val v = o.getJSONObject(k)
                Names(v.optString("t"), v.optString("a"))
            }
        }
    }

    @Synchronized
    fun set(ctx: Context, changes: Map<String, Names>) {
        load(ctx)
        val now = _all.value.toMutableMap()
        now.putAll(changes)
        _all.value = now
        val o = JSONObject()
        for ((k, v) in now) o.put(k, JSONObject().put("t", v.title).put("a", v.artist))
        runCatching { file(ctx).writeText(o.toString()) }
    }

    // ---------- Suggested clean-ups ----------

    data class Tags(val title: String, val artist: String, val album: String, val year: String, val genre: String)

    private val junk = Regex(
        "\\s*[\\(\\[](official\\s*(music\\s*)?(video|audio|lyric video)|lyrics?|hq|hd|4k|audio|video|free download|explicit)[\\)\\]]",
        RegexOption.IGNORE_CASE,
    )
    private val site = Regex("\\s*[-|]?\\s*(www\\.)?[a-z0-9-]+\\.(com|net|org|ru|info|me|fm|cc|biz)\\b.*$", RegexOption.IGNORE_CASE)
    private val trackNo = Regex("^\\s*(\\d{1,3}|[A-D]\\d{1,2})\\s*([.)_-]|\\s-\\s)\\s*")

    private fun tidy(s: String): String {
        var t = s.replace('_', ' ')
        t = junk.replace(t, "")
        t = site.replace(t, "")
        t = t.replace(Regex("\\s+"), " ").trim().trim('-', '–', '.', ' ')
        // ALL CAPS or all lower case (with letters) becomes Title Case.
        val letters = t.filter { it.isLetter() }
        if (letters.length > 3 && (letters == letters.uppercase() || letters == letters.lowercase())) {
            t = t.lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.titlecase() } }
        }
        return t
    }

    /**
     * Cleaned-up tags for one song: track numbers, site names and "(Official Video)" removed, the
     * artist and title read from a file name like "01 - U2 - Surrender.mp3" when they're missing,
     * and SHOUTING or lower case fixed. Returns the same tags when there's nothing to fix.
     */
    fun suggest(current: Tags, fileName: String): Tags {
        var title = current.title
        var artist = current.artist
        val base = fileName.substringBeforeLast('.').let { trackNo.replace(it, "") }
        if (title.isBlank() || title.equals(fileName.substringBeforeLast('.'), ignoreCase = true)) {
            val parts = base.split(Regex("\\s+[-–]\\s+|\\s*–\\s*"), limit = 2)
            if (parts.size == 2) {
                if (artist.isBlank()) artist = parts[0]
                title = parts[1]
            } else title = base
        } else if (artist.isNotBlank() && title.startsWith("$artist - ", ignoreCase = true)) {
            title = title.substring(artist.length + 3)
        } else if (artist.isBlank()) {
            val parts = title.split(Regex("\\s+[-–]\\s+"), limit = 2)
            if (parts.size == 2) { artist = parts[0]; title = parts[1] }
        }
        title = tidy(trackNo.replace(title, ""))
        artist = tidy(artist)
        val year = Regex("(19|20)\\d\\d").find(current.year)?.value.orEmpty()
        return Tags(title, artist, tidy(current.album), year, tidy(current.genre))
    }
}

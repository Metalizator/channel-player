package app.channelplayer.data

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Saves the API keys, settings, chosen channels and the scanned library to one file, and restores
 * them. After a reinstall, restoring the file and signing in brings everything back without
 * scanning the channels again. The Telegram sign-in itself is not included, for safety.
 */
class BackupManager(
    private val context: Context,
    private val prefs: Prefs,
    private val db: AppDatabase,
    private val telegram: Telegram,
) {
    data class Result(val channels: Int, val tracks: Int)

    suspend fun export(uri: Uri): Result = withContext(Dispatchers.IO) {
        var trackCount = 0
        val channels = db.channels().all()
        val out = context.contentResolver.openOutputStream(uri, "wt") ?: error("Can't write to that file")
        JsonWriter(OutputStreamWriter(GZIPOutputStream(out), Charsets.UTF_8)).use { w ->
            w.beginObject()
            w.name("format").value("channel-player-backup")
            w.name("version").value(1)
            if (prefs.hasCustomKeys) {
                w.name("apiId").value(prefs.apiId.toLong())
                w.name("apiHash").value(prefs.apiHash)
            }
            w.name("cacheLimitMb").value(prefs.cacheLimitMb.value.toLong())
            w.name("preloadCount").value(prefs.preloadCount.value.toLong())
            w.name("channels").beginArray()
            for (c in channels) {
                w.beginObject()
                w.name("chatId").value(c.chatId)
                w.name("title").value(c.title)
                w.name("isChannel").value(c.isChannel)
                w.name("phase").value(c.phase.toLong())
                w.name("cursor").value(c.cursor)
                w.name("processed").value(c.processed.toLong())
                w.name("phaseTotal").value(c.phaseTotal.toLong())
                w.name("newestSeenId").value(c.newestSeenId)
                w.name("trackCount").value(c.trackCount.toLong())
                w.endObject()
            }
            w.endArray()
            w.name("tracks").beginArray()
            var offset = 0
            while (true) {
                val page = db.tracks().page(1000, offset)
                if (page.isEmpty()) break
                for (t in page) {
                    w.beginObject()
                    w.name("c").value(t.chatId)
                    w.name("m").value(t.messageId)
                    w.name("t").value(t.title)
                    w.name("a").value(t.artist)
                    w.name("f").value(t.fileName)
                    w.name("d").value(t.durationSec.toLong())
                    w.name("s").value(t.sizeBytes)
                    w.name("mt").value(t.mimeType)
                    w.name("dt").value(t.date.toLong())
                    w.name("cap").value(t.caption)
                    t.miniThumb?.let { w.name("th").value(Base64.encodeToString(it, Base64.NO_WRAP)) }
                    w.endObject()
                }
                trackCount += page.size
                offset += page.size
            }
            w.endArray()
            w.name("videos").beginArray()
            offset = 0
            while (true) {
                val page = db.videos().page(500, offset)
                if (page.isEmpty()) break
                for (v in page) {
                    w.beginObject()
                    w.name("c").value(v.chatId)
                    w.name("m").value(v.messageId)
                    w.name("t").value(v.title)
                    w.name("f").value(v.fileName)
                    w.name("d").value(v.durationSec.toLong())
                    w.name("w").value(v.width.toLong())
                    w.name("h").value(v.height.toLong())
                    w.name("s").value(v.sizeBytes)
                    w.name("dt").value(v.date.toLong())
                    w.name("k").value(v.searchKey)
                    w.name("p").value(v.positionMs)
                    w.name("lw").value(v.lastWatched)
                    v.miniThumb?.let { w.name("th").value(Base64.encodeToString(it, Base64.NO_WRAP)) }
                    w.endObject()
                }
                offset += page.size
            }
            w.endArray()
            w.name("photos").beginArray()
            offset = 0
            while (true) {
                val page = db.photos().page(500, offset)
                if (page.isEmpty()) break
                for (p in page) {
                    w.beginObject()
                    w.name("c").value(p.chatId)
                    w.name("m").value(p.messageId)
                    w.name("cap").value(p.caption)
                    w.name("w").value(p.width.toLong())
                    w.name("h").value(p.height.toLong())
                    w.name("s").value(p.sizeBytes)
                    w.name("dt").value(p.date.toLong())
                    w.name("k").value(p.searchKey)
                    p.miniThumb?.let { w.name("th").value(Base64.encodeToString(it, Base64.NO_WRAP)) }
                    w.endObject()
                }
                offset += page.size
            }
            w.endArray()
            w.endObject()
        }
        Result(channels.size, trackCount)
    }

    suspend fun import(uri: Uri): Result = withContext(Dispatchers.IO) {
        var channelCount = 0
        var trackCount = 0
        var apiId = 0
        var apiHash = ""
        var hasPhotos = false
        val input = context.contentResolver.openInputStream(uri) ?: error("Can't open that file")
        JsonReader(InputStreamReader(GZIPInputStream(input), Charsets.UTF_8)).use { r ->
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "format" -> require(r.nextString() == "channel-player-backup") { "This isn't a TG Media Player backup" }
                    "apiId" -> apiId = r.nextLong().toInt()
                    "apiHash" -> apiHash = r.nextString()
                    "cacheLimitMb" -> prefs.setCacheLimitMb(r.nextInt())
                    "preloadCount" -> prefs.setPreloadCount(r.nextInt())
                    "channels" -> {
                        r.beginArray()
                        while (r.hasNext()) {
                            db.channels().upsert(readChannel(r))
                            channelCount++
                        }
                        r.endArray()
                    }
                    "tracks" -> {
                        r.beginArray()
                        val batch = ArrayList<TrackEntity>(1000)
                        while (r.hasNext()) {
                            batch.add(readTrack(r))
                            if (batch.size == 1000) {
                                db.tracks().upsertAll(batch)
                                trackCount += batch.size
                                batch.clear()
                            }
                        }
                        db.tracks().upsertAll(batch)
                        trackCount += batch.size
                        r.endArray()
                    }
                    "videos" -> {
                        r.beginArray()
                        val batch = ArrayList<VideoEntity>(500)
                        while (r.hasNext()) {
                            batch.add(readVideo(r))
                            if (batch.size == 500) {
                                db.videos().upsertAll(batch)
                                batch.clear()
                            }
                        }
                        db.videos().upsertAll(batch)
                        r.endArray()
                    }
                    "photos" -> {
                        hasPhotos = true
                        r.beginArray()
                        val batch = ArrayList<PhotoEntity>(500)
                        while (r.hasNext()) {
                            batch.add(readPhoto(r))
                            if (batch.size == 500) {
                                db.photos().upsertAll(batch)
                                batch.clear()
                            }
                        }
                        db.photos().upsertAll(batch)
                        r.endArray()
                    }
                    else -> r.skipValue()
                }
            }
            r.endObject()
        }
        // Backups from before photo support: finished channels still need their photo pass.
        if (!hasPhotos) {
            for (c in db.channels().all()) if (c.phase > 3) db.channels().upsert(c.copy(phase = 3, cursor = 0, processed = 0, phaseTotal = 0))
        }
        if (apiId != 0 && apiHash.isNotBlank() && !prefs.hasApiCredentials) {
            withContext(Dispatchers.Main) { telegram.submitApiCredentials(apiId, apiHash) }
        }
        Result(channelCount, trackCount)
    }

    /** Refreshes the backup file the user chose for automatic backups, at most once every [minIntervalMs]. */
    suspend fun autoBackupIfDue(minIntervalMs: Long = 6 * 3600_000L) {
        val uri = prefs.autoBackupUri ?: return
        if (System.currentTimeMillis() - prefs.lastAutoBackup < minIntervalMs) return
        try {
            export(Uri.parse(uri))
            prefs.lastAutoBackup = System.currentTimeMillis()
        } catch (e: Exception) {
            android.util.Log.w("Backup", "Automatic backup failed", e)
        }
    }

    private fun readChannel(r: JsonReader): ChannelEntity {
        var c = ChannelEntity(chatId = 0, title = "", isChannel = true)
        r.beginObject()
        while (r.hasNext()) {
            c = when (r.nextName()) {
                "chatId" -> c.copy(chatId = r.nextLong())
                "title" -> c.copy(title = r.nextString())
                "isChannel" -> c.copy(isChannel = r.nextBoolean())
                "phase" -> c.copy(phase = r.nextInt())
                "cursor" -> c.copy(cursor = r.nextLong())
                "processed" -> c.copy(processed = r.nextInt())
                "phaseTotal" -> c.copy(phaseTotal = r.nextInt())
                "newestSeenId" -> c.copy(newestSeenId = r.nextLong())
                "trackCount" -> c.copy(trackCount = r.nextInt())
                else -> { r.skipValue(); c }
            }
        }
        r.endObject()
        return c
    }

    private fun readVideo(r: JsonReader): VideoEntity {
        var chatId = 0L; var messageId = 0L; var title = ""; var fileName = ""; var duration = 0
        var width = 0; var height = 0; var size = 0L; var date = 0; var key = ""; var pos = 0L; var lw = 0L
        var thumb: ByteArray? = null
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "c" -> chatId = r.nextLong()
                "m" -> messageId = r.nextLong()
                "t" -> title = r.nextString()
                "f" -> fileName = r.nextString()
                "d" -> duration = r.nextInt()
                "w" -> width = r.nextInt()
                "h" -> height = r.nextInt()
                "s" -> size = r.nextLong()
                "dt" -> date = r.nextInt()
                "k" -> key = r.nextString()
                "p" -> pos = r.nextLong()
                "lw" -> lw = r.nextLong()
                "th" -> thumb = Base64.decode(r.nextString(), Base64.NO_WRAP)
                else -> r.skipValue()
            }
        }
        r.endObject()
        return VideoEntity(chatId, messageId, title, fileName, duration, width, height, size, date, thumb, key, pos, lw)
    }

    private fun readPhoto(r: JsonReader): PhotoEntity {
        var chatId = 0L; var messageId = 0L; var caption = ""; var width = 0; var height = 0
        var size = 0L; var date = 0; var key = ""; var thumb: ByteArray? = null
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "c" -> chatId = r.nextLong()
                "m" -> messageId = r.nextLong()
                "cap" -> caption = r.nextString()
                "w" -> width = r.nextInt()
                "h" -> height = r.nextInt()
                "s" -> size = r.nextLong()
                "dt" -> date = r.nextInt()
                "k" -> key = r.nextString()
                "th" -> thumb = Base64.decode(r.nextString(), Base64.NO_WRAP)
                else -> r.skipValue()
            }
        }
        r.endObject()
        return PhotoEntity(chatId, messageId, caption, width, height, size, date, thumb, key)
    }

    private fun readTrack(r: JsonReader): TrackEntity {
        var chatId = 0L; var messageId = 0L; var title = ""; var artist = ""; var fileName = ""
        var duration = 0; var size = 0L; var mime = ""; var date = 0; var caption = ""; var thumb: ByteArray? = null
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "c" -> chatId = r.nextLong()
                "m" -> messageId = r.nextLong()
                "t" -> title = r.nextString()
                "a" -> artist = r.nextString()
                "f" -> fileName = r.nextString()
                "d" -> duration = r.nextInt()
                "s" -> size = r.nextLong()
                "mt" -> mime = r.nextString()
                "dt" -> date = r.nextInt()
                "cap" -> caption = r.nextString()
                "th" -> if (r.peek() == JsonToken.NULL) r.nextNull() else thumb = Base64.decode(r.nextString(), Base64.NO_WRAP)
                else -> r.skipValue()
            }
        }
        r.endObject()
        val key = listOf(title, artist, fileName).joinToString(" ").lowercase()
        return TrackEntity(chatId, messageId, title, artist, fileName, duration, size, mime, date, caption, thumb, key)
    }
}

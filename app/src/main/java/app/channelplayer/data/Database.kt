package app.channelplayer.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/** One audio file posted in one of the user's channels. Keyed by chat and message, which never change. */
@Entity(
    tableName = "tracks",
    primaryKeys = ["chatId", "messageId"],
    indices = [Index("chatId"), Index("date")],
)
class TrackEntity(
    val chatId: Long,
    val messageId: Long,
    val title: String,
    val artist: String,
    val fileName: String,
    val durationSec: Int,
    val sizeBytes: Long,
    val mimeType: String,
    /** Unix time of the post. */
    val date: Int,
    val caption: String,
    /** Tiny blurred cover from Telegram (a few hundred bytes), shown in lists. */
    val miniThumb: ByteArray?,
    /** Lower-cased title, artist and file name, used for search. */
    val searchKey: String,
)

/** Lightweight row for lists, without the thumbnail bytes. */
data class TrackRow(
    val chatId: Long,
    val messageId: Long,
    val title: String,
    val artist: String,
    val fileName: String,
    val durationSec: Int,
    val date: Int,
) {
    val key: String get() = "$chatId:$messageId"
    val displayTitle: String get() = title.ifBlank { fileName.substringBeforeLast('.').ifBlank { "Unknown track" } }
    val displayArtist: String get() = artist.ifBlank { "Unknown artist" }
}

@Entity(tableName = "channels")
data class ChannelEntity(
    @PrimaryKey val chatId: Long,
    val title: String,
    val isChannel: Boolean,
    /** Scan phase: 0 = music, 1 = documents (audio, video or image files), 2 = videos, 3 = photos, 4 = done. */
    val phase: Int = 0,
    /** Where the history scan continues from (0 = from the newest post). */
    val cursor: Long = 0,
    /** Messages processed in the current phase. */
    val processed: Int = 0,
    /** Total messages Telegram reports for the current phase. */
    val phaseTotal: Int = 0,
    /** Newest message id seen at the time of the last full or catch-up scan. */
    val newestSeenId: Long = 0,
    @ColumnInfo(defaultValue = "0") val trackCount: Int = 0,
) {
    val scanComplete: Boolean get() = phase >= LAST_PHASE

    companion object {
        const val LAST_PHASE = 4
    }
}

@Dao
interface TrackDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(tracks: List<TrackEntity>)

    @Query("DELETE FROM tracks WHERE chatId = :chatId AND messageId IN (:ids)")
    suspend fun delete(chatId: Long, ids: List<Long>)

    @Query("DELETE FROM tracks WHERE chatId = :chatId")
    suspend fun deleteChat(chatId: Long)

    @Query(
        "SELECT chatId, messageId, title, artist, fileName, durationSec, date FROM tracks " +
            "WHERE (:chatId = 0 OR chatId = :chatId) AND searchKey LIKE '%' || :query || '%' " +
            "ORDER BY date DESC, messageId DESC"
    )
    fun search(query: String, chatId: Long = 0): Flow<List<TrackRow>>

    @Query("SELECT chatId, messageId, title, artist, fileName, durationSec, date FROM tracks WHERE chatId = :chatId AND messageId = :messageId")
    fun byKey(chatId: Long, messageId: Long): Flow<List<TrackRow>>

    @Query(
        "SELECT chatId, messageId, title, artist, fileName, durationSec, date FROM tracks " +
            "WHERE (:chatId = 0 OR chatId = :chatId) AND searchKey LIKE '%' || :query || '%'"
    )
    suspend fun searchOnce(query: String, chatId: Long = 0): List<TrackRow>

    @Query("SELECT * FROM tracks WHERE chatId = :chatId")
    suspend fun allFor(chatId: Long): List<TrackEntity>

    @Query("SELECT messageId FROM tracks WHERE chatId = :chatId")
    suspend fun idsFor(chatId: Long): List<Long>

    @Query("SELECT chatId, messageId, fileName, title, artist FROM tracks")
    suspend fun names(): List<TrackName>

    @Query("SELECT chatId, messageId, title, artist, fileName, durationSec, date FROM tracks WHERE (chatId || ':' || messageId) IN (:keys)")
    suspend fun byKeys(keys: List<String>): List<TrackRow>

    @Query("SELECT miniThumb FROM tracks WHERE chatId = :chatId AND messageId = :messageId")
    suspend fun miniThumb(chatId: Long, messageId: Long): ByteArray?

    @Query("SELECT chatId || ':' || messageId FROM tracks WHERE miniThumb IS NULL OR length(miniThumb) = 0")
    suspend fun keysWithoutCover(): List<String>

    @Query("SELECT messageId FROM tracks WHERE chatId = :chatId AND miniThumb IS NULL")
    suspend fun withoutThumb(chatId: Long): List<Long>

    @Query("UPDATE tracks SET miniThumb = :thumb WHERE chatId = :chatId AND messageId = :messageId")
    suspend fun setMiniThumb(chatId: Long, messageId: Long, thumb: ByteArray)

    @Query("SELECT COUNT(*) FROM tracks WHERE chatId = :chatId")
    suspend fun countFor(chatId: Long): Int

    @Query("SELECT COUNT(*) FROM tracks")
    fun countAll(): Flow<Int>

    @Query("SELECT * FROM tracks ORDER BY chatId, messageId LIMIT :limit OFFSET :offset")
    suspend fun page(limit: Int, offset: Int): List<TrackEntity>
}

/** One video posted in one of the user's channels. */
@Entity(
    tableName = "videos",
    primaryKeys = ["chatId", "messageId"],
    indices = [Index("chatId"), Index("date")],
)
class VideoEntity(
    val chatId: Long,
    val messageId: Long,
    val title: String,
    val fileName: String,
    val durationSec: Int,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val date: Int,
    val miniThumb: ByteArray?,
    val searchKey: String,
    /** Where the user stopped watching, in milliseconds. */
    @ColumnInfo(defaultValue = "0") val positionMs: Long = 0,
    @ColumnInfo(defaultValue = "0") val lastWatched: Long = 0,
)

data class VideoRow(
    val chatId: Long,
    val messageId: Long,
    val title: String,
    val fileName: String,
    val durationSec: Int,
    val date: Int,
    val positionMs: Long,
) {
    val key: String get() = "$chatId:$messageId"
    val displayTitle: String get() = title.ifBlank { fileName.substringBeforeLast('.').ifBlank { "Video" } }
    val progress: Float get() = if (durationSec > 0) (positionMs / 1000f / durationSec).coerceIn(0f, 1f) else 0f
}

/** Where the user stopped in a long audio track (mixes, podcasts). Videos keep theirs in [VideoEntity]. */
@Entity(tableName = "positions")
class PositionEntity(
    @PrimaryKey val mediaId: String,
    val positionMs: Long,
    val updated: Long,
)

@Dao
interface PositionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(p: PositionEntity)

    @Query("SELECT positionMs FROM positions WHERE mediaId = :mediaId")
    suspend fun get(mediaId: String): Long?

    @Query("DELETE FROM positions WHERE mediaId = :mediaId")
    suspend fun clear(mediaId: String)
}

/** One photo (or image file) posted in one of the user's channels. */
@Entity(
    tableName = "photos",
    primaryKeys = ["chatId", "messageId"],
    indices = [Index("chatId"), Index("date")],
)
class PhotoEntity(
    val chatId: Long,
    val messageId: Long,
    val caption: String,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val date: Int,
    val miniThumb: ByteArray?,
    val searchKey: String,
)

data class PhotoRow(
    val chatId: Long,
    val messageId: Long,
    val caption: String,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val date: Int,
) {
    val key: String get() = "$chatId:$messageId"
}

@Dao
interface PhotoDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(photos: List<PhotoEntity>)

    @Query("DELETE FROM photos WHERE chatId = :chatId AND messageId IN (:ids)")
    suspend fun delete(chatId: Long, ids: List<Long>)

    @Query("DELETE FROM photos WHERE chatId = :chatId")
    suspend fun deleteChat(chatId: Long)

    @Query(
        "SELECT chatId, messageId, caption, width, height, sizeBytes, date FROM photos " +
            "WHERE (:chatId = 0 OR chatId = :chatId) AND searchKey LIKE '%' || :query || '%' " +
            "ORDER BY date DESC, messageId DESC"
    )
    fun search(query: String, chatId: Long = 0): Flow<List<PhotoRow>>

    @Query("SELECT chatId, messageId, caption, width, height, sizeBytes, date FROM photos WHERE chatId = :chatId AND messageId = :messageId")
    fun byKey(chatId: Long, messageId: Long): Flow<List<PhotoRow>>

    @Query("SELECT chatId, messageId, caption, width, height, sizeBytes, date FROM photos WHERE (chatId || ':' || messageId) IN (:keys)")
    suspend fun byKeys(keys: List<String>): List<PhotoRow>

    @Query("SELECT miniThumb FROM photos WHERE chatId = :chatId AND messageId = :messageId")
    suspend fun miniThumb(chatId: Long, messageId: Long): ByteArray?

    @Query("SELECT * FROM photos ORDER BY chatId, messageId LIMIT :limit OFFSET :offset")
    suspend fun page(limit: Int, offset: Int): List<PhotoEntity>

    @Query("SELECT chatId, COUNT(*) AS count FROM photos GROUP BY chatId")
    fun countsByChat(): Flow<List<ChatCount>>
}

data class ChatCount(val chatId: Long, val count: Int)

@Dao
interface VideoDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertNew(videos: List<VideoEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(videos: List<VideoEntity>)

    @Query("DELETE FROM videos WHERE chatId = :chatId AND messageId IN (:ids)")
    suspend fun delete(chatId: Long, ids: List<Long>)

    @Query("DELETE FROM videos WHERE chatId = :chatId")
    suspend fun deleteChat(chatId: Long)

    @Query(
        "SELECT chatId, messageId, title, fileName, durationSec, date, positionMs FROM videos " +
            "WHERE (:chatId = 0 OR chatId = :chatId) AND searchKey LIKE '%' || :query || '%' " +
            "ORDER BY date DESC, messageId DESC"
    )
    fun search(query: String, chatId: Long = 0): Flow<List<VideoRow>>

    @Query("SELECT chatId, messageId, title, fileName, durationSec, date, positionMs FROM videos WHERE chatId = :chatId AND messageId = :messageId")
    fun byKey(chatId: Long, messageId: Long): Flow<List<VideoRow>>

    @Query("SELECT chatId, messageId, title, fileName, durationSec, date, positionMs FROM videos WHERE (chatId || ':' || messageId) IN (:keys)")
    suspend fun byKeys(keys: List<String>): List<VideoRow>

    @Query(
        "SELECT chatId, messageId, title, fileName, durationSec, date, positionMs FROM videos " +
            "WHERE positionMs > 0 ORDER BY lastWatched DESC LIMIT 20"
    )
    fun continueWatching(): Flow<List<VideoRow>>

    @Query("SELECT miniThumb FROM videos WHERE chatId = :chatId AND messageId = :messageId")
    suspend fun miniThumb(chatId: Long, messageId: Long): ByteArray?

    @Query("SELECT positionMs FROM videos WHERE chatId = :chatId AND messageId = :messageId")
    suspend fun position(chatId: Long, messageId: Long): Long?

    @Query("UPDATE videos SET positionMs = :positionMs, lastWatched = :now WHERE chatId = :chatId AND messageId = :messageId")
    suspend fun savePosition(chatId: Long, messageId: Long, positionMs: Long, now: Long = System.currentTimeMillis())

    @Query("SELECT chatId, COUNT(*) AS count FROM videos GROUP BY chatId")
    fun countsByChat(): Flow<List<ChatCount>>

    @Query("SELECT COUNT(*) FROM videos WHERE chatId = :chatId")
    suspend fun countFor(chatId: Long): Int

    @Query("SELECT * FROM videos ORDER BY chatId, messageId LIMIT :limit OFFSET :offset")
    suspend fun page(limit: Int, offset: Int): List<VideoEntity>
}

@Dao
interface ChannelDao {
    @Query("SELECT * FROM channels ORDER BY title COLLATE NOCASE")
    fun observeAll(): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channels")
    suspend fun all(): List<ChannelEntity>

    @Query("SELECT * FROM channels WHERE chatId = :chatId")
    suspend fun get(chatId: Long): ChannelEntity?

    @Upsert
    suspend fun upsert(channel: ChannelEntity)

    @Query("DELETE FROM channels WHERE chatId = :chatId")
    suspend fun delete(chatId: Long)
}

/**
 * One file that folder sync has paired with a channel post, so it is never uploaded or downloaded twice.
 * [path] is the file's path inside the synced folder. [direction]: 0 uploaded, 1 downloaded, 2 already on both sides.
 * [gone]: one side was already missing when deletion sync was turned on (or you chose to keep it), so the other side is
 * left alone.
 */
@Entity(tableName = "sync_map", primaryKeys = ["path"], indices = [Index(value = ["chatId", "messageId"])])
data class SyncEntity(
    val path: String,
    val chatId: Long,
    val messageId: Long,
    val sizeBytes: Long,
    val direction: Int,
    val time: Long,
    @ColumnInfo(defaultValue = "0") val gone: Boolean = false,
)

/** Just enough of a track to match playlist entries and synced files by name. */
data class TrackName(val chatId: Long, val messageId: Long, val fileName: String, val title: String, val artist: String) {
    val key: String get() = "$chatId:$messageId"
}

@Dao
interface SyncDao {
    @Upsert
    suspend fun upsert(entry: SyncEntity)

    @Query("SELECT * FROM sync_map WHERE chatId = :chatId")
    suspend fun forChat(chatId: Long): List<SyncEntity>

    @Query("SELECT * FROM sync_map")
    suspend fun all(): List<SyncEntity>

    @Query("SELECT * FROM sync_map WHERE chatId = :chatId AND messageId = :messageId LIMIT 1")
    suspend fun byMessage(chatId: Long, messageId: Long): SyncEntity?

    @Query("UPDATE sync_map SET messageId = :keep WHERE chatId = :chatId AND messageId = :old")
    suspend fun repoint(chatId: Long, old: Long, keep: Long)

    @Query("DELETE FROM sync_map WHERE path IN (:paths)")
    suspend fun delete(paths: List<String>)

    @Query("UPDATE sync_map SET gone = :gone WHERE path IN (:paths)")
    suspend fun setGone(paths: List<String>, gone: Boolean)
}

/** Album, genre and year read from a file's own tags (Telegram only keeps title and artist). */
@Entity(tableName = "track_tags", primaryKeys = ["chatId", "messageId"])
data class TagEntity(
    val chatId: Long,
    val messageId: Long,
    val album: String,
    val genre: String,
    val year: String,
)

/** A track with its tags, for the Sync section's filters. */
data class TaggedTrack(
    val chatId: Long,
    val messageId: Long,
    val title: String,
    val artist: String,
    val fileName: String,
    val durationSec: Int,
    val date: Int,
    val album: String?,
    val genre: String?,
    val year: String?,
) {
    fun toRow() = TrackRow(chatId, messageId, title, artist, fileName, durationSec, date)
}

@Dao
interface TagDao {
    @Upsert
    suspend fun upsert(tag: TagEntity)

    @Query("SELECT messageId FROM track_tags WHERE chatId = :chatId")
    suspend fun taggedIds(chatId: Long): List<Long>

    @Query(
        "SELECT t.chatId, t.messageId, t.title, t.artist, t.fileName, t.durationSec, t.date, g.album, g.genre, g.year " +
            "FROM tracks t LEFT JOIN track_tags g ON g.chatId = t.chatId AND g.messageId = t.messageId " +
            "WHERE t.chatId = :chatId ORDER BY t.date DESC, t.messageId DESC"
    )
    fun library(chatId: Long): Flow<List<TaggedTrack>>

    @Query("SELECT * FROM track_tags")
    fun all(): Flow<List<TagEntity>>

    @Query("SELECT * FROM track_tags WHERE chatId = :chatId AND messageId = :messageId")
    suspend fun get(chatId: Long, messageId: Long): TagEntity?

    /** The songs of one album in a channel (by the album tag), as "chatId:messageId". */
    @Query("SELECT chatId || ':' || messageId FROM track_tags WHERE chatId = :chatId AND album = :album COLLATE NOCASE")
    suspend fun keysOfAlbum(chatId: Long, album: String): List<String>
}

/** A playlist brought in from Poweramp or an M3U file. [keys] are the matched track keys, one per line, in order. */
@Entity(tableName = "playlists", primaryKeys = ["name"])
data class PlaylistEntity(
    val name: String,
    val source: String,
    val keys: String,
    val total: Int,
    val matched: Int,
    val updated: Long,
    /** Entries that weren't found in any channel, one per line (shown so you can see what's missing). */
    @ColumnInfo(defaultValue = "")
    val missing: String = "",
)

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlists ORDER BY name COLLATE NOCASE")
    fun all(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlists WHERE name = :name")
    suspend fun get(name: String): PlaylistEntity?

    @Upsert
    suspend fun upsertAll(list: List<PlaylistEntity>)

    @Upsert
    suspend fun upsert(p: PlaylistEntity)

    @Query("DELETE FROM playlists WHERE name = :name")
    suspend fun delete(name: String)

    @Query("SELECT name FROM playlists WHERE source = 'app'")
    suspend fun appNames(): List<String>

    @Query("DELETE FROM playlists WHERE source = :source AND name NOT IN (:keep)")
    suspend fun deleteMissing(source: String, keep: List<String>)
}

/** A playlist of videos or photos, made in the app. [kind] is "video" or "photo"; [keys] are item keys, one per line. */
@Entity(tableName = "media_playlists", primaryKeys = ["kind", "name"])
data class MediaPlaylistEntity(
    val kind: String,
    val name: String,
    val keys: String,
    val updated: Long,
) {
    val count: Int get() = if (keys.isBlank()) 0 else keys.count { it == '\n' } + 1
}

@Dao
interface MediaPlaylistDao {
    @Query("SELECT * FROM media_playlists WHERE kind = :kind ORDER BY name COLLATE NOCASE")
    fun all(kind: String): Flow<List<MediaPlaylistEntity>>

    @Query("SELECT * FROM media_playlists WHERE kind = :kind AND name = :name")
    suspend fun get(kind: String, name: String): MediaPlaylistEntity?

    @Upsert
    suspend fun upsert(p: MediaPlaylistEntity)

    @Query("DELETE FROM media_playlists WHERE kind = :kind AND name = :name")
    suspend fun delete(kind: String, name: String)
}

/** A song already copied to the phone for a channel saved there (so a deleted file isn't copied again). */
@Entity(tableName = "phone_copies", primaryKeys = ["chatId", "messageId"])
data class PhoneCopyEntity(val chatId: Long, val messageId: Long, val name: String, val time: Long)

@Dao
interface PhoneCopyDao {
    @Upsert
    suspend fun upsert(e: PhoneCopyEntity)

    @Query("SELECT messageId FROM phone_copies WHERE chatId = :chatId")
    suspend fun done(chatId: Long): List<Long>

    @Query("DELETE FROM phone_copies WHERE chatId = :chatId")
    suspend fun clear(chatId: Long)
}

@Database(
    entities = [
        TrackEntity::class, ChannelEntity::class, VideoEntity::class, PositionEntity::class, PhotoEntity::class,
        SyncEntity::class, PlaylistEntity::class, TagEntity::class, MediaPlaylistEntity::class, PhoneCopyEntity::class,
        PlayStatEntity::class,
    ],
    version = 11,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun tracks(): TrackDao
    abstract fun channels(): ChannelDao
    abstract fun videos(): VideoDao
    abstract fun positions(): PositionDao
    abstract fun photos(): PhotoDao
    abstract fun sync(): SyncDao
    abstract fun playlists(): PlaylistDao
    abstract fun tags(): TagDao
    abstract fun mediaPlaylists(): MediaPlaylistDao
    abstract fun phoneCopies(): PhoneCopyDao
    abstract fun stats(): PlayStatDao

    companion object {
        /** Adds the videos table. Channels that finished scanning continue with the new video phase. */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `videos` (`chatId` INTEGER NOT NULL, `messageId` INTEGER NOT NULL, " +
                        "`title` TEXT NOT NULL, `fileName` TEXT NOT NULL, `durationSec` INTEGER NOT NULL, " +
                        "`width` INTEGER NOT NULL, `height` INTEGER NOT NULL, `sizeBytes` INTEGER NOT NULL, " +
                        "`date` INTEGER NOT NULL, `miniThumb` BLOB, `searchKey` TEXT NOT NULL, " +
                        "`positionMs` INTEGER NOT NULL DEFAULT 0, `lastWatched` INTEGER NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY(`chatId`, `messageId`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_videos_chatId` ON `videos` (`chatId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_videos_date` ON `videos` (`date`)")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `positions` (`mediaId` TEXT NOT NULL, `positionMs` INTEGER NOT NULL, " +
                        "`updated` INTEGER NOT NULL, PRIMARY KEY(`mediaId`))"
                )
            }
        }

        /** Adds the photos table. Finished channels continue with a one-time photo pass. */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `photos` (`chatId` INTEGER NOT NULL, `messageId` INTEGER NOT NULL, " +
                        "`caption` TEXT NOT NULL, `width` INTEGER NOT NULL, `height` INTEGER NOT NULL, " +
                        "`sizeBytes` INTEGER NOT NULL, `date` INTEGER NOT NULL, `miniThumb` BLOB, " +
                        "`searchKey` TEXT NOT NULL, PRIMARY KEY(`chatId`, `messageId`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_photos_chatId` ON `photos` (`chatId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_photos_date` ON `photos` (`date`)")
            }
        }

        /** Adds folder sync pairing and imported playlists. */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `sync_map` (`path` TEXT NOT NULL, `chatId` INTEGER NOT NULL, " +
                        "`messageId` INTEGER NOT NULL, `sizeBytes` INTEGER NOT NULL, `direction` INTEGER NOT NULL, " +
                        "`time` INTEGER NOT NULL, PRIMARY KEY(`path`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_map_chatId_messageId` ON `sync_map` (`chatId`, `messageId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playlists` (`name` TEXT NOT NULL, `source` TEXT NOT NULL, " +
                        "`keys` TEXT NOT NULL, `total` INTEGER NOT NULL, `matched` INTEGER NOT NULL, " +
                        "`updated` INTEGER NOT NULL, PRIMARY KEY(`name`))"
                )
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `playlists` ADD COLUMN `missing` TEXT NOT NULL DEFAULT ''")
            }
        }

        /** Lets folder sync remember files that were already missing when deletion sync was turned on. */
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `sync_map` ADD COLUMN `gone` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** Album, genre and year from the files' own tags. */
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `track_tags` (`chatId` INTEGER NOT NULL, `messageId` INTEGER NOT NULL, " +
                        "`album` TEXT NOT NULL, `genre` TEXT NOT NULL, `year` TEXT NOT NULL, PRIMARY KEY(`chatId`, `messageId`))"
                )
            }
        }

        /** Playlists for videos and photos. */
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `media_playlists` (`kind` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                        "`keys` TEXT NOT NULL, `updated` INTEGER NOT NULL, PRIMARY KEY(`kind`, `name`))"
                )
            }
        }

        /** Songs copied to the phone for channels saved there. */
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `play_stats` (`mediaId` TEXT NOT NULL, `chatId` INTEGER NOT NULL, `title` TEXT NOT NULL, " +
                        "`artist` TEXT NOT NULL, `isVideo` INTEGER NOT NULL, `plays` INTEGER NOT NULL, `ms` INTEGER NOT NULL, " +
                        "`last` INTEGER NOT NULL, PRIMARY KEY(`mediaId`))"
                )
            }
        }

        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `phone_copies` (`chatId` INTEGER NOT NULL, `messageId` INTEGER NOT NULL, " +
                        "`name` TEXT NOT NULL, `time` INTEGER NOT NULL, PRIMARY KEY(`chatId`, `messageId`))"
                )
            }
        }

        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "library.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11)
                .build()
    }
}

/** How long and how often something was played, for the listening stats. */
@Entity(tableName = "play_stats")
data class PlayStatEntity(
    @androidx.room.PrimaryKey val mediaId: String,
    val chatId: Long,
    val title: String,
    val artist: String,
    val isVideo: Boolean,
    val plays: Int,
    val ms: Long,
    val last: Long,
)

@Dao
interface PlayStatDao {
    @Query("INSERT OR IGNORE INTO play_stats (mediaId, chatId, title, artist, isVideo, plays, ms, last) VALUES (:id, :chatId, :title, :artist, :isVideo, 0, 0, 0)")
    suspend fun ensure(id: String, chatId: Long, title: String, artist: String, isVideo: Boolean)

    @Query("UPDATE play_stats SET ms = ms + :ms, plays = plays + :plays, last = :now, title = :title, artist = :artist WHERE mediaId = :id")
    suspend fun bump(id: String, ms: Long, plays: Int, now: Long, title: String, artist: String)

    @androidx.room.Transaction
    suspend fun add(id: String, chatId: Long, title: String, artist: String, isVideo: Boolean, ms: Long, plays: Int) {
        ensure(id, chatId, title, artist, isVideo)
        bump(id, ms, plays, System.currentTimeMillis(), title, artist)
    }

    @Query("SELECT * FROM play_stats")
    suspend fun all(): List<PlayStatEntity>
}

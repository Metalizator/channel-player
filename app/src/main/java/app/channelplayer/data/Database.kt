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

    @Query("SELECT miniThumb FROM tracks WHERE chatId = :chatId AND messageId = :messageId")
    suspend fun miniThumb(chatId: Long, messageId: Long): ByteArray?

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

@Database(
    entities = [TrackEntity::class, ChannelEntity::class, VideoEntity::class, PositionEntity::class, PhotoEntity::class],
    version = 4,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun tracks(): TrackDao
    abstract fun channels(): ChannelDao
    abstract fun videos(): VideoDao
    abstract fun positions(): PositionDao
    abstract fun photos(): PhotoDao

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

        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "library.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .build()
    }
}

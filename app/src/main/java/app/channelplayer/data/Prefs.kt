package app.channelplayer.data

import android.content.Context
import app.channelplayer.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Small settings store. API credentials are entered by the user and only stored on the device. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Keys the user typed in. They win over the keys built into the app. */
    private val customApiId: Int get() = sp.getInt("api_id", 0)
    private val customApiHash: String get() = sp.getString("api_hash", "") ?: ""
    val hasCustomKeys: Boolean get() = customApiId != 0 && customApiHash.isNotBlank()
    val hasBuiltInKeys: Boolean get() = BuildConfig.TG_API_ID != 0 && BuildConfig.TG_API_HASH.isNotBlank()

    val apiId: Int get() = if (hasCustomKeys) customApiId else BuildConfig.TG_API_ID
    val apiHash: String get() = if (hasCustomKeys) customApiHash else BuildConfig.TG_API_HASH

    fun setCustomKeys(id: Int, hash: String) {
        sp.edit().putInt("api_id", id).putString("api_hash", hash.trim()).commit()
    }

    val hasApiCredentials: Boolean get() = apiId != 0 && apiHash.isNotBlank()

    /** Location of the auto-updated backup file (a document the user picked, e.g. on Google Drive). */
    var autoBackupUri: String?
        get() = sp.getString("auto_backup_uri", null)
        set(value) = sp.edit().putString("auto_backup_uri", value).apply()

    var lastAutoBackup: Long
        get() = sp.getLong("last_auto_backup", 0)
        set(value) = sp.edit().putLong("last_auto_backup", value).apply()

    private val _cacheLimitMb = MutableStateFlow(sp.getInt("cache_limit_mb", 2048))
    val cacheLimitMb: StateFlow<Int> = _cacheLimitMb

    fun setCacheLimitMb(value: Int) {
        sp.edit().putInt("cache_limit_mb", value).apply()
        _cacheLimitMb.value = value
    }

    private val _preloadCount = MutableStateFlow(sp.getInt("preload_count", 2))
    /** How many upcoming tracks are downloaded in the background while playing. */
    val preloadCount: StateFlow<Int> = _preloadCount

    fun setPreloadCount(value: Int) {
        sp.edit().putInt("preload_count", value).apply()
        _preloadCount.value = value
    }

    /** What happens when you leave a playing video: "pip", "audio" or "pause". */
    var videoLeaveMode: String
        get() = sp.getString("video_leave_mode", "pip") ?: "pip"
        set(value) = sp.edit().putString("video_leave_mode", value).apply()

    var developerMode: Boolean
        get() = sp.getBoolean("developer_mode", false)
        set(value) = sp.edit().putBoolean("developer_mode", value).apply()

    /** Saved scroll position of a list, so it reopens where you left it. */
    fun scrollPosition(list: String): Pair<Int, Int> =
        sp.getInt("scroll_${list}_index", 0) to sp.getInt("scroll_${list}_offset", 0)

    fun saveScrollPosition(list: String, index: Int, offset: Int) {
        sp.edit().putInt("scroll_${list}_index", index).putInt("scroll_${list}_offset", offset).apply()
    }

    /** Play the next video automatically (with a short countdown in the player). */
    var autoplayNextVideo: Boolean
        get() = sp.getBoolean("autoplay_next_video", true)
        set(value) = sp.edit().putBoolean("autoplay_next_video", value).apply()

    /** How a gallery is shown: 0 = grid, 1 = large, 2 = list with captions beside. */
    fun viewMode(list: String): Int = sp.getInt("view_$list", 0)
    fun setViewMode(list: String, mode: Int) = sp.edit().putInt("view_$list", mode).apply()

    fun clear() = sp.edit().clear().commit()
}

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

    // ---------- Folder sync ----------

    /** The phone folder that is kept in step with a channel (a document tree URI), or null. */
    var syncFolder: String?
        get() = sp.getString("sync_folder", null)
        set(value) = sp.edit().putString("sync_folder", value).apply()

    /** The channel the folder syncs with, 0 = none. */
    var syncChat: Long
        get() = sp.getLong("sync_chat", 0)
        set(value) = sp.edit().putLong("sync_chat", value).apply()

    var syncEnabled: Boolean
        get() = sp.getBoolean("sync_enabled", false)
        set(value) = sp.edit().putBoolean("sync_enabled", value).apply()

    var syncWifiOnly: Boolean
        get() = sp.getBoolean("sync_wifi_only", true)
        set(value) = sp.edit().putBoolean("sync_wifi_only", value).apply()

    /** Which channel tracks are copied to the phone: 0 none, 1 only posts newer than when sync was set up, 2 all. */
    var syncDownloadMode: Int
        get() = sp.getInt("sync_download_mode", 1)
        set(value) = sp.edit().putInt("sync_download_mode", value).apply()

    /** Unix time (seconds) when sync was set up; "new posts" means posts after this. */
    var syncSince: Long
        get() = sp.getLong("sync_since", 0)
        set(value) = sp.edit().putLong("sync_since", value).apply()

    /** Paused by you: no background runs until you tap Resume. */
    var syncPaused: Boolean
        get() = sp.getBoolean("sync_paused", false)
        set(value) = sp.edit().putBoolean("sync_paused", value).apply()

    var syncLastResult: String
        get() = sp.getString("sync_last_result", "") ?: ""
        set(value) = sp.edit().putString("sync_last_result", value).apply()

    // ---------- Deletion sync (each direction opt-in, off by default) ----------

    /** A song deleted from the phone folder also has its channel post deleted. */
    var syncDeletePosts: Boolean
        get() = sp.getBoolean("sync_delete_posts", false)
        set(value) = sp.edit().putBoolean("sync_delete_posts", value).apply()

    /** A post deleted in the channel also has its song deleted from the phone folder. */
    var syncDeleteFiles: Boolean
        get() = sp.getBoolean("sync_delete_files", false)
        set(value) = sp.edit().putBoolean("sync_delete_files", value).apply()

    /** Set when a direction is turned on: the next run only notes what is already missing, so older deletions are left alone. */
    var syncDeletePostsBaseline: Boolean
        get() = sp.getBoolean("sync_delete_posts_baseline", false)
        set(value) = sp.edit().putBoolean("sync_delete_posts_baseline", value).apply()

    var syncDeleteFilesBaseline: Boolean
        get() = sp.getBoolean("sync_delete_files_baseline", false)
        set(value) = sp.edit().putBoolean("sync_delete_files_baseline", value).apply()

    /** When the whole channel was last re-checked for deleted posts (ms). */
    var syncLastChannelCheck: Long
        get() = sp.getLong("sync_last_channel_check", 0)
        set(value) = sp.edit().putLong("sync_last_channel_check", value).apply()

    /** How many deletions are on hold because a lot disappeared at once and need your OK (0 = none). */
    var syncHeldPosts: Int
        get() = sp.getInt("sync_held_posts", 0)
        set(value) = sp.edit().putInt("sync_held_posts", value).apply()

    var syncHeldFiles: Int
        get() = sp.getInt("sync_held_files", 0)
        set(value) = sp.edit().putInt("sync_held_files", value).apply()

    /** You confirmed the held deletions; the next run goes ahead with them once. */
    var syncApprovePosts: Boolean
        get() = sp.getBoolean("sync_approve_posts", false)
        set(value) = sp.edit().putBoolean("sync_approve_posts", value).apply()

    var syncApproveFiles: Boolean
        get() = sp.getBoolean("sync_approve_files", false)
        set(value) = sp.edit().putBoolean("sync_approve_files", value).apply()

    /** Ask for fingerprint, face or the phone's PIN when the app opens. */
    var appLock: Boolean
        get() = sp.getBoolean("app_lock", false)
        set(value) = sp.edit().putBoolean("app_lock", value).apply()

    /** Lock again after being away this many seconds (0 = right away). */
    var appLockAfterSec: Int
        get() = sp.getInt("app_lock_after", 0)
        set(value) = sp.edit().putInt("app_lock_after", value).apply()

    /** Imported playlist names that were edited, renamed or deleted in the app, so a re-import doesn't bring them back. */
    var claimedPlaylists: Set<String>
        get() = sp.getStringSet("claimed_playlists", emptySet()) ?: emptySet()
        set(value) = sp.edit().putStringSet("claimed_playlists", value).apply()

    private val _pinnedPlaylists = MutableStateFlow(sp.getStringSet("pinned_playlists", emptySet())?.toSet() ?: emptySet())
    /** Playlists shown at the top of the list. */
    val pinnedPlaylists: StateFlow<Set<String>> = _pinnedPlaylists

    fun setPinnedPlaylists(value: Set<String>) {
        sp.edit().putStringSet("pinned_playlists", value).apply()
        _pinnedPlaylists.value = value
    }

    // ---------- Saving other channels to the phone (one way: channel → phone) ----------

    /** The folder picked once in Android's folder picker; each channel gets its own folder inside it. */
    var phoneParent: String?
        get() = sp.getString("phone_parent", null)
        set(value) = sp.edit().putString("phone_parent", value).apply()

    /** A channel saved to the phone: its folder (a document id inside [phoneParent]), all songs or only new ones. */
    data class PhoneCopy(val chatId: Long, val folderId: String, val allSongs: Boolean, val since: Int)

    private fun readPhoneCopies(): Map<Long, PhoneCopy> =
        (sp.getStringSet("phone_copies", emptySet()) ?: emptySet()).mapNotNull { line ->
            val p = line.split('|')
            if (p.size < 4) null else p[0].toLongOrNull()?.let { PhoneCopy(it, p[1], p[2] == "1", p[3].toIntOrNull() ?: 0) }
        }.associateBy { it.chatId }

    private val _phoneCopies = MutableStateFlow(readPhoneCopies())
    val phoneCopies: StateFlow<Map<Long, PhoneCopy>> = _phoneCopies

    fun setPhoneCopy(copy: PhoneCopy?, chatId: Long) {
        val now = _phoneCopies.value.toMutableMap()
        if (copy == null) now.remove(chatId) else now[chatId] = copy
        sp.edit().putStringSet("phone_copies", now.values.map { "${it.chatId}|${it.folderId}|${if (it.allSongs) 1 else 0}|${it.since}" }.toSet()).apply()
        _phoneCopies.value = now
    }

    private val _phoneHintOff = MutableStateFlow(
        (sp.getStringSet("phone_hint_off", emptySet()) ?: emptySet()).mapNotNull { it.toLongOrNull() }.toSet()
    )
    /** Channels where "This channel isn't saved to your phone" was closed. */
    val phoneHintOff: StateFlow<Set<Long>> = _phoneHintOff

    fun hidePhoneHint(chatId: Long) {
        val now = _phoneHintOff.value + chatId
        sp.edit().putStringSet("phone_hint_off", now.map { it.toString() }.toSet()).apply()
        _phoneHintOff.value = now
    }

    // ---------- Hidden mode ----------

    private val _hiddenChats = MutableStateFlow(
        (sp.getStringSet("hidden_chats", emptySet()) ?: emptySet()).mapNotNull { it.toLongOrNull() }.toSet()
    )
    /** Channels hidden while hidden mode is on. */
    val hiddenChats: StateFlow<Set<Long>> = _hiddenChats

    fun setHiddenChats(ids: Set<Long>) {
        sp.edit().putStringSet("hidden_chats", ids.map { it.toString() }.toSet()).apply()
        _hiddenChats.value = ids
    }

    private val _hiding = MutableStateFlow(sp.getBoolean("hiding", false))
    /** True while hidden channels are hidden. */
    val hiding: StateFlow<Boolean> = _hiding

    fun setHiding(on: Boolean) {
        sp.edit().putBoolean("hiding", on).apply()
        _hiding.value = on
    }

    /** Salted hash of the hidden-mode PIN ("salt:hash"), or null when none is set. */
    var hiddenPin: String?
        get() = sp.getString("hidden_pin", null)
        set(value) = sp.edit().putString("hidden_pin", value).apply()

    /** Salted hash of the one-time recovery code, for accounts without a Telegram password. */
    var hiddenRecovery: String?
        get() = sp.getString("hidden_recovery", null)
        set(value) = sp.edit().putString("hidden_recovery", value).apply()

    // ---------- Fun ----------

    private val _retro = MutableStateFlow(sp.getBoolean("retro", false))
    /** Cassette look for the player. */
    val retro: StateFlow<Boolean> = _retro

    fun setRetro(on: Boolean) {
        sp.edit().putBoolean("retro", on).apply()
        _retro.value = on
    }

    /** When listening stats started counting (Unix ms), 0 before the first play. */
    var statsSince: Long
        get() = sp.getLong("stats_since", 0L)
        set(value) = sp.edit().putLong("stats_since", value).apply()

    private val _theme = MutableStateFlow(sp.getInt("theme", 0))
    /** Which neon theme the app uses (see NeonTheme). */
    val theme: StateFlow<Int> = _theme

    fun setTheme(id: Int) {
        sp.edit().putInt("theme", id).apply()
        _theme.value = id
    }

    private val _aliases = MutableStateFlow(
        sp.all.filterKeys { it.startsWith("alias_") }.mapNotNull { (k, v) -> k.removePrefix("alias_").toLongOrNull()?.let { it to (v as? String).orEmpty() } }.toMap()
    )
    /** Your own display names for channels, by chat id. */
    val aliases: StateFlow<Map<Long, String>> = _aliases

    fun setAlias(chatId: Long, name: String?) {
        if (name.isNullOrBlank()) sp.edit().remove("alias_$chatId").apply() else sp.edit().putString("alias_$chatId", name.trim()).apply()
        _aliases.value = if (name.isNullOrBlank()) _aliases.value - chatId else _aliases.value + (chatId to name.trim())
    }

    fun clear() = sp.edit().clear().commit()
}

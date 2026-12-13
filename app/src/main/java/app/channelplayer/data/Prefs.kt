package app.channelplayer.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Small settings store. API credentials are entered by the user and only stored on the device. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var apiId: Int
        get() = sp.getInt("api_id", 0)
        set(value) = sp.edit().putInt("api_id", value).apply()

    var apiHash: String
        get() = sp.getString("api_hash", "") ?: ""
        set(value) = sp.edit().putString("api_hash", value).apply()

    val hasApiCredentials: Boolean get() = apiId != 0 && apiHash.isNotBlank()

    private val _cacheLimitMb = MutableStateFlow(sp.getInt("cache_limit_mb", 2048))
    val cacheLimitMb: StateFlow<Int> = _cacheLimitMb

    fun setCacheLimitMb(value: Int) {
        sp.edit().putInt("cache_limit_mb", value).apply()
        _cacheLimitMb.value = value
    }

    fun clear() = sp.edit().clear().commit()
}

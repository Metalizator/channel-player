package app.channelplayer.data

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.FileProvider
import app.channelplayer.BuildConfig
import dev.g000sha256.tdl.TdlResult
import dev.g000sha256.tdl.dto.ChatListMain
import dev.g000sha256.tdl.dto.MessageDocument
import dev.g000sha256.tdl.dto.SearchMessagesFilterDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File

data class AvailableUpdate(val build: Int, val notes: String, val chatId: Long, val messageId: Long)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val update: AvailableUpdate) : UpdateState
    data class Downloading(val update: AvailableUpdate) : UpdateState
    data class Failed(val message: String) : UpdateState
    data object NotConfigured : UpdateState
}

/**
 * Finds new versions of the app in the Telegram updates channel (posted there by the GitHub build)
 * and installs them. Android only accepts an update signed with the same key as the installed app,
 * so a file from anywhere else can't replace it.
 */
class UpdateManager(private val context: Context, private val telegram: Telegram) {

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state

    val channelId: Long get() = BuildConfig.TG_UPDATE_CHAT
    val currentBuild: Int get() = BuildConfig.VERSION_CODE

    suspend fun check(): UpdateState {
        if (channelId == 0L) return UpdateState.NotConfigured.also { _state.value = it }
        _state.value = UpdateState.Checking
        val result = try {
            find()?.let { UpdateState.Available(it) } ?: UpdateState.UpToDate
        } catch (e: Exception) {
            Log.w(TAG, "Update check failed", e)
            UpdateState.Failed(
                if (e is TelegramException && e.code == 400) "Join the updates channel to get updates." else "Couldn't check for updates: ${e.message}"
            )
        }
        _state.value = result
        return result
    }

    /** Every build posted to the updates channel, newest first, with its notes (for the changelog). */
    suspend fun history(): List<AvailableUpdate> {
        if (channelId == 0L) return emptyList()
        val client = telegram.client
        if (client.getChat(channelId) is TdlResult.Failure) client.getChats(ChatListMain(), 500)
        val regex = Regex("#channelplayer build (\\d+)")
        val out = ArrayList<AvailableUpdate>()
        var from = 0L
        repeat(5) {
            val page = tg {
                client.searchChatMessages(chatId = channelId, query = "", fromMessageId = from, offset = 0, limit = 50, filter = SearchMessagesFilterDocument())
            }
            if (page.messages.isEmpty()) return@repeat
            for (m in page.messages) {
                val doc = m.content as? MessageDocument ?: continue
                val caption = doc.caption.text
                val build = regex.find(caption)?.groupValues?.get(1)?.toIntOrNull() ?: continue
                val notes = caption.lines().drop(1).takeWhile { !it.startsWith("#channelplayer") }.joinToString("\n").trim()
                out += AvailableUpdate(build, notes, m.chatId, m.id)
            }
            from = page.messages.last().id
        }
        return out.distinctBy { it.build }.sortedByDescending { it.build }
    }

    private suspend fun find(): AvailableUpdate? {
        val client = telegram.client
        if (client.getChat(channelId) is TdlResult.Failure) {
            // TDLib only knows chats it has loaded; load the chat list and try again.
            client.getChats(ChatListMain(), 500)
        }
        val page = tg {
            client.searchChatMessages(
                chatId = channelId, query = "", fromMessageId = 0, offset = 0, limit = 20,
                filter = SearchMessagesFilterDocument(),
            )
        }
        val regex = Regex("#channelplayer build (\\d+)")
        return page.messages.asSequence()
            .mapNotNull { m ->
                val doc = m.content as? MessageDocument ?: return@mapNotNull null
                if (!doc.document.fileName.endsWith(".apk")) return@mapNotNull null
                val caption = doc.caption.text
                val build = regex.find(caption)?.groupValues?.get(1)?.toIntOrNull() ?: return@mapNotNull null
                val notes = caption.lines().drop(1).takeWhile { !it.startsWith("#channelplayer") }.joinToString("\n").trim()
                AvailableUpdate(build, notes, m.chatId, m.id)
            }
            .maxByOrNull { it.build }
            ?.takeIf { it.build > currentBuild }
    }

    /** Downloads the APK and opens Android's installer. */
    suspend fun install(update: AvailableUpdate) {
        _state.value = UpdateState.Downloading(update)
        try {
            val message = tg { telegram.client.getMessage(update.chatId, update.messageId) }
            val doc = (message.content as MessageDocument).document.document
            val file = tg { telegram.client.downloadFile(doc.id, 32, 0, 0, true) }
            val target = withContext(Dispatchers.IO) {
                val dir = File(context.cacheDir, "updates").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                File(dir, "update-${update.build}.apk").also { File(file.local.path).copyTo(it, overwrite = true) }
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", target)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            _state.value = UpdateState.Available(update)
        } catch (e: Exception) {
            Log.w(TAG, "Update install failed", e)
            _state.value = UpdateState.Failed("Update download failed: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "Updates"
    }
}

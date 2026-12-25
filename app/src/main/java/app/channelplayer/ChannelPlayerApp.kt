package app.channelplayer

import android.app.Application
import app.channelplayer.data.AppDatabase
import app.channelplayer.data.BackupManager
import app.channelplayer.playback.Preloader
import app.channelplayer.data.LibraryRepository
import app.channelplayer.data.Prefs
import app.channelplayer.data.Telegram
import app.channelplayer.data.MediaSaver
import app.channelplayer.data.UpdateManager
import app.channelplayer.data.FolderSync
import app.channelplayer.data.Playlists
import app.channelplayer.data.SongWriter
import app.channelplayer.sync.SyncWorker
import app.channelplayer.playback.PlayerConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class ChannelPlayerApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        app.channelplayer.ui.AppLock.install(this, container.prefs)
    }
}

/** Simple manual dependency container that lives as long as the process. */
class AppContainer(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val prefs = Prefs(app)
    val db = AppDatabase.build(app)
    val telegram = Telegram(app, prefs, scope)
    val library = LibraryRepository(telegram, db, prefs, scope)
    val preloader = Preloader(telegram, scope)
    val backup = BackupManager(app, prefs, db, telegram)
    val updates = UpdateManager(app, telegram)
    val saver = MediaSaver(app, telegram)
    val sync = FolderSync(app, prefs, db, telegram, library)
    val songWriter = SongWriter(app, prefs, db, telegram, library)
    val playlists = Playlists(app, prefs, db)

    init {
        library.onScanFinished = { backup.autoBackupIfDue() }
        SyncWorker.schedule(app, prefs)
    }

    /** Created on first use from the main thread. */
    val player by lazy { PlayerConnection(app) }
}

val Application.container: AppContainer get() = (this as ChannelPlayerApp).container

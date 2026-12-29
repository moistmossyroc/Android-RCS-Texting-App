package app.rcstext

import android.app.Application
import android.content.Context
import app.rcstext.data.ContactBook
import app.rcstext.data.MessageRepository
import app.rcstext.notify.BackupJob
import app.rcstext.notify.ComputerBackupJob
import app.rcstext.notify.ComputerLineService
import app.rcstext.notify.MessageNotifier
import app.rcstext.notify.PictureTextJob
import app.rcstext.notify.SyncJob
import app.rcstext.ui.AppSettings
import app.rcstext.ui.Avatars
import app.rcstext.ui.ChatLock
import app.rcstext.ui.DayAndNight
import app.rcstext.ui.Notices

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(DayAndNight)
        registerActivityLifecycleCallbacks(Notices)
        ChatLock.start(this)
        SyncJob.schedule(this)
        BackupJob.schedule(this)
        ComputerBackupJob.schedule(this)
        if (settings.repliesFromComputer) ComputerLineService.update(this)
        PictureTextJob.schedule(this)
        if (settings.quickCompose) notifier // brings its line in the drawer back after a restart
        contacts.refresh {} // so an alert that starts the app can show the picture
    }

    val settings by lazy { AppSettings(this) }
    val notifier by lazy { MessageNotifier(this) }
    val contacts by lazy { ContactBook(this) }
    val avatars by lazy { Avatars(this) }
    val repository by lazy { MessageRepository(this, notifier) }
}

val Context.app: App get() = applicationContext as App

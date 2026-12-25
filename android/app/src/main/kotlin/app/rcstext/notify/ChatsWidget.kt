package app.rcstext.notify

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.SpannableString
import android.text.style.StyleSpan
import android.widget.RemoteViews
import app.rcstext.R
import app.rcstext.app
import app.rcstext.model.Conversation
import app.rcstext.ui.ConversationListActivity
import app.rcstext.ui.NewChatActivity
import app.rcstext.ui.Palette
import app.rcstext.ui.ThreadActivity
import app.rcstext.ui.currentPalette
import app.rcstext.utils.shortTime

/** Pinned chats first, then the latest, on the home screen. */
class ChatsWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) { shown = null; refresh(context) }

    companion object {
        private const val MOST_CHATS = 12
        /** What is on the home screen now, so it is only drawn again when something changed. */
        private var shown: List<Any>? = null

        /** On the main thread, whenever messages may have changed. */
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, ChatsWidget::class.java))
            if (ids.isEmpty()) return
            val repository = context.app.repository
            repository.load({ store ->
                val chats = repository.sorter.sort(store.conversations()).filterNot { it.isSpam }
                val palette = context.currentPalette()
                val picked = chats.take(MOST_CHATS)
                val unreadCount = chats.count { it.isUnread }
                val content = listOf(palette, unreadCount) + picked
                if (content == shown) null else (content to draw(context, palette, picked, unreadCount))
            }) { fresh ->
                if (fresh == null) return@load
                shown = fresh.first
                manager.updateAppWidget(ids, fresh.second)
            }
        }

        private fun draw(context: Context, palette: Palette, chats: List<Conversation>, unreadCount: Int): RemoteViews {
            fun open(target: Intent, code: Int, flags: Int = PendingIntent.FLAG_IMMUTABLE) =
                PendingIntent.getActivity(context, code, target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or flags)
            val views = RemoteViews(context.packageName, R.layout.widget)
            views.setColorStateList(android.R.id.background, "setBackgroundTintList", ColorStateList.valueOf(palette.background))
            views.setInt(R.id.widget_bar, "setBackgroundColor", palette.accent)
            views.setTextColor(R.id.widget_title, palette.onAccent)
            views.setTextViewText(R.id.widget_title, if (unreadCount == 0) "Messages" else "Messages  \u2022  $unreadCount unread")
            views.setColorStateList(R.id.widget_new, "setImageTintList", ColorStateList.valueOf(palette.onAccent))
            views.setOnClickPendingIntent(R.id.widget_bar, open(Intent(context, ConversationListActivity::class.java), 1))
            views.setOnClickPendingIntent(R.id.widget_new, open(Intent(context, NewChatActivity::class.java), 2))
            // Android fills in which chat was tapped, so this one has to be changeable.
            views.setPendingIntentTemplate(R.id.widget_list, open(Intent(context, ThreadActivity::class.java), 3, PendingIntent.FLAG_MUTABLE))
            val rows = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1)
            chats.forEach { rows.addItem(it.id.hashCode().toLong(), row(context, palette, it)) }
            views.setRemoteAdapter(R.id.widget_list, rows.build())
            return views
        }

        private fun row(context: Context, palette: Palette, chat: Conversation) = RemoteViews(context.packageName, R.layout.widget_row).apply {
            fun strong(text: String): CharSequence = if (chat.isUnread) SpannableString(text).apply { setSpan(StyleSpan(Typeface.BOLD), 0, length, 0) } else text
            setImageViewBitmap(R.id.widget_picture, context.app.avatars.pictureOf(chat))
            setTextViewText(R.id.widget_name, strong(chat.name.ifEmpty { "Unknown" }))
            setTextViewText(R.id.widget_text, strong(if (chat.isPrivate) "Locked" else chat.preview.ifEmpty { "Attachment" }))
            setTextViewText(R.id.widget_time, shortTime(chat.lastMessageAt, System.currentTimeMillis()))
            setTextColor(R.id.widget_name, palette.text)
            setTextColor(R.id.widget_text, if (chat.isUnread) palette.text else palette.dimText)
            setTextColor(R.id.widget_time, if (chat.isUnread) palette.accent else palette.dimText)
            setOnClickFillInIntent(R.id.widget_row, ThreadActivity.fillIn(chat.id))
        }
    }
}

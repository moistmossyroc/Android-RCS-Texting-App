package app.rcstext.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import app.rcstext.utils.copyText
import android.widget.TextView
import android.widget.VideoView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import app.rcstext.R
import app.rcstext.app
import app.rcstext.data.MessageRepository
import app.rcstext.data.mediaFolder
import app.rcstext.model.Attachment
import app.rcstext.model.SavedFile
import app.rcstext.utils.EventLog
import app.rcstext.utils.fullTime
import java.io.File
import java.util.concurrent.Executors

/** A chat's photos and videos, full screen and in the order they were sent. Swipe for the one before or after. */
class ViewerActivity : Activity(), MessageRepository.Listener, ShowsChat {
    override val shownChatId: String? get() = items.firstOrNull()?.conversationId
    private lateinit var pager: RecyclerView
    private lateinit var bars: List<View>
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var seekBar: SeekBar
    private val thumbnails by lazy { Thumbnails(this) }
    private var items: List<SavedFile> = emptyList()
    private var shownAt = -1
    private var player: VideoView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pager = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
            itemAnimator = null
            setHasFixedSize(true)
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) = noteShown()
            })
        }
        PagerSnapHelper().attachToRecyclerView(pager)
        title = label("", 17, -1, singleLine = true)
        subtitle = label("", 13, 0xCCFFFFFF.toInt(), singleLine = true)
        val top = row().apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xB0000000.toInt(), 0))
            fun add(icon: Int, name: String, action: () -> Unit) = addView(iconButton(icon, name, -1, action), LinearLayout.LayoutParams(dp(46), dp(56)))
            add(R.drawable.ic_back, "Back", ::finish)
            addView(column().apply { setPadding(dp(6), 0, dp(6), 0); addView(title); addView(subtitle) }, stretch())
            add(R.drawable.ic_share, "Share") { current()?.let { if (it.attachment.path.isEmpty()) showToast("Still saving it") else shareFile(it.attachment) } }
            add(R.drawable.ic_more, "More", ::showMore)
        }
        seekBar = SeekBar(this).apply {
            val tint = ColorStateList.valueOf(currentPalette().highlight)
            progressTintList = tint
            thumbTintList = tint
            visibility = View.GONE
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, position: Int, isByUser: Boolean) { if (isByUser) player?.seekTo(position) }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }
        bars = listOf(top, seekBar)
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(pager, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(top, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP))
            addView(seekBar, FrameLayout.LayoutParams(MATCH, dp(48), Gravity.BOTTOM))
            setOnApplyWindowInsetsListener { _, insets ->
                val around = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                top.setPadding(around.left, around.top, around.right, dp(14))
                (seekBar.layoutParams as FrameLayout.LayoutParams).setMargins(dp(12), 0, dp(12), around.bottom + dp(12))
                WindowInsets.CONSUMED
            }
        }
        setContentView(root)
        window.insetsController?.setSystemBarsAppearance(0, android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        load()
    }

    /** Also when a file has been fetched meanwhile. */
    private fun load() {
        val messageId = intent.getStringExtra(EXTRA_MESSAGE) ?: return finish()
        val position = intent.getIntExtra(EXTRA_POSITION, 0)
        app.repository.load({ it.picturesAround(messageId) }) { found ->
            if (isDestroyed || found == items) return@load
            if (found.isEmpty() || ChatLock.isLocked(this, found.first().conversationId)) return@load finish()
            val isFirst = items.isEmpty()
            val before = current()?.attachment
            items = found
            if (isFirst) pager.adapter = Pages() else if (player == null) pager.adapter?.notifyDataSetChanged()
            val target = items.indexOfFirst { it.attachment.messageId == (before?.messageId ?: messageId) && it.attachment.position == (before?.position ?: position) }
            pager.scrollToPosition(target.coerceAtLeast(0))
            pager.post(::noteShown)
        }
    }

    override fun onStart() { super.onStart(); app.repository.addListener(this); app.repository.onScreenShown(null) }
    override fun onStop() { stopVideo(); app.repository.removeListener(this); app.repository.onScreenHidden(null); super.onStop() }
    override fun onDataChanged() { if (items.any { it.attachment.path.isEmpty() }) load() }

    private fun current(): SavedFile? = items.getOrNull(shownAt)

    private fun noteShown() {
        val layout = pager.layoutManager as LinearLayoutManager
        val at = layout.findFirstCompletelyVisibleItemPosition()
        if (at < 0 || at == shownAt && title.text.isNotEmpty()) return
        if (at != shownAt) stopVideo()
        shownAt = at
        val item = items.getOrNull(at) ?: return
        title.text = item.chatName
        subtitle.text = "${at + 1} of ${items.size} \u2022 ${fullTime(item.sentAt)}"
        if (item.attachment.path.isEmpty() && item.attachment.sourceId.isNotEmpty()) app.repository.saveNow(item.attachment)
    }

    private fun toggleBars() {
        val isShown = bars[0].alpha == 1f
        bars.forEach { it.animate().alpha(if (isShown) 0f else 1f).setDuration(160).start() }
        window.insetsController?.apply { if (isShown) hide(WindowInsets.Type.statusBars()) else show(WindowInsets.Type.statusBars()) }
    }

    private fun showMore() {
        val item = current() ?: return
        val file = item.attachment
        val isHere = file.path.isNotEmpty()
        showMenu(listOfNotNull(
            if (isHere) BarAction(R.drawable.ic_album, "Save to gallery") { MessageActions(this).saveToGallery(listOf(file)) } else null,
            BarAction(R.drawable.ic_message_line, "Go to its message") {
                app.repository.load({ it.message(file.messageId) }) { if (!isDestroyed) startActivity(ThreadActivity.intent(this, item.conversationId, it).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)) }
            },
            if (isHere && file.isImage) BarAction(R.drawable.ic_select, "Words in the picture") { showWords(file) } else null,
            if (isHere) BarAction(R.drawable.ic_forward, "Open in another app") { openElsewhere(file) } else null,
        ))
    }

    private fun showWords(file: Attachment) = fileThread.execute {
        val words = app.repository.pictures.wordsIn(file)
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            if (words.isBlank()) return@runOnUiThread showToast("No words found in it")
            val text = label(words, 16, currentPalette().text).apply { setTextIsSelectable(true); setPadding(dp(20), 0, dp(20), dp(12)) }
            showDialog("In the picture", ScrollView(this).apply { addView(text) }, okayText = "COPY ALL", cancelText = "CLOSE") { copyText(words); showToast("Copied") }
        }
    }

    // ---- video

    private fun play(page: Page, file: Attachment) {
        stopVideo()
        val video = VideoView(this)
        player = video
        page.root.addView(video, 1, FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER))
        page.playIcon.visibility = View.GONE
        video.setOnPreparedListener { seekBar.max = video.duration; seekBar.visibility = View.VISIBLE; followVideo(video) }
        video.setOnCompletionListener { stopVideo() }
        video.setOnErrorListener { _, _, _ -> stopVideo(); showToast("This video can't be played here. Try More, Open in another app."); true }
        video.setVideoPath(File(mediaFolder(this), file.path).path)
        video.start()
    }

    private fun followVideo(video: VideoView) {
        if (player !== video) return
        seekBar.progress = video.currentPosition
        seekBar.postDelayed({ followVideo(video) }, 200)
    }

    private fun stopVideo() {
        val video = player ?: return
        player = null
        video.stopPlayback()
        val root = video.parent as? FrameLayout
        root?.removeView(video)
        (root?.tag as? Page)?.playIcon?.visibility = View.VISIBLE
        seekBar.visibility = View.GONE
    }

    private fun onVideoTap(page: Page, file: Attachment) {
        val video = player
        when {
            file.path.isEmpty() -> showToast("Still saving it")
            video == null -> play(page, file)
            video.isPlaying -> { video.pause(); page.playIcon.visibility = View.VISIBLE }
            else -> { video.start(); page.playIcon.visibility = View.GONE }
        }
    }

    private class Page(val root: FrameLayout, val picture: ZoomImageView, val playIcon: ImageView, val note: TextView) : RecyclerView.ViewHolder(root)

    private inner class Pages : RecyclerView.Adapter<Page>() {
        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Page {
            lateinit var page: Page
            val picture = ZoomImageView(this@ViewerActivity) {
                val file = items.getOrNull(page.bindingAdapterPosition)?.attachment
                if (file?.isVideo == true) onVideoTap(page, file) else toggleBars()
            }
            val icon = ImageView(this@ViewerActivity).apply { setImageResource(R.drawable.ic_play); isClickable = false }
            val note = label("Saving it now", 15, 0xCCFFFFFF.toInt())
            val root = FrameLayout(this@ViewerActivity).apply {
                layoutParams = ViewGroup.LayoutParams(MATCH, MATCH)
                addView(picture, FrameLayout.LayoutParams(MATCH, MATCH))
                addView(icon, FrameLayout.LayoutParams(dp(72), dp(72), Gravity.CENTER))
                addView(note, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
            }
            page = Page(root, picture, icon, note)
            root.tag = page
            return page
        }

        override fun onBindViewHolder(page: Page, position: Int) {
            val file = items[position].attachment
            page.playIcon.visibility = if (file.isVideo) View.VISIBLE else View.GONE
            page.note.visibility = if (file.isOnPhone) View.GONE else View.VISIBLE
            page.note.text = if (file.sourceId.isEmpty()) "Google Messages doesn't have this file" else "Saving it now"
            page.picture.contentDescription = file.kindLabel
            page.picture.setImageDrawable(null)
            page.picture.tag = null
            if (!file.isOnPhone) return
            if (file.isVideo) thumbnails.show(file, page.picture, resources.displayMetrics.widthPixels) else showPicture(file, page.picture)
        }
    }

    /** In far more detail than a thumbnail, for zooming, but never more than can be drawn. */
    private fun showPicture(file: Attachment, view: ZoomImageView) {
        val key = file.path.ifEmpty { file.source }
        view.tag = key
        thread.execute {
            val picture = runCatching { decode(file) }.onFailure { EventLog.addError("showing a picture", it) }.getOrNull()
            view.post {
                if (view.tag != key || isDestroyed) return@post
                if (picture == null) showToast("That picture can't be shown")
                view.setImageDrawable(picture)
                (picture as? AnimatedImageDrawable)?.start()
            }
        }
    }

    private fun decode(file: Attachment): Drawable {
        val source = if (file.path.isEmpty()) ImageDecoder.createSource(contentResolver, android.net.Uri.parse("content://mms/part/${file.sourceId}"))
        else ImageDecoder.createSource(File(mediaFolder(this), file.path))
        return ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
            val largest = maxOf(info.size.width, info.size.height)
            if (largest > LARGEST_SIDE) decoder.setTargetSampleSize((largest + LARGEST_SIDE - 1) / LARGEST_SIDE)
        }
    }

    companion object {
        private const val LARGEST_SIDE = 4096
        private const val EXTRA_MESSAGE = "message"
        private const val EXTRA_POSITION = "position"
        private val thread = Executors.newSingleThreadExecutor()
        fun intent(context: Context, attachment: Attachment): Intent =
            Intent(context, ViewerActivity::class.java).putExtra(EXTRA_MESSAGE, attachment.messageId).putExtra(EXTRA_POSITION, attachment.position)
    }
}

package app.rcstext.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import app.rcstext.data.mediaFolder
import app.rcstext.model.Attachment
import app.rcstext.model.Message
import app.rcstext.utils.bubbleTime
import app.rcstext.utils.separatorTime
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId

/** Draws a chat on A4-sized pages, in points. Photos are small copies, so the file stays small. */
class ChatPdf(private val context: Context, private val chatName: String) {
    private val document = PdfDocument()
    private var page: PdfDocument.Page? = null
    private var y = 0f
    private var pictures = 0
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f; color = Color.BLACK }
    private val smallPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 8f; color = 0xFF666666.toInt() }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 18f; color = Color.BLACK }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun write(messages: List<Message>, isGroup: Boolean, output: OutputStream) {
        try {
            text(chatName, titlePaint, isRight = false, bubble = null)
            y += 6
            var lastDay = 0L
            var lastSender: String? = null
            messages.filter { it.isInExports }.forEach { message ->
                val day = Instant.ofEpochMilli(message.sentAt).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
                if (day != lastDay) {
                    y += 8
                    text(separatorTime(message.sentAt, 0).substringBefore(" \u2022"), smallPaint, isRight = false, bubble = null)
                    lastSender = null
                }
                lastDay = day
                val sender = if (message.isIncoming) message.senderName.ifEmpty { chatName } else ""
                if (isGroup && message.isIncoming && sender != lastSender) text(sender, smallPaint, isRight = false, bubble = null)
                lastSender = sender
                draw(message)
            }
            page?.let(document::finishPage)
            document.writeTo(output)
        } finally { document.close() }
    }

    private fun draw(message: Message) {
        val isRight = !message.isIncoming && !message.isSystem
        val color = if (message.isSystem) null else if (isRight) 0xFFD3E6FB.toInt() else 0xFFEDEDED.toInt()
        message.attachments.forEach { file ->
            val picture = if (file.isImage && file.isOnPhone && pictures < MOST_PICTURES) small(file) else null
            if (picture != null) picture(picture, isRight) else text("[${file.kindLabel}${if (file.name.isEmpty()) "" else " ${file.name}"}]", textPaint, isRight, color)
        }
        if (message.text.isNotEmpty()) text(message.text.trimEnd(), textPaint, isRight, color)
        text(bubbleTime(message.sentAt, message.sentAt), smallPaint, isRight, bubble = null)
        y += 3
    }

    private fun canvas(needed: Float): Canvas {
        page?.takeIf { y + needed <= HEIGHT - MARGIN }?.let { return it.canvas }
        page?.let(document::finishPage)
        y = MARGIN
        return document.startPage(PdfDocument.PageInfo.Builder(WIDTH, HEIGHT, document.pages.size + 1).create()).also { page = it }.canvas
    }

    /** Goes on over the next pages when it is too long for this one. */
    private fun text(content: String, paint: TextPaint, isRight: Boolean, bubble: Int?) {
        val layout = StaticLayout.Builder.obtain(content, 0, content.length, paint, COLUMN).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
        val widest = (0 until layout.lineCount).maxOf { layout.getLineMax(it) }
        val padding = if (bubble == null) 0f else 6f
        val left = if (isRight) WIDTH - MARGIN - padding - widest else MARGIN + padding
        var line = 0
        while (line < layout.lineCount) {
            val lineHeight = (layout.getLineBottom(line) - layout.getLineTop(line)).toFloat()
            val canvas = canvas(lineHeight + 2 * padding + if (bubble == null) 0f else TIME_LINE)
            val room = HEIGHT - MARGIN - y - 2 * padding - if (bubble == null) 0f else TIME_LINE
            val top = layout.getLineTop(line)
            var next = line + 1
            while (next < layout.lineCount && layout.getLineBottom(next) - top <= room) next++
            val height = (layout.getLineBottom(next - 1) - top).toFloat()
            if (bubble != null) canvas.drawRoundRect(RectF(left - padding, y, left + widest + padding, y + height + 2 * padding), 7f, 7f, bubblePaint.apply { color = bubble })
            canvas.save()
            canvas.clipRect(left - 1, y + padding, left + COLUMN + 1, y + padding + height)
            canvas.translate(left, y + padding - top)
            layout.draw(canvas)
            canvas.restore()
            y += height + 2 * padding + 1
            line = next
        }
    }

    private fun picture(picture: Bitmap, isRight: Boolean) {
        val scale = minOf(PICTURE / picture.width, PICTURE / picture.height, 1f)
        val (width, height) = picture.width * scale to picture.height * scale
        val left = if (isRight) WIDTH - MARGIN - width else MARGIN
        canvas(height + TIME_LINE).drawBitmap(picture, null, RectF(left, y, left + width, y + height), Paint(Paint.FILTER_BITMAP_FLAG))
        y += height + 2
        pictures++
        picture.recycle()
    }

    private fun small(file: Attachment): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(File(mediaFolder(context), file.path))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize(maxOf(1, maxOf(info.size.width, info.size.height) / PICTURE_PIXELS))
        }
    }.getOrNull()

    private companion object {
        const val WIDTH = 595
        const val HEIGHT = 842
        const val MARGIN = 40f
        const val COLUMN = 340
        const val PICTURE = 170f
        const val TIME_LINE = 14f // stays on the page of its message
        const val PICTURE_PIXELS = 480
        const val MOST_PICTURES = 400 // all of them are held in memory until the file is written
    }
}

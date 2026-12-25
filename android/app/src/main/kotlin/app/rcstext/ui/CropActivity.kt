package app.rcstext.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.rcstext.R
import app.rcstext.data.mediaFolder
import app.rcstext.utils.CropBox
import app.rcstext.utils.EventLog
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs

/** Crops and turns a photo before it is sent. Works on the app's own copy; the original in the gallery isn't touched. */
class CropActivity : Activity() {
    private lateinit var cropView: CropView
    private val shapeButtons = ArrayList<TextView>()
    private var isSaving = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val name = intent.getStringExtra(EXTRA_FILE) ?: return finish()
        val palette = currentPalette()
        cropView = CropView(this)
        val tools = row().apply {
            gravity = Gravity.CENTER
            addView(iconButton(R.drawable.ic_rotate, "Turn", palette.text) { cropView.turn() }, LinearLayout.LayoutParams(dp(56), dp(56)))
            SHAPES.forEach { (shapeName, ratio) ->
                val button = label(shapeName, 15, palette.text).apply {
                    gravity = Gravity.CENTER
                    background = rippleRow(palette)
                    setOnClickListener { cropView.setShape(ratio); markShape(this, palette) }
                }
                shapeButtons += button
                addView(button, LinearLayout.LayoutParams(dp(60), dp(56)))
            }
        }
        val content = column().apply {
            addView(cropView, LinearLayout.LayoutParams(MATCH, 0, 1f))
            addView(tools, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        setScreen(palette, pageToolbar(palette, "Crop", BarAction(R.drawable.ic_done, "Done") { save(name) }), content)
        markShape(shapeButtons.first(), palette)
        thread.execute {
            val picture = runCatching { decode(File(mediaFolder(this), name)) }.onFailure { EventLog.addError("opening a photo to crop", it) }.getOrNull()
            runOnUiThread { if (picture == null) { showToast("This photo can't be edited"); finish() } else cropView.show(picture) }
        }
    }

    private fun markShape(chosen: TextView, palette: Palette) =
        shapeButtons.forEach { it.setTextColor(if (it === chosen) palette.highlight else palette.text) }

    private fun decode(file: File): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val scale = LARGEST_SIDE / maxOf(info.size.width, info.size.height)
        if (scale < 1) decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
    }

    private fun save(name: String) {
        if (isSaving) return
        if (!cropView.isChanged) return finish()
        isSaving = true
        thread.execute {
            val isPng = name.endsWith(".png", ignoreCase = true)
            val target = File(mediaFolder(this), "sent-${UUID.randomUUID()}.${if (isPng) "png" else "jpg"}")
            val isSaved = runCatching {
                val picture = checkNotNull(cropView.cropped())
                val format = if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                target.outputStream().use { check(picture.compress(format, 92, it)) }
            }.onFailure { EventLog.addError("cropping", it); target.delete() }.isSuccess
            runOnUiThread {
                if (isSaved) setResult(RESULT_OK, Intent().putExtra(EXTRA_FILE, target.name)) else showToast("The photo couldn't be saved")
                finish()
            }
        }
    }

    companion object {
        const val EXTRA_FILE = "file"
        private const val LARGEST_SIDE = 4096f
        private val SHAPES = listOf("Free" to null, "1:1" to 1f, "4:3" to 4f / 3, "3:4" to 3f / 4, "16:9" to 16f / 9)
        private val thread = Executors.newSingleThreadExecutor()
        fun intent(context: Context, fileName: String): Intent = Intent(context, CropActivity::class.java).putExtra(EXTRA_FILE, fileName)
    }
}

/** The photo with a box over it. Drag a corner or side to resize the box, or its middle to move it. */
private class CropView(context: Context) : View(context) {
    private var picture: Bitmap? = null
    private var box = CropBox(0f, 0f, 0f, 0f)
    private var ratio: Float? = null
    private var isTurned = false
    private var sides = CropBox.Sides(false, false, false, false)
    private var isMoving = false
    private var lastX = 0f
    private var lastY = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shown = RectF()

    val isChanged: Boolean get() = picture?.let { isTurned || box != CropBox.largest(it.width.toFloat(), it.height.toFloat(), null) } == true

    fun show(newPicture: Bitmap) { picture = newPicture; resetBox() }
    fun setShape(newRatio: Float?) { ratio = newRatio; resetBox() }

    fun turn() {
        val old = picture ?: return
        isTurned = true
        show(Bitmap.createBitmap(old, 0, 0, old.width, old.height, Matrix().apply { postRotate(90f) }, true))
    }

    fun cropped(): Bitmap? = picture?.let {
        val left = box.left.toInt().coerceIn(0, it.width - 1)
        val top = box.top.toInt().coerceIn(0, it.height - 1)
        Bitmap.createBitmap(it, left, top, box.width.toInt().coerceIn(1, it.width - left), box.height.toInt().coerceIn(1, it.height - top))
    }

    private fun resetBox() {
        picture?.let { box = CropBox.largest(it.width.toFloat(), it.height.toFloat(), ratio) }
        placePicture()
        invalidate()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) = placePicture()

    private fun placePicture() {
        val image = picture ?: return
        val margin = context.dp(24)
        val scale = minOf((width - 2f * margin) / image.width, (height - 2f * margin) / image.height)
        val left = (width - image.width * scale) / 2
        val top = (height - image.height * scale) / 2
        shown.set(left, top, left + image.width * scale, top + image.height * scale)
    }

    private fun scale() = shown.width() / (picture?.width ?: 1)

    private fun boxOnScreen() = scale().let { RectF(shown.left + box.left * it, shown.top + box.top * it, shown.left + box.right * it, shown.top + box.bottom * it) }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val image = picture ?: return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val onScreen = boxOnScreen()
                val reach = context.dp(28)
                val isInReach = RectF(onScreen).apply { inset(-reach.toFloat(), -reach.toFloat()) }.contains(event.x, event.y)
                sides = CropBox.Sides(
                    isInReach && abs(event.x - onScreen.left) < reach, isInReach && abs(event.y - onScreen.top) < reach,
                    isInReach && abs(event.x - onScreen.right) < reach, isInReach && abs(event.y - onScreen.bottom) < reach,
                )
                isMoving = sides.isNone && onScreen.contains(event.x, event.y)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (event.x - lastX) / scale()
                val dy = (event.y - lastY) / scale()
                val pictureWidth = image.width.toFloat()
                val pictureHeight = image.height.toFloat()
                if (isMoving) box = box.moved(dx, dy, pictureWidth, pictureHeight)
                else if (!sides.isNone) box = box.resized(sides, dx, dy, pictureWidth, pictureHeight, minOf(pictureWidth, pictureHeight) / 10, ratio)
                invalidate()
            }
        }
        lastX = event.x
        lastY = event.y
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val image = picture ?: return
        canvas.drawBitmap(image, null, shown, paint)
        val frame = boxOnScreen()
        paint.style = Paint.Style.FILL
        paint.color = 0xAA000000.toInt()
        canvas.drawRect(shown.left, shown.top, shown.right, frame.top, paint)
        canvas.drawRect(shown.left, frame.bottom, shown.right, shown.bottom, paint)
        canvas.drawRect(shown.left, frame.top, frame.left, frame.bottom, paint)
        canvas.drawRect(frame.right, frame.top, shown.right, frame.bottom, paint)
        paint.style = Paint.Style.STROKE
        paint.color = 0x88FFFFFF.toInt()
        paint.strokeWidth = context.dp(1).toFloat()
        for (third in 1..2) {
            val x = frame.left + frame.width() * third / 3
            val y = frame.top + frame.height() * third / 3
            canvas.drawLine(x, frame.top, x, frame.bottom, paint)
            canvas.drawLine(frame.left, y, frame.right, y, paint)
        }
        paint.color = -1
        canvas.drawRect(frame, paint)
        paint.strokeWidth = context.dp(4).toFloat()
        val arm = context.dp(18).toFloat()
        for (x in listOf(frame.left to 1, frame.right to -1)) for (y in listOf(frame.top to 1, frame.bottom to -1)) {
            canvas.drawLine(x.first, y.first, x.first + arm * x.second, y.first, paint)
            canvas.drawLine(x.first, y.first, x.first, y.first + arm * y.second, paint)
        }
        paint.color = -1
        paint.style = Paint.Style.FILL
    }
}

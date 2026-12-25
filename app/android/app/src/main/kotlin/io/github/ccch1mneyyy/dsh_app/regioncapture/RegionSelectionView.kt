package io.github.ccch1mneyyy.dsh_app.regioncapture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Frozen-frame drag selector shared by the full-screen Activity and accessibility overlay. */
internal class RegionSelectionView(
    context: Context,
    private val source: Bitmap,
    private val hint: String,
    private val onSelected: (RectF, Int, Int) -> Unit,
    private val onCancel: (() -> Unit)? = null,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dimPaint = Paint().apply { color = Color.argb(126, 0, 0, 0) }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = Color.WHITE
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.rgb(67, 151, 255)
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(24, 28, 36) }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 14f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val sizePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 13f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val cancelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 22f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val destination = RectF()
    private val selection = RectF()
    private val hintBounds = RectF()
    private val labelBounds = RectF()
    private val cancelBounds = RectF()
    private var startX = 0f
    private var startY = 0f
    private var currentX = 0f
    private var currentY = 0f
    private var dragging = false
    private var cancelPressed = false
    private var finishing = false

    init {
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(Color.BLACK)
    }

    fun release() {
        finishing = true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP && !finishing && onCancel != null) {
                finishing = true
                onCancel()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (finishing) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!finishing && cancelBounds.contains(event.x, event.y)) {
                    cancelPressed = true
                    return true
                }
                startX = event.x.coerceIn(0f, width.toFloat())
                startY = event.y.coerceIn(0f, height.toFloat())
                currentX = startX
                currentY = startY
                dragging = true
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (cancelPressed) return true
                if (dragging) {
                    currentX = event.x.coerceIn(0f, width.toFloat())
                    currentY = event.y.coerceIn(0f, height.toFloat())
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (cancelPressed) {
                    cancelPressed = false
                    if (!finishing && cancelBounds.contains(event.x, event.y)) {
                        finishing = true
                        onCancel?.invoke()
                    }
                    return true
                }
                if (!dragging) return true
                currentX = event.x.coerceIn(0f, width.toFloat())
                currentY = event.y.coerceIn(0f, height.toFloat())
                dragging = false
                val rect = RectF(min(startX, currentX), min(startY, currentY), max(startX, currentX), max(startY, currentY))
                val minimum = max(12f * density, 12f)
                if (rect.width() < minimum || rect.height() < minimum) {
                    invalidate()
                    return true
                }
                performClick()
                finishing = true
                invalidate()
                onSelected(rect, width, height)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelPressed = false
                dragging = false
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val viewWidth = width.toFloat()
        val viewHeight = height.toFloat()
        if (viewWidth <= 0f || viewHeight <= 0f) return
        destination.set(0f, 0f, viewWidth, viewHeight)
        val cancelRadius = 22f * density
        cancelBounds.set(
            viewWidth - 16f * density - cancelRadius * 2,
            20f * density,
            viewWidth - 16f * density,
            20f * density + cancelRadius * 2,
        )
        canvas.drawBitmap(source, null, destination, imagePaint)
        canvas.drawRect(0f, 0f, viewWidth, viewHeight, dimPaint)
        if (!finishing) {
            canvas.drawCircle(cancelBounds.centerX(), cancelBounds.centerY(), cancelRadius, pillPaint)
            val metrics = cancelPaint.fontMetrics
            val baseline = cancelBounds.centerY() - (metrics.ascent + metrics.descent) / 2f
            canvas.drawText("×", cancelBounds.centerX(), baseline, cancelPaint)
        }
        if (!dragging) {
            drawHint(canvas, viewWidth)
            return
        }
        selection.set(
            min(startX, currentX),
            min(startY, currentY),
            max(startX, currentX),
            max(startY, currentY),
        )
        val saved = canvas.save()
        canvas.clipRect(selection)
        canvas.drawBitmap(source, null, destination, imagePaint)
        canvas.restoreToCount(saved)
        canvas.drawRect(selection, borderPaint)
        val inset = 1.5f * density
        selection.inset(inset, inset)
        if (selection.width() > 0f && selection.height() > 0f) canvas.drawRect(selection, accentPaint)
        selection.inset(-inset, -inset)
        val pixelWidth = (selection.width() * source.width / viewWidth).roundToInt()
        val pixelHeight = (selection.height() * source.height / viewHeight).roundToInt()
        drawSizeLabel(canvas, "$pixelWidth × $pixelHeight", selection, viewWidth, viewHeight)
    }

    private fun drawHint(canvas: Canvas, viewWidth: Float) {
        if (hint.isEmpty()) return
        val padX = 16f * density
        val padY = 9f * density
        val width = hintPaint.measureText(hint) + padX * 2
        val metrics = hintPaint.fontMetrics
        val height = metrics.descent - metrics.ascent + padY * 2
        val left = ((viewWidth - width) / 2f).coerceAtLeast(8f * density)
        val top = 24f * density
        hintBounds.set(left, top, left + width, top + height)
        val radius = 10f * density
        canvas.drawRoundRect(hintBounds, radius, radius, pillPaint)
        val baseline = hintBounds.centerY() - (metrics.ascent + metrics.descent) / 2f
        canvas.drawText(hint, hintBounds.centerX(), baseline, hintPaint)
    }

    private fun drawSizeLabel(canvas: Canvas, text: String, rect: RectF, viewWidth: Float, viewHeight: Float) {
        val padX = 10f * density
        val padY = 6f * density
        val width = sizePaint.measureText(text) + padX * 2
        val metrics = sizePaint.fontMetrics
        val height = metrics.descent - metrics.ascent + padY * 2
        var left = rect.left
        if (left + width > viewWidth) left = viewWidth - width
        left = left.coerceAtLeast(0f)
        var top = rect.top - height - 8f * density
        if (top < 0f) top = rect.bottom + 8f * density
        if (top + height > viewHeight) top = (viewHeight - height).coerceAtLeast(0f)
        labelBounds.set(left, top, left + width, top + height)
        val radius = 6f * density
        canvas.drawRoundRect(labelBounds, radius, radius, pillPaint)
        val baseline = labelBounds.centerY() - (metrics.ascent + metrics.descent) / 2f
        canvas.drawText(text, labelBounds.centerX(), baseline, sizePaint)
    }
}

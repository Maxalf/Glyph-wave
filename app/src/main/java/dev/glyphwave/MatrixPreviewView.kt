package dev.glyphwave

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.min

/** Mostra nell'app lo stesso frame inviato alla Glyph Matrix. */
class MatrixPreviewView(ctx: Context) : View(ctx) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private var mask: BooleanArray? = null
    private var maskN = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val s = min(w, (resources.displayMetrics.density * 300).toInt())
        setMeasuredDimension(w, s)
    }

    override fun onDraw(canvas: Canvas) {
        val n = GlyphWaveService.matrixSize
        if (mask == null || maskN != n) { mask = GlyphRenderer(n).mask; maskN = n }
        val m = mask!!
        val frame = GlyphWaveService.lastFrame
        val size = min(width, height).toFloat()
        val left = (width - size) / 2f
        canvas.drawCircle(width / 2f, height / 2f, size / 2f, bg)
        val inner = size * 0.84f
        val cell = inner / n
        val ox = left + (size - inner) / 2f
        val oy = (height - inner) / 2f
        val r = cell * 0.36f
        for (y in 0 until n) for (x in 0 until n) {
            val i = y * n + x
            if (!m[i]) continue
            val v = if (frame != null && frame.size == n * n) frame[i] / 4095f else 0f
            val g = (30 + 225 * v).toInt()
            paint.color = Color.rgb(g, g, g)
            canvas.drawCircle(ox + (x + 0.5f) * cell, oy + (y + 0.5f) * cell, r, paint)
        }
        postInvalidateOnAnimation()
    }
}

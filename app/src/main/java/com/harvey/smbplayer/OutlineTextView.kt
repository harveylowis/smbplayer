package com.harvey.smbplayer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.widget.TextView

/** TextView dengan garis tepi (outline). Tebal dan warna tepi bisa diatur; hanya digambar ulang saat teks berganti. */
class OutlineTextView(ctx: Context) : TextView(ctx) {
    var strokeColor: Int = Color.BLACK
    var strokeWidthPx: Float = 0f
    private var drawing = false

    // Mencegah setTextColor() di dalam onDraw memicu gambar ulang tanpa henti
    override fun invalidate() {
        if (!drawing) super.invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (strokeWidthPx > 0f) {
            drawing = true
            val fill = currentTextColor
            val p = paint
            p.style = Paint.Style.STROKE
            p.strokeWidth = strokeWidthPx
            p.strokeJoin = Paint.Join.ROUND
            setTextColor(strokeColor)
            super.onDraw(canvas)
            p.style = Paint.Style.FILL
            setTextColor(fill)
            drawing = false
        }
        super.onDraw(canvas)
    }
}

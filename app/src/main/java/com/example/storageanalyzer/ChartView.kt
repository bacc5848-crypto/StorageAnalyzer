package com.example.storageanalyzer

import android.content.Context
import android.graphics.*
import android.view.View

class ChartView(c: Context) : View(c) {
    var data: List<Pair<String, Long>> = emptyList()
    var centerText = ""
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    companion object {
        val colors = intArrayOf(
            0xFF1E88E5.toInt(), 0xFFE53935.toInt(), 0xFF43A047.toInt(), 0xFFFB8C00.toInt(),
            0xFF8E24AA.toInt(), 0xFF00ACC1.toInt(), 0xFF6D4C41.toInt(), 0xFFBDBDBD.toInt()
        )
        fun colorFor(i: Int) = colors[i % colors.size]
    }

    override fun onMeasure(w: Int, h: Int) {
        val s = MeasureSpec.getSize(w)
        setMeasuredDimension(s, (s * 0.8f).toInt())
    }

    override fun onDraw(c: Canvas) {
        val total = data.sumOf { it.second }.toFloat()
        if (total <= 0f) return
        val d = minOf(width, height) * 0.92f
        val cx = width / 2f; val cy = height / 2f
        val r = RectF(cx - d / 2, cy - d / 2, cx + d / 2, cy + d / 2)
        var a = -90f
        p.style = Paint.Style.FILL
        data.forEachIndexed { i, pair ->
            p.color = colorFor(i)
            val sw = 360f * pair.second / total
            c.drawArc(r, a, sw, true, p)
            a += sw
        }
        p.color = Color.WHITE
        c.drawCircle(cx, cy, d * 0.3f, p)
        p.color = Color.DKGRAY
        p.textAlign = Paint.Align.CENTER
        p.textSize = d * 0.08f
        p.isFakeBoldText = true
        val lines = centerText.split("\n")
        lines.forEachIndexed { i, t -> c.drawText(t, cx, cy + (i - (lines.size - 1) / 2f) * p.textSize * 1.3f + p.textSize / 3, p) }
    }
}

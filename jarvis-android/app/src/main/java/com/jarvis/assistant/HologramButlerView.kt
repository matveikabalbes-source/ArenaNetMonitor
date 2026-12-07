package com.jarvis.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.sin

class HologramButlerView(context: Context) : View(context) {
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(95, 220, 255); style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(24, 65, 205, 255); style = Paint.Style.FILL }
    private val dim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(95, 60, 180, 230); style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private var speaking = false
    private var tick = 0f

    init { setLayerType(View.LAYER_TYPE_SOFTWARE, null) }

    fun setSpeaking(value: Boolean) {
        speaking = value
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        tick += 0.07f
        val sx = width / 300f
        val sy = height / 620f
        canvas.save()
        canvas.scale(sx, sy)
        val pulse = 0.5f + 0.5f * sin(tick.toDouble()).toFloat()
        glow.strokeWidth = 2.1f
        glow.alpha = 155 + (pulse * 75).toInt()
        glow.setShadowLayer(13f, 0f, 0f, Color.rgb(30, 190, 255))
        dim.strokeWidth = 1.2f
        // Projection beam and floating scan lines
        val beam = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(15, 70, 205, 255); style = Paint.Style.FILL }
        canvas.drawOval(72f, 55f, 228f, 570f, beam)
        for (i in 0..10) {
            val y = 92f + i * 42f + (pulse * 8f)
            glow.alpha = 35
            canvas.drawLine(105f, y, 195f, y, glow)
        }
        // Butler silhouette: head, neck, tailored jacket and legs
        glow.alpha = 225
        canvas.drawCircle(150f, 125f, 25f, glow)
        canvas.drawCircle(150f, 125f, 19f, dim)
        canvas.drawLine(140f, 153f, 140f, 168f, glow)
        canvas.drawLine(160f, 153f, 160f, 168f, glow)
        val torso = Path().apply {
            moveTo(132f, 166f); lineTo(119f, 176f); lineTo(108f, 270f)
            lineTo(123f, 286f); lineTo(177f, 286f); lineTo(192f, 270f)
            lineTo(181f, 176f); lineTo(168f, 166f); lineTo(150f, 185f); close()
        }
        canvas.drawPath(torso, fill)
        canvas.drawPath(torso, glow)
        // Shirt, tie and jacket lapels
        glow.alpha = 190
        val shirt = Path().apply { moveTo(139f, 166f); lineTo(150f, 187f); lineTo(161f, 166f); lineTo(155f, 220f); lineTo(145f, 220f); close() }
        canvas.drawPath(shirt, dim)
        val tie = Path().apply { moveTo(147f, 188f); lineTo(153f, 188f); lineTo(156f, 230f); lineTo(150f, 242f); lineTo(144f, 230f); close() }
        canvas.drawPath(tie, glow)
        canvas.drawLine(130f, 180f, 148f, 218f, dim)
        canvas.drawLine(170f, 180f, 152f, 218f, dim)
        // Arms: restrained folded-at-rest pose, open explanatory gesture while speaking
        val gesture = if (speaking) sin(tick.toDouble() * 2.0).toFloat() else 0f
        val leftHandX = if (speaking) 72f + gesture * 13f else 119f
        val leftHandY = if (speaking) 214f + gesture * 12f else 245f
        val rightHandX = if (speaking) 228f - gesture * 12f else 181f
        val rightHandY = if (speaking) 226f - gesture * 9f else 245f
        glow.strokeWidth = 8f
        canvas.drawLine(119f, 180f, 105f, 220f, glow)
        canvas.drawLine(105f, 220f, leftHandX, leftHandY, glow)
        canvas.drawLine(181f, 180f, 195f, 220f, glow)
        canvas.drawLine(195f, 220f, rightHandX, rightHandY, glow)
        canvas.drawCircle(leftHandX, leftHandY, 5f, glow)
        canvas.drawCircle(rightHandX, rightHandY, 5f, glow)
        glow.strokeWidth = 8f
        // Legs and polished shoes
        canvas.drawLine(132f, 285f, 128f, 410f, glow)
        canvas.drawLine(168f, 285f, 172f, 410f, glow)
        canvas.drawLine(128f, 410f, 123f, 520f, glow)
        canvas.drawLine(172f, 410f, 177f, 520f, glow)
        canvas.drawLine(123f, 520f, 105f, 530f, glow)
        canvas.drawLine(177f, 520f, 195f, 530f, glow)
        canvas.drawLine(132f, 290f, 168f, 290f, dim)
        // Projector base with light rings
        glow.strokeWidth = 2.5f
        glow.alpha = 210
        canvas.drawOval(82f, 548f, 218f, 574f, glow)
        canvas.drawOval(96f, 552f, 204f, 570f, dim)
        val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(180, 18, 60, 82); style = Paint.Style.FILL }
        canvas.drawOval(100f, 555f, 200f, 568f, base)
        canvas.drawOval(100f, 555f, 200f, 568f, glow)
        glow.clearShadowLayer()
        canvas.restore()
        postInvalidateDelayed(60)
    }
}

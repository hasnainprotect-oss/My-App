package com.hasnain.aimoverlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PointF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Draws the aim lines.
 * Handles (moved in EDIT mode): two table corners, cue ball, object ball, pocket, ball-size dot.
 */
class AimView(context: Context) : View(context) {

    var editing = false

    private val tl = PointF()      // table top-left (inner cushion)
    private val br = PointF()      // table bottom-right
    private val cue = PointF()     // white ball
    private val obj = PointF()     // ball to hit
    private val pocket = PointF()  // target pocket
    private var r = 0f             // ball radius in px
    private var ready = false

    private var drag: Int = -1     // 0 tl, 1 br, 2 cue, 3 obj, 4 pocket, 5 size
    private val prefs = context.getSharedPreferences("aim", Context.MODE_PRIVATE)

    private val d = resources.displayMetrics.density

    private fun stroke(color: Int, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = w * d
        strokeCap = Paint.Cap.ROUND
    }

    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.FILL
    }

    private val shadow = stroke(0x99000000.toInt(), 4.5f)
    private val white = stroke(Color.WHITE, 2.2f)
    private val green = stroke(0xFF00E676.toInt(), 2.2f)
    private val cyan = stroke(0xFF40C4FF.toInt(), 1.8f)
    private val red = stroke(0xFFFF5252.toInt(), 2.2f)
    private val faint = stroke(0xBBFFFFFF.toInt(), 1.5f).apply {
        pathEffect = DashPathEffect(floatArrayOf(10 * d, 8 * d), 0f)
    }
    private val tableLine = stroke(0xFFFFD740.toInt(), 1.5f).apply {
        pathEffect = DashPathEffect(floatArrayOf(6 * d, 6 * d), 0f)
    }
    private val handleFill = fill(0x55FFFFFF)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12 * d
        setShadowLayer(3 * d, 0f, 0f, Color.BLACK)
    }

    private var key = "L"   // separate layout for landscape and portrait

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == 0 || h == 0) return
        key = if (w >= h) "L" else "P"
        load(w.toFloat(), h.toFloat(), false)
        ready = true
        invalidate()
    }

    private fun load(wf: Float, hf: Float, reset: Boolean) {
        fun f(name: String, def: Float) = if (reset) def else prefs.getFloat(key + name, def)
        tl.set(f("tlx", wf * 0.19f), f("tly", hf * 0.24f))
        br.set(f("brx", wf * 0.81f), f("bry", hf * 0.91f))
        cue.set(f("cx", wf * 0.35f), f("cy", hf * 0.57f))
        obj.set(f("ox", wf * 0.60f), f("oy", hf * 0.45f))
        pocket.set(f("px", br.x), f("py", tl.y))
        r = f("r", min(wf, hf) * 0.018f)
    }

    /** Puts every handle back to its default place (long-press on AIM button). */
    fun reset() {
        if (width == 0) return
        load(width.toFloat(), height.toFloat(), true)
        save()
        invalidate()
    }

    private fun save() {
        prefs.edit()
            .putFloat(key + "tlx", tl.x).putFloat(key + "tly", tl.y)
            .putFloat(key + "brx", br.x).putFloat(key + "bry", br.y)
            .putFloat(key + "cx", cue.x).putFloat(key + "cy", cue.y)
            .putFloat(key + "ox", obj.x).putFloat(key + "oy", obj.y)
            .putFloat(key + "px", pocket.x).putFloat(key + "py", pocket.y)
            .putFloat(key + "r", r)
            .apply()
    }

    private fun sizeDot(): PointF {
        val off = r + 14 * d
        val x = if (cue.x + off < width - 10 * d) cue.x + off else cue.x - off
        val y = if (cue.y - off > 10 * d) cue.y - off else cue.y + off
        return PointF(x, y)
    }

    private fun line(c: Canvas, a: PointF, b: PointF, p: Paint) {
        c.drawLine(a.x, a.y, b.x, b.y, shadow)
        c.drawLine(a.x, a.y, b.x, b.y, p)
    }

    private fun circle(c: Canvas, p: PointF, rad: Float, paint: Paint) {
        c.drawCircle(p.x, p.y, rad, shadow)
        c.drawCircle(p.x, p.y, rad, paint)
    }

    /** Path of a ball rolling from [start] in [dir], bouncing off the cushions. */
    private fun bouncePath(start: PointF, dir: PointF, bounces: Int): List<PointF> {
        val minX = min(tl.x, br.x) + r
        val maxX = max(tl.x, br.x) - r
        val minY = min(tl.y, br.y) + r
        val maxY = max(tl.y, br.y) - r
        val pts = ArrayList<PointF>()
        if (maxX <= minX || maxY <= minY) return pts
        var px = start.x.coerceIn(minX, maxX)
        var py = start.y.coerceIn(minY, maxY)
        var dx = dir.x
        var dy = dir.y
        pts.add(PointF(px, py))
        repeat(bounces + 1) {
            val tx = when {
                dx > 1e-6f -> (maxX - px) / dx
                dx < -1e-6f -> (minX - px) / dx
                else -> Float.MAX_VALUE
            }
            val ty = when {
                dy > 1e-6f -> (maxY - py) / dy
                dy < -1e-6f -> (minY - py) / dy
                else -> Float.MAX_VALUE
            }
            val t = min(tx, ty)
            if (t == Float.MAX_VALUE || t < 0f) return pts
            px += dx * t
            py += dy * t
            pts.add(PointF(px, py))
            if (tx <= ty) dx = -dx
            if (ty <= tx) dy = -dy
        }
        return pts
    }

    private fun drawPath(c: Canvas, pts: List<PointF>, p: Paint) {
        for (i in 0 until pts.size - 1) line(c, pts[i], pts[i + 1], p)
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        if (!ready) return

        // Direction object ball must travel to reach the pocket
        val opx = pocket.x - obj.x
        val opy = pocket.y - obj.y
        val opLen = hypot(opx, opy)
        if (opLen < 1f) return
        val ux = opx / opLen
        val uy = opy / opLen

        // Ghost ball: where the cue ball must be at the moment of contact
        val ghost = PointF(obj.x - ux * 2 * r, obj.y - uy * 2 * r)

        // Aim direction from cue ball to ghost ball
        val ax0 = ghost.x - cue.x
        val ay0 = ghost.y - cue.y
        val aLen = hypot(ax0, ay0)
        if (aLen < 1f) return
        val ax = ax0 / aLen
        val ay = ay0 / aLen

        val possible = ax * ux + ay * uy > 0.02f   // cut angle under ~89 degrees
        val aimPaint = if (possible) white else red

        // Long guideline with cushion bounces (useful for bank shots)
        drawPath(c, bouncePath(cue, PointF(ax, ay), 3), faint)

        // Cue ball -> contact point
        line(c, cue, ghost, aimPaint)
        circle(c, ghost, r, aimPaint)

        if (possible) {
            // Object ball -> pocket
            line(c, obj, pocket, green)
            // Cue ball after contact (90 degree rule)
            val dot = ax * ux + ay * uy
            var tx = ax - dot * ux
            var ty = ay - dot * uy
            val tLen = hypot(tx, ty)
            if (tLen > 0.05f) {
                tx /= tLen; ty /= tLen
                drawPath(c, bouncePath(ghost, PointF(tx, ty), 1), cyan)
            }
        }

        if (editing) {
            c.drawRect(min(tl.x, br.x), min(tl.y, br.y), max(tl.x, br.x), max(tl.y, br.y), tableLine)
            val hs = 12 * d
            for (p in listOf(tl, br)) {
                c.drawRect(p.x - hs, p.y - hs, p.x + hs, p.y + hs, handleFill)
                c.drawRect(p.x - hs, p.y - hs, p.x + hs, p.y + hs, tableLine)
            }
            c.drawCircle(cue.x, cue.y, r, handleFill)
            circle(c, cue, r, white)
            circle(c, obj, r, stroke(0xFFFFEB3B.toInt(), 2.5f))
            circle(c, pocket, 14 * d, green)
            val sd = sizeDot()
            c.drawCircle(sd.x, sd.y, 8 * d, fill(0xFFFF9800.toInt()))
            c.drawText("Safed", cue.x - r, cue.y + r + 16 * d, label)
            c.drawText("Nishana", obj.x - r, obj.y + r + 16 * d, label)
            c.drawText("Pocket", pocket.x - 18 * d, pocket.y + 30 * d, label)
            c.drawText("Size", sd.x + 10 * d, sd.y - 6 * d, label)
            c.drawText("Kona", tl.x + 16 * d, tl.y + 20 * d, label)
            c.drawText("Kona", br.x - 50 * d, br.y - 16 * d, label)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!editing) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val handles = listOf(tl, br, cue, obj, pocket, sizeDot())
                var best = -1
                var bestDist = 40 * d
                // size dot first, then the rest
                val order = listOf(5, 2, 3, 4, 0, 1)
                for (i in order) {
                    val h = handles[i]
                    val dist = hypot(e.x - h.x, e.y - h.y)
                    if (dist < bestDist) {
                        bestDist = dist
                        best = i
                    }
                }
                drag = best
            }
            MotionEvent.ACTION_MOVE -> {
                when (drag) {
                    0 -> tl.set(e.x, e.y)
                    1 -> br.set(e.x, e.y)
                    2 -> cue.set(e.x, e.y)
                    3 -> obj.set(e.x, e.y)
                    4 -> pocket.set(e.x, e.y)
                    5 -> {
                        val dist = max(abs(e.x - cue.x), abs(e.y - cue.y)) - 14 * d
                        r = dist.coerceIn(4 * d, 40 * d)
                    }
                }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (drag != -1) save()
                drag = -1
            }
        }
        return true
    }
}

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
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** What the detector needs from the view (all in view coordinates). */
class Snap(
    val tlx: Float, val tly: Float, val brx: Float, val bry: Float,
    val r: Float,
    val segs: FloatArray,      // x1,y1,x2,y2 of every line this view drew (to ignore them)
    val offX: Int, val offY: Int
)

/** Lines found by the detector, in view coordinates. kind: 0 cue path, 1 object ball, 2 cue after hit. */
class AutoResult(
    val paths: List<Pair<Int, List<PointF>>>,
    val ghost: PointF?
)

class AimView(context: Context) : View(context) {

    var editing = false
    var autoMode = false

    @Volatile
    var snap: Snap? = null

    private var auto: AutoResult? = null

    fun setAuto(res: AutoResult?) {
        auto = res
        invalidate()
    }

    private val tl = PointF()
    private val br = PointF()
    private val cue = PointF()
    private val obj = PointF()
    private val pocket = PointF()
    private var r = 0f
    private var ready = false

    private var drag: Int = -1
    private val prefs = context.getSharedPreferences("aim", Context.MODE_PRIVATE)
    private val d = resources.displayMetrics.density
    private val segs = ArrayList<Float>()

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
    private val yellow = stroke(0xFFFFEB3B.toInt(), 2.5f)
    private val faint = stroke(0xBBFFFFFF.toInt(), 1.5f).apply {
        pathEffect = DashPathEffect(floatArrayOf(10 * d, 8 * d), 0f)
    }
    private val tableLine = stroke(0xFFFFD740.toInt(), 1.5f).apply {
        pathEffect = DashPathEffect(floatArrayOf(6 * d, 6 * d), 0f)
    }
    private val handleFill = fill(0x55FFFFFF)
    private val orange = fill(0xFFFF9800.toInt())
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12 * d
        setShadowLayer(3 * d, 0f, 0f, Color.BLACK)
    }

    // ---------- layout storage ----------

    private var key = "L"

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

    // ---------- drawing helpers (they also record what was drawn) ----------

    private fun line(c: Canvas, a: PointF, b: PointF, p: Paint) {
        c.drawLine(a.x, a.y, b.x, b.y, shadow)
        c.drawLine(a.x, a.y, b.x, b.y, p)
        segs.add(a.x); segs.add(a.y); segs.add(b.x); segs.add(b.y)
    }

    private fun circle(c: Canvas, p: PointF, rad: Float, paint: Paint) {
        c.drawCircle(p.x, p.y, rad, shadow)
        c.drawCircle(p.x, p.y, rad, paint)
        val n = 16
        for (i in 0 until n) {
            val a1 = Math.PI * 2 * i / n
            val a2 = Math.PI * 2 * (i + 1) / n
            segs.add(p.x + rad * cos(a1).toFloat()); segs.add(p.y + rad * sin(a1).toFloat())
            segs.add(p.x + rad * cos(a2).toFloat()); segs.add(p.y + rad * sin(a2).toFloat())
        }
    }

    private fun drawPath(c: Canvas, pts: List<PointF>, p: Paint) {
        for (i in 0 until pts.size - 1) line(c, pts[i], pts[i + 1], p)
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
        for (k in 0..bounces) {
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
            if (t == Float.MAX_VALUE || t < 0f) break
            px += dx * t
            py += dy * t
            pts.add(PointF(px, py))
            if (tx <= ty) dx = -dx
            if (ty <= tx) dy = -dy
        }
        return pts
    }

    // ---------- draw ----------

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        if (!ready) return
        segs.clear()
        if (autoMode && !editing) drawAuto(c) else drawManual(c)
        updateSnap()
    }

    private fun updateSnap() {
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        snap = Snap(tl.x, tl.y, br.x, br.y, r, segs.toFloatArray(), loc[0], loc[1])
    }

    private fun drawAuto(c: Canvas) {
        val a = auto ?: return
        for ((kind, pts) in a.paths) {
            if (pts.size < 2) continue
            val paint = when (kind) {
                0 -> white
                1 -> green
                else -> cyan
            }
            var list = pts
            if (kind == 0) {
                // keep the game's own short line near the cue ball free, so it can still be read
                val skip = 7.5f * r
                val p0 = pts[0]
                val p1 = pts[1]
                val len = hypot(p1.x - p0.x, p1.y - p0.y)
                list = if (len > skip) {
                    listOf(PointF(p0.x + (p1.x - p0.x) / len * skip, p0.y + (p1.y - p0.y) / len * skip)) + pts.drop(1)
                } else {
                    pts.drop(1)
                }
            }
            drawPath(c, list, paint)
        }
        a.ghost?.let { circle(c, it, r, white) }
    }

    private fun drawManual(c: Canvas) {
        val opx = pocket.x - obj.x
        val opy = pocket.y - obj.y
        val opLen = hypot(opx, opy)
        if (opLen >= 1f) {
            val ux = opx / opLen
            val uy = opy / opLen
            val ghost = PointF(obj.x - ux * 2 * r, obj.y - uy * 2 * r)
            val ax0 = ghost.x - cue.x
            val ay0 = ghost.y - cue.y
            val aLen = hypot(ax0, ay0)
            if (aLen >= 1f) {
                val ax = ax0 / aLen
                val ay = ay0 / aLen
                val possible = ax * ux + ay * uy > 0.02f
                val aimPaint = if (possible) white else red

                drawPath(c, bouncePath(cue, PointF(ax, ay), 3), faint)
                line(c, cue, ghost, aimPaint)
                circle(c, ghost, r, aimPaint)

                if (possible) {
                    line(c, obj, pocket, green)
                    val dot = ax * ux + ay * uy
                    var tx = ax - dot * ux
                    var ty = ay - dot * uy
                    val tLen = hypot(tx, ty)
                    if (tLen > 0.05f) {
                        tx /= tLen; ty /= tLen
                        drawPath(c, bouncePath(ghost, PointF(tx, ty), 1), cyan)
                    }
                }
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
            circle(c, obj, r, yellow)
            circle(c, pocket, 14 * d, green)
            val sd = sizeDot()
            c.drawCircle(sd.x, sd.y, 8 * d, orange)
            c.drawText("Safed", cue.x - r, cue.y + r + 16 * d, label)
            c.drawText("Nishana", obj.x - r, obj.y + r + 16 * d, label)
            c.drawText("Pocket", pocket.x - 18 * d, pocket.y + 30 * d, label)
            c.drawText("Size", sd.x + 10 * d, sd.y - 6 * d, label)
            c.drawText("Kona", tl.x + 16 * d, tl.y + 20 * d, label)
            c.drawText("Kona", br.x - 50 * d, br.y - 16 * d, label)
        }
    }

    // ---------- touch ----------

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!editing) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val handles = listOf(tl, br, cue, obj, pocket, sizeDot())
                var best = -1
                var bestDist = 40 * d
                for (i in listOf(5, 2, 3, 4, 0, 1)) {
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

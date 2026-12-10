package com.hasnain.aimoverlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.PointF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Reads the screen a few times per second, finds the balls and the game's own aim line,
 * and predicts where the cue ball and the ball it hits will go.
 */
class ScreenDetector(
    private val context: Context,
    private val projection: MediaProjection,
    private val snapProvider: () -> Snap?,
    private val onResult: (AutoResult?) -> Unit
) {
    private val thread = HandlerThread("aim-detector").apply { start() }
    private val handler = Handler(thread.looper)
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private val scale = 0.5f
    private var fullW = 0
    private var fullH = 0
    private var lastRun = 0L
    private var released = false

    @Volatile
    var enabled = false

    private fun screen(): Triple<Int, Int, Int> {
        val dm = context.getSystemService(DisplayManager::class.java)
        val disp = dm.getDisplay(Display.DEFAULT_DISPLAY)
        val m = DisplayMetrics()
        @Suppress("DEPRECATION")
        disp.getRealMetrics(m)
        return Triple(m.widthPixels, m.heightPixels, m.densityDpi)
    }

    private fun capSize(): Pair<Int, Int> {
        val w = ((fullW * scale).toInt() / 2) * 2
        val h = ((fullH * scale).toInt() / 2) * 2
        return Pair(max(w, 2), max(h, 2))
    }

    fun start() {
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                release()
            }
        }, handler)
        val (w, h, dpi) = screen()
        fullW = w; fullH = h
        val (cw, ch) = capSize()
        val rd = ImageReader.newInstance(cw, ch, PixelFormat.RGBA_8888, 2)
        rd.setOnImageAvailableListener({ onImage(it) }, handler)
        reader = rd
        display = projection.createVirtualDisplay(
            "aim-line", cw, ch, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            rd.surface, null, handler
        )
    }

    /** Screen rotated: resize the capture to the new shape. */
    fun onRotate() {
        handler.post {
            if (released) return@post
            val (w, h, dpi) = screen()
            if (w == fullW && h == fullH) return@post
            fullW = w; fullH = h
            val (cw, ch) = capSize()
            val old = reader
            val rd = ImageReader.newInstance(cw, ch, PixelFormat.RGBA_8888, 2)
            rd.setOnImageAvailableListener({ onImage(it) }, handler)
            reader = rd
            display?.resize(cw, ch, dpi)
            display?.surface = rd.surface
            old?.close()
        }
    }

    fun release() {
        if (released) return
        released = true
        enabled = false
        try { display?.release() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        try { projection.stop() } catch (_: Exception) {}
        thread.quitSafely()
    }

    private fun onImage(r: ImageReader) {
        val img = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try {
            val now = SystemClock.uptimeMillis()
            if (!enabled || now - lastRun < 120) return
            lastRun = now
            val snap = snapProvider() ?: return
            val plane = img.planes[0]
            val res = try {
                analyze(plane.buffer, img.width, img.height, plane.pixelStride, plane.rowStride, snap)
            } catch (_: Exception) {
                null
            }
            onResult(res)
        } finally {
            img.close()
        }
    }

    // ------------------------------------------------------------------
    // Image analysis. Everything below works in "table" coordinates:
    // capture pixels, shifted so (0,0) is the table's top-left inner corner.
    // ------------------------------------------------------------------

    private class Ball(val x: Float, val y: Float, var whiteness: Float = 0f)

    private fun analyze(buf: ByteBuffer, W: Int, H: Int, ps: Int, rs: Int, s: Snap): AutoResult? {
        val sx = W.toFloat() / fullW
        val sy = H.toFloat() / fullH
        val x0 = ((min(s.tlx, s.brx) + s.offX) * sx).toInt().coerceIn(0, W - 1)
        val x1 = ((max(s.tlx, s.brx) + s.offX) * sx).toInt().coerceIn(0, W - 1)
        val y0 = ((min(s.tly, s.bry) + s.offY) * sy).toInt().coerceIn(0, H - 1)
        val y1 = ((max(s.tly, s.bry) + s.offY) * sy).toInt().coerceIn(0, H - 1)
        val tw = x1 - x0 + 1
        val th = y1 - y0 + 1
        if (tw < 40 || th < 20) return null
        val rc = s.r * sx
        if (rc < 2f) return null

        // 1. read the table pixels
        val rr = IntArray(tw * th)
        val gg = IntArray(tw * th)
        val bb = IntArray(tw * th)
        for (y in 0 until th) {
            var off = (y + y0) * rs + x0 * ps
            val row = y * tw
            for (x in 0 until tw) {
                rr[row + x] = buf.get(off).toInt() and 255
                gg[row + x] = buf.get(off + 1).toInt() and 255
                bb[row + x] = buf.get(off + 2).toInt() and 255
                off += ps
            }
        }

        // 2. pixels covered by our own lines are ignored
        val ignore = BooleanArray(tw * th)
        val segs = s.segs
        val rad = 4
        var i = 0
        while (i + 3 < segs.size) {
            val ax = (segs[i] + s.offX) * sx - x0
            val ay = (segs[i + 1] + s.offY) * sy - y0
            val bx = (segs[i + 2] + s.offX) * sx - x0
            val by = (segs[i + 3] + s.offY) * sy - y0
            val len = hypot(bx - ax, by - ay)
            val steps = max(1, len.toInt())
            for (k in 0..steps) {
                val px = (ax + (bx - ax) * k / steps).toInt()
                val py = (ay + (by - ay) * k / steps).toInt()
                for (yy in py - rad..py + rad) {
                    if (yy < 0 || yy >= th) continue
                    for (xx in px - rad..px + rad) {
                        if (xx < 0 || xx >= tw) continue
                        ignore[yy * tw + xx] = true
                    }
                }
            }
            i += 4
        }

        // 3. felt colour = median of the table
        val hr = IntArray(256)
        val hg = IntArray(256)
        val hb = IntArray(256)
        var n = 0
        var y = 0
        while (y < th) {
            var x = 0
            while (x < tw) {
                val idx = y * tw + x
                hr[rr[idx]]++; hg[gg[idx]]++; hb[bb[idx]]++
                n++
                x += 4
            }
            y += 4
        }
        fun median(h: IntArray): Int {
            var acc = 0
            for (v in 0..255) {
                acc += h[v]
                if (acc * 2 >= n) return v
            }
            return 128
        }
        val fr = median(hr)
        val fg = median(hg)
        val fb = median(hb)

        // 4. masks + integral images
        val iw = tw + 1
        val ballI = IntArray(iw * (th + 1))
        val whiteI = IntArray(iw * (th + 1))
        val ignI = IntArray(iw * (th + 1))
        val white = BooleanArray(tw * th)
        val lineW = BooleanArray(tw * th)
        for (yy in 0 until th) {
            var rowBall = 0
            var rowWhite = 0
            var rowIgn = 0
            for (xx in 0 until tw) {
                val idx = yy * tw + xx
                val r = rr[idx]
                val g = gg[idx]
                val b = bb[idx]
                val ign = ignore[idx]
                // felt is blue/teal (dark at the edges, light in the middle); anything else is a ball
                val isFelt = b - r > 70 && g - r > 45 && b > 80 && g * 10 > b * 6
                val isBall = !ign && !isFelt
                val mx = max(r, max(g, b))
                val mn = min(r, min(g, b))
                val isWhite = !ign && mn > 170 && mx - mn < 60
                white[idx] = isWhite
                lineW[idx] = !ign && r > 140 && g > 170 && b > 170
                if (isBall) rowBall++
                if (isWhite) rowWhite++
                if (ign) rowIgn++
                val o = (yy + 1) * iw + xx + 1
                ballI[o] = ballI[o - iw] + rowBall
                whiteI[o] = whiteI[o - iw] + rowWhite
                ignI[o] = ignI[o - iw] + rowIgn
            }
        }
        fun box(ii: IntArray, cx: Int, cy: Int, h: Int): Int {
            val ax = (cx - h).coerceIn(0, tw)
            val bx2 = (cx + h + 1).coerceIn(0, tw)
            val ay = (cy - h).coerceIn(0, th)
            val by2 = (cy + h + 1).coerceIn(0, th)
            return ii[by2 * iw + bx2] - ii[ay * iw + bx2] - ii[by2 * iw + ax] + ii[ay * iw + ax]
        }

        // 5. ball centres: places where a box of ~1.3 ball size is almost all "not felt"
        val h = max(1, (0.65f * rc).toInt())
        val area = (2 * h + 1) * (2 * h + 1)
        val hIn = max(1, h / 2)
        val areaIn = (2 * hIn + 1) * (2 * hIn + 1)
        val hBig = max(h + 1, (1.7f * rc).toInt())
        val areaBig = (2 * hBig + 1) * (2 * hBig + 1)
        val cands = ArrayList<Triple<Int, Int, Float>>()
        var cy = h
        while (cy < th - h) {
            var cx = h
            while (cx < tw - h) {
                val ign = box(ignI, cx, cy, h)
                val valid = area - ign
                if (valid > area / 2) {
                    val score = box(ballI, cx, cy, h).toFloat() / valid
                    // centre must be solid too (rejects the game's hollow aim ring)
                    // and it must be a ball, not a big dark panel (rejects pop-ups over the table)
                    if (score > 0.85f && box(ballI, cx, cy, hIn).toFloat() / areaIn > 0.9f &&
                        box(ballI, cx, cy, hBig).toFloat() / areaBig < 0.8f
                    ) {
                        cands.add(Triple(cx, cy, score))
                    }
                }
                cx += 2
            }
            cy += 2
        }
        cands.sortByDescending { it.third }
        val balls = ArrayList<Ball>()
        val minD = 1.6f * rc
        for ((cx2, cy2, _) in cands) {
            if (balls.any { hypot(it.x - cx2, it.y - cy2) < minD }) continue
            balls.add(Ball(cx2.toFloat(), cy2.toFloat()))
            if (balls.size >= 30) break
        }
        if (balls.isEmpty()) return null
        val ballMask = BooleanArray(tw * th)
        for (k in 0 until tw * th) {
            val r = rr[k]; val g = gg[k]; val b = bb[k]
            ballMask[k] = !ignore[k] && !(b - r > 70 && g - r > 45 && b > 80 && g * 10 > b * 6)
        }
        val refined = ArrayList<Ball>()
        val cr = (1.1f * rc).toInt()
        for (b in balls) {
            var sxs = 0f; var sys = 0f; var cnt = 0
            val bx = b.x.toInt(); val by = b.y.toInt()
            for (yy in by - cr..by + cr) {
                if (yy < 0 || yy >= th) continue
                for (xx in bx - cr..bx + cr) {
                    if (xx < 0 || xx >= tw) continue
                    if ((xx - bx) * (xx - bx) + (yy - by) * (yy - by) > cr * cr) continue
                    if (ballMask[yy * tw + xx]) { sxs += xx; sys += yy; cnt++ }
                }
            }
            refined.add(if (cnt > 5) Ball(sxs / cnt, sys / cnt) else b)
        }
        balls.clear()
        balls.addAll(refined)

        // 6. the cue ball is the whitest one
        for (b in balls) {
            val ign = box(ignI, b.x.toInt(), b.y.toInt(), h)
            val valid = max(1, area - ign)
            b.whiteness = box(whiteI, b.x.toInt(), b.y.toInt(), h).toFloat() / valid
        }

        // 7. the cue ball = a whitish ball with the game's thin white aim line leaving it
        fun whiteAt(px: Int, py: Int): Boolean {
            if (px < 1 || py < 1 || px >= tw - 1 || py >= th - 1) return false
            for (yy in py - 1..py + 1) for (xx in px - 1..px + 1) if (lineW[yy * tw + xx]) return true
            return false
        }
        fun rayScore(b: Ball, a: Double): Int {
            val c = cos(a).toFloat()
            val sn = sin(a).toFloat()
            var cnt = 0
            var t = 1.5f * rc
            while (t < 7f * rc) {
                if (whiteAt((b.x + c * t).toInt(), (b.y + sn * t).toInt())) cnt++
                t += 1f
            }
            return cnt
        }
        var cueOrNull: Ball? = null
        var bestA = 0.0
        var bestS = -1
        for (b in balls) {
            if (b.whiteness < 0.3f) continue
            var deg = 0
            while (deg < 360) {
                val a = Math.toRadians(deg.toDouble())
                val sc = rayScore(b, a)
                if (sc > bestS) { bestS = sc; bestA = a; cueOrNull = b }
                deg += 2
            }
        }
        val cue = cueOrNull ?: return null
        val samples = (5.5f * rc).toInt()
        if (bestS < samples * 0.5f) return null
        fun cueScore(a: Double) = rayScore(cue, a)
        run {
            var d2 = -2.0
            val base = bestA
            while (d2 <= 2.0) {
                val a = base + Math.toRadians(d2)
                val sc = cueScore(a)
                if (sc > bestS) { bestS = sc; bestA = a }
                d2 += 1.0
            }
        }
        var fine = bestA
        var fineS = bestS
        var da = -1.0
        while (da <= 1.0) {
            val a = bestA + Math.toRadians(da)
            val sc = cueScore(a)
            if (sc > fineS) { fineS = sc; fine = a }
            da += 0.1
        }
        // fit the game's line precisely (it passes through the true cue ball centre)
        var dirX = cos(fine).toFloat()
        var dirY = sin(fine).toFloat()
        val gapMax = max(4, min(15, rc.toInt()))
        fun lineEnd(ox: Float, oy: Float, dx: Float, dy: Float): Float {
            var t = 1.5f * rc
            var last = t
            var gap = 0
            while (t < tw + th) {
                if (whiteAt((ox + dx * t).toInt(), (oy + dy * t).toInt())) {
                    last = t; gap = 0
                } else {
                    gap++
                    if (gap > gapMax) break
                }
                t += 1f
            }
            return last
        }
        var originX = cue.x
        var originY = cue.y
        run {
            val end0 = lineEnd(cue.x, cue.y, dirX, dirY)
            val px = -dirY
            val py = dirX
            var n0 = 0
            var mx = 0.0; var my = 0.0
            val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
            var t = 1.5f * rc
            while (t < end0) {
                for (o in -3..3) {
                    val x = (cue.x + dirX * t + px * o).toInt()
                    val yv = (cue.y + dirY * t + py * o).toInt()
                    if (x < 0 || yv < 0 || x >= tw || yv >= th) continue
                    if (lineW[yv * tw + x]) { xs.add(x.toFloat()); ys.add(yv.toFloat()); mx += x; my += yv; n0++ }
                }
                t += 1f
            }
            if (n0 >= 10 && end0 > 4f * rc) {
                mx /= n0; my /= n0
                var sxx = 0.0; var sxy = 0.0; var syy = 0.0
                for (k in xs.indices) {
                    val ddx = xs[k] - mx; val ddy = ys[k] - my
                    sxx += ddx * ddx; sxy += ddx * ddy; syy += ddy * ddy
                }
                val ang = 0.5 * Math.atan2(2 * sxy, sxx - syy)
                var fx = cos(ang).toFloat()
                var fy = sin(ang).toFloat()
                if (fx * dirX + fy * dirY < 0) { fx = -fx; fy = -fy }
                if (fx * dirX + fy * dirY > 0.99f) {
                    dirX = fx; dirY = fy
                    // cue centre = point on the fitted line closest to the detected centre
                    val along = (cue.x - mx) * fx + (cue.y - my) * fy
                    originX = (mx + fx * along).toFloat()
                    originY = (my + fy * along).toFloat()
                }
            }
        }
        val dir = PointF(dirX, dirY)
        val ringT = lineEnd(originX, originY, dirX, dirY) + rc
        val ring = PointF(originX + dirX * ringT, originY + dirY * ringT)
        // the game's aim ring is not a ball
        balls.removeAll { it !== cue && hypot(it.x - ring.x, it.y - ring.y) < 1.5f * rc }
        // ball touching the ring = the ball the game says will be hit
        var ringHit: Ball? = null
        var bestErr = Float.MAX_VALUE
        for (b in balls) {
            if (b === cue) continue
            val dd = hypot(b.x - ring.x, b.y - ring.y)
            if (dd in (1.4f * rc)..(2.8f * rc)) {
                val err = abs(dd - 2f * rc)
                if (err < bestErr) { bestErr = err; ringHit = b }
            }
        }

        // 8. physics: follow the cue ball, bounce off cushions, find the first ball it touches
        val minX = rc
        val maxX = tw - 1 - rc
        val minY = rc
        val maxY = th - 1 - rc

        fun wallT(px: Float, py: Float, dx: Float, dy: Float): Pair<Float, Int> {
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
            return if (tx < ty) Pair(max(0f, tx), 0) else if (ty < tx) Pair(max(0f, ty), 1) else Pair(max(0f, tx), 2)
        }

        class Trace(val pts: List<PointF>, val hit: Ball?, val contact: PointF?, val dir: PointF)

        fun trace(start: PointF, d0: PointF, skip: Set<Ball>, bounces: Int): Trace {
            var px = start.x.coerceIn(minX, maxX)
            var py = start.y.coerceIn(minY, maxY)
            var dx = d0.x
            var dy = d0.y
            val pts = arrayListOf(PointF(px, py))
            for (k in 0..bounces) {
                var bestT = Float.MAX_VALUE
                var hitBall: Ball? = null
                for (b in balls) {
                    if (b in skip) continue
                    val vx = b.x - px
                    val vy = b.y - py
                    val proj = vx * dx + vy * dy
                    if (proj <= 0f) continue
                    val perp2 = vx * vx + vy * vy - proj * proj
                    val rr2 = 4f * rc * rc
                    if (perp2 < rr2) {
                        val t = proj - sqrt(rr2 - perp2)
                        if (t > 0.5f && t < bestT) { bestT = t; hitBall = b }
                    }
                }
                val (wt, axis) = wallT(px, py, dx, dy)
                if (hitBall != null && bestT <= wt) {
                    val c = PointF(px + dx * bestT, py + dy * bestT)
                    pts.add(c)
                    return Trace(pts, hitBall, c, PointF(dx, dy))
                }
                if (wt == Float.MAX_VALUE) break
                px += dx * wt
                py += dy * wt
                pts.add(PointF(px, py))
                if (axis == 0 || axis == 2) dx = -dx
                if (axis == 1 || axis == 2) dy = -dy
            }
            return Trace(pts, null, null, PointF(dx, dy))
        }

        val paths = ArrayList<Pair<Int, List<PointF>>>()
        val origin = PointF(originX, originY)
        val hit: Ball?
        val contact: PointF?
        val hitDir: PointF
        if (ringHit != null) {
            paths.add(Pair(0, listOf(origin, ring)))
            hit = ringHit
            contact = ring
            hitDir = dir
        } else {
            val cueTrace = trace(origin, dir, setOf(cue), 3)
            paths.add(Pair(0, cueTrace.pts))
            hit = cueTrace.hit
            contact = cueTrace.contact
            hitDir = cueTrace.dir
        }
        var ghost: PointF? = null
        if (hit != null && contact != null) {
            ghost = contact
            var ox = hit.x - contact.x
            var oy = hit.y - contact.y
            val ol = hypot(ox, oy)
            if (ol > 0.01f) {
                ox /= ol; oy /= ol
                val objTrace = trace(PointF(hit.x, hit.y), PointF(ox, oy), setOf(cue, hit), 2)
                paths.add(Pair(1, objTrace.pts))
                val ad = hitDir
                val dot = ad.x * ox + ad.y * oy
                var tx = ad.x - dot * ox
                var ty = ad.y - dot * oy
                val tl = hypot(tx, ty)
                if (tl > 0.05f) {
                    tx /= tl; ty /= tl
                    val after = trace(contact, PointF(tx, ty), setOf(cue, hit), 1)
                    paths.add(Pair(2, after.pts))
                }
            }
        }

        // 9. back to view coordinates
        fun toView(p: PointF) = PointF((p.x + x0) / sx - s.offX, (p.y + y0) / sy - s.offY)
        return AutoResult(
            paths.map { (k, pts) -> Pair(k, pts.map { toView(it) }) },
            ghost?.let { toView(it) }
        )
    }
}

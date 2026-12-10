package com.hasnain.aimoverlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.res.Configuration
import android.media.projection.MediaProjectionManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import kotlin.math.abs

class OverlayService : Service() {

    private enum class Mode { OFF, EDIT, LOCK }

    private lateinit var wm: WindowManager
    private lateinit var aimView: AimView
    private lateinit var aimParams: WindowManager.LayoutParams
    private lateinit var toggle: TextView
    private lateinit var toggleParams: WindowManager.LayoutParams
    private var mode = Mode.OFF
    private var detector: ScreenDetector? = null

    override fun onBind(intent: Intent?): IBinder? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate() {
        super.onCreate()
        startAsForeground(false)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager

        // Full-screen layer that draws the lines
        aimView = AimView(this)
        aimParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // Android 12+ lets touches pass through an overlay only if it is at most 80% opaque
            alpha = 0.8f
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        aimView.visibility = View.GONE
        wm.addView(aimView, aimParams)

        // Small floating button
        toggle = TextView(this).apply {
            text = "AIM"
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xDD1565C0.toInt())
                setStroke(dp(2), Color.WHITE)
            }
        }
        toggleParams = WindowManager.LayoutParams(
            dp(56), dp(56),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(8)
            y = dp(100)
        }
        toggle.setOnTouchListener(object : View.OnTouchListener {
            var sx = 0f
            var sy = 0f
            var ox = 0
            var oy = 0
            var moved = false
            var downTime = 0L

            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        sx = e.rawX; sy = e.rawY
                        ox = toggleParams.x; oy = toggleParams.y
                        moved = false
                        downTime = System.currentTimeMillis()
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - sx
                        val dy = e.rawY - sy
                        if (abs(dx) + abs(dy) > dp(8)) moved = true
                        if (moved) {
                            toggleParams.x = ox + dx.toInt()
                            toggleParams.y = oy + dy.toInt()
                            wm.updateViewLayout(toggle, toggleParams)
                        }
                    }
                    MotionEvent.ACTION_UP -> if (!moved) {
                        if (System.currentTimeMillis() - downTime > 700) {
                            aimView.reset()
                            android.widget.Toast.makeText(
                                this@OverlayService, "Reset ho gaya", android.widget.Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            nextMode()
                        }
                    }
                }
                return true
            }
        })
        wm.addView(toggle, toggleParams)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra("data")
        if (code == android.app.Activity.RESULT_OK && data != null) {
            startAsForeground(true)
            detector?.release()
            detector = null
            try {
                val mpm = getSystemService(MediaProjectionManager::class.java)
                val projection = mpm.getMediaProjection(code, data)
                if (projection != null) {
                    val det = ScreenDetector(
                        this, projection,
                        snapProvider = { aimView.snap },
                        onResult = { res -> aimView.post { onAuto(res) } }
                    )
                    det.start()
                    detector = det
                }
            } catch (e: Exception) {
                android.widget.Toast.makeText(this, "Auto shuru nahi hua: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
            }
            aimView.autoMode = detector != null
            applyMode()
        }
        return START_NOT_STICKY
    }

    private var lastGood = 0L

    private fun onAuto(res: AutoResult?) {
        if (mode != Mode.LOCK) return
        val now = android.os.SystemClock.uptimeMillis()
        if (res != null) {
            lastGood = now
            aimView.setAuto(res)
        } else if (now - lastGood > 700) {
            aimView.setAuto(null)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        detector?.onRotate()
    }

    private fun nextMode() {
        mode = when (mode) {
            Mode.OFF -> Mode.EDIT
            Mode.EDIT -> Mode.LOCK
            Mode.LOCK -> Mode.OFF
        }
        applyMode()
    }

    private fun applyMode() {
        val base = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        when (mode) {
            Mode.OFF -> {
                aimView.visibility = View.GONE
                aimParams.flags = base or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                toggle.text = "AIM"
            }
            Mode.EDIT -> {
                aimView.visibility = View.VISIBLE
                aimParams.flags = base
                toggle.text = "EDIT"
            }
            Mode.LOCK -> {
                aimView.visibility = View.VISIBLE
                aimParams.flags = base or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                toggle.text = if (detector != null) "AUTO" else "LOCK"
            }
        }
        aimView.editing = mode == Mode.EDIT
        detector?.enabled = mode == Mode.LOCK
        if (mode != Mode.LOCK) aimView.setAuto(null)
        wm.updateViewLayout(aimView, aimParams)
        aimView.invalidate()
    }

    private fun startAsForeground(capture: Boolean) {
        val channelId = "aim_overlay"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(channelId, "Aim Line", NotificationManager.IMPORTANCE_LOW)
        )
        val n = Notification.Builder(this, channelId)
            .setContentTitle("Aim Line chal raha hai")
            .setContentText("Band karne ke liye app mein Stop dabayein")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            if (capture) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            startForeground(1, n, type)
        } else if (Build.VERSION.SDK_INT >= 29 && capture) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
    }

    override fun onDestroy() {
        detector?.release()
        detector = null
        try { wm.removeView(toggle) } catch (_: Exception) {}
        try { wm.removeView(aimView) } catch (_: Exception) {}
        super.onDestroy()
    }
}

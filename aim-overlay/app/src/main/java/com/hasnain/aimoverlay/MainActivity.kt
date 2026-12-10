package com.hasnain.aimoverlay

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pad = (24 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
        }

        val info = TextView(this).apply {
            textSize = 16f
            text = """
                Aim Line kaise use karein:

                1. "Start" dabayein (pehli baar "display over other apps" ki permission dein)
                2. Game kholein. Kone mein blue AIM button aayega
                3. AIM tap karein → EDIT mode: table ke kone (2 square), safed ball, nishana ball (peeli) aur pocket (hari) ko ungli se sahi jagah rakhein
                4. Dobara tap → LOCK mode: line dikhti rahegi, aur aap game mein shot le sakte hain
                5. Teesri baar tap → line chhup jaayegi

                Safed ball ke saath wala chhota dot ball ka size badalta hai. Button ko kheench ke kahin bhi rakh sakte hain. AIM button ko 1 second daba ke rakhne se sab kuch reset ho jaata hai.
            """.trimIndent()
        }

        val start = Button(this).apply {
            text = "Start"
            setOnClickListener { startOverlay() }
        }
        val stop = Button(this).apply {
            text = "Stop"
            setOnClickListener {
                stopService(Intent(this@MainActivity, OverlayService::class.java))
            }
        }

        layout.addView(info)
        layout.addView(start)
        layout.addView(stop)
        setContentView(layout)
    }

    private fun startOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Aim Line ko permission dein, phir wapas aa ke Start dabayein", Toast.LENGTH_LONG).show()
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        startForegroundService(Intent(this, OverlayService::class.java))
        Toast.makeText(this, "Ab game kholein", Toast.LENGTH_SHORT).show()
    }
}

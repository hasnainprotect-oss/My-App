package com.hasnain.aimoverlay

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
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

                1. "Start (AUTO)" dabayein. Pehli baar "display over other apps" ki permission dein, phir screen record wali permission mein "Poori screen" chunein
                2. Game kholein. Kone mein blue AIM button aayega
                3. AIM tap karein → EDIT mode: table ke 2 kone aur ball ka size (orange dot) sahi karein. Ye sirf ek baar karna hai
                4. Dobara tap → AUTO mode: app khud safed ball, baaki balls aur game ki aim line pehchaan ke lambi line banayegi. Aap game mein normally shot lein
                5. Teesri baar tap → line chhup jaayegi

                Safed ball ke saath wala chhota dot ball ka size badalta hai. Button ko kheench ke kahin bhi rakh sakte hain. AIM button ko 1 second daba ke rakhne se sab kuch reset ho jaata hai.
            """.trimIndent()
        }

        val start = Button(this).apply {
            text = "Start (AUTO)"
            setOnClickListener { startOverlay(true) }
        }
        val manual = Button(this).apply {
            text = "Start (bina auto)"
            setOnClickListener { startOverlay(false) }
        }
        val stop = Button(this).apply {
            text = "Stop"
            setOnClickListener {
                stopService(Intent(this@MainActivity, OverlayService::class.java))
            }
        }

        layout.addView(info)
        layout.addView(start)
        layout.addView(manual)
        layout.addView(stop)
        setContentView(layout)
    }

    private fun startOverlay(auto: Boolean) {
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
        if (auto) {
            Toast.makeText(this, "Agli screen par \"Poori screen\" (Entire screen) chunein", Toast.LENGTH_LONG).show()
            val mpm = getSystemService(MediaProjectionManager::class.java)
            @Suppress("DEPRECATION")
            startActivityForResult(mpm.createScreenCaptureIntent(), 7)
        } else {
            Toast.makeText(this, "Ab game kholein", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 7) return
        if (resultCode == RESULT_OK && data != null) {
            val i = Intent(this, OverlayService::class.java)
                .putExtra("code", resultCode)
                .putExtra("data", data)
            startForegroundService(i)
            Toast.makeText(this, "AUTO chalu. Ab game kholein", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Permission nahi mili, bina auto chalega", Toast.LENGTH_LONG).show()
        }
    }
}

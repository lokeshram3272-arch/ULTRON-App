package com.aether.app

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat

class SplashActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private val goMain = Runnable {
        if (isFinishing || isDestroyed) return@Runnable
        val root = findViewById<View>(R.id.splashRoot)
        val label = findViewById<TextView>(R.id.tvInit)
        label.animate().alpha(0f).setDuration(350L).start()
        root.animate().alpha(0f).setDuration(450L).withEndAction {
            if (isFinishing || isDestroyed) return@withEndAction
            startActivity(Intent(this, MainActivity::class.java))
            @Suppress("DEPRECATION")
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
            finish()
        }.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        setContentView(R.layout.activity_splash)
        handler.postDelayed(goMain, 2500L)
    }

    override fun onDestroy() {
        handler.removeCallbacks(goMain)
        super.onDestroy()
    }
}

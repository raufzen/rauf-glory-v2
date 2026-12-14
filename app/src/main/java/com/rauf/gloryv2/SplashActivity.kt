package com.rauf.gloryv2

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class SplashActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (BotService.isRunning) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }

        setContentView(R.layout.activity_splash)
        val dark = ThemeManager.isDark(this)
        ThemeManager.applySystemBars(this, dark)

        findViewById<RelativeLayout>(R.id.splashRoot).setBackgroundResource(
            if (dark) R.drawable.bg_ios_canvas_dark else R.drawable.bg_ios_canvas_light
        )
        findViewById<TextView>(R.id.tvSplashTitle).setTextColor(ThemeManager.primaryText(dark))
        findViewById<TextView>(R.id.tvSplashSub).setTextColor(ThemeManager.secondaryText(dark))
        findViewById<TextView>(R.id.tvSplashFoot).setTextColor(ThemeManager.secondaryText(dark))

        val container = findViewById<LinearLayout>(R.id.splashContainer)
        container.animate()
            .alpha(1f)
            .setDuration(420L)
            .setInterpolator(DecelerateInterpolator())
            .start()

        Handler(Looper.getMainLooper()).postDelayed({
            if (!isFinishing && !isDestroyed) {
                startActivity(Intent(this, MainActivity::class.java))
                overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
                finish()
            }
        }, 850L)
    }
}

package com.tvremote

import android.app.Activity
import android.content.Intent
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.ImageView

class SplashActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val next = Runnable {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val gif = ImageDecoder.decodeDrawable(ImageDecoder.createSource(resources, R.raw.splash))
        setContentView(ImageView(this).apply { setImageDrawable(gif) })
        (gif as? AnimatedImageDrawable)?.start()
    }

    override fun onStart() {
        super.onStart()
        handler.postDelayed(next, 2300)
    }

    override fun onStop() {
        handler.removeCallbacks(next)
        super.onStop()
    }
}

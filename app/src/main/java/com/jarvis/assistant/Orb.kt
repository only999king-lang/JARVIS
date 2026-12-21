package com.jarvis.assistant

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.sin

/**
 * Small floating Jarvis button that stays on top of every app.
 * Tap: talk to Jarvis (opens the app and listens). Tap while Jarvis is working: STOP.
 * Drag: move it. Blue = ready, orange = working, yellow = waiting for your haan/nahi.
 */
object Orb {
    private var view: OrbView? = null
    private var wm: WindowManager? = null
    private val ui = Handler(Looper.getMainLooper())

    fun canShow(ctx: Context): Boolean = Settings.canDrawOverlays(ctx)

    fun isShowing(): Boolean = view != null

    fun show(ctx: Context) {
        if (view != null || !canShow(ctx)) return
        val app = ctx.applicationContext
        val manager = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val size = (56 * app.resources.displayMetrics.density).toInt()
        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = Prefs.get(app, "orb_x", "20").toIntOrNull() ?: 20
        lp.y = Prefs.get(app, "orb_y", "400").toIntOrNull() ?: 400
        val v = OrbView(app, manager, lp)
        try {
            manager.addView(v, lp)
            view = v
            wm = manager
            v.startPulse()
        } catch (e: Exception) {
            view = null
        }
    }

    fun hide() {
        val v = view ?: return
        v.stopPulse()
        try { wm?.removeView(v) } catch (e: Exception) { }
        view = null
    }

    private class OrbView(
        private val app: Context,
        private val manager: WindowManager,
        private val lp: WindowManager.LayoutParams
    ) : View(app) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var phase = 0f
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var moved = false
        private val tick = object : Runnable {
            override fun run() {
                phase += 0.35f
                invalidate()
                ui.postDelayed(this, 120)
            }
        }

        fun startPulse() { ui.post(tick) }
        fun stopPulse() { ui.removeCallbacks(tick) }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val cx = w / 2f
            val working = PhoneAgent.running
            val waiting = PhoneAgent.waitingConfirm
            val core = when {
                waiting -> Color.rgb(255, 205, 60)
                working -> Color.rgb(255, 140, 40)
                else -> Color.rgb(40, 190, 255)
            }
            val pulse = if (working || waiting) (0.5f + 0.5f * sin(phase)) else 0.3f
            val r = w * 0.40f
            // glow
            paint.shader = RadialGradient(cx, cx, w / 2f, Color.argb((90 + 90 * pulse).toInt(), Color.red(core), Color.green(core), Color.blue(core)), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            paint.style = Paint.Style.FILL
            c.drawCircle(cx, cx, w / 2f, paint)
            paint.shader = null
            // dark disc
            paint.color = Color.argb(230, 6, 18, 30)
            c.drawCircle(cx, cx, r, paint)
            // ring
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = w * 0.06f
            paint.color = core
            c.drawCircle(cx, cx, r, paint)
            // core
            paint.style = Paint.Style.FILL
            paint.color = core
            c.drawCircle(cx, cx, r * (0.35f + 0.12f * pulse), paint)
            if (working || waiting) {
                // small stop square hint
                paint.color = Color.argb(220, 6, 18, 30)
                val s = r * 0.22f
                c.drawRect(cx - s, cx - s, cx + s, cx + s, paint)
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = lp.x; startY = lp.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (moved || abs(dx) > 12 || abs(dy) > 12) {
                        moved = true
                        lp.x = startX + dx.toInt()
                        lp.y = startY + dy.toInt()
                        try { manager.updateViewLayout(this, lp) } catch (ex: Exception) { }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        Prefs.put(app, "orb_x", lp.x.toString())
                        Prefs.put(app, "orb_y", lp.y.toString())
                    } else {
                        onTap()
                    }
                }
            }
            return true
        }

        private fun onTap() {
            if (PhoneAgent.running) {
                PhoneAgent.cancel()
                Speaker.say(app, "Theek hai, ruk gaya.")
                return
            }
            try {
                app.startActivity(
                    Intent(app, MainActivity::class.java)
                        .putExtra("listen", true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                )
            } catch (e: Exception) { }
        }
    }
}

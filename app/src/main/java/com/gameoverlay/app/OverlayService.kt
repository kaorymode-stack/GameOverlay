package com.gameoverlay.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

class OverlayService : Service() {

    private lateinit var wm: WindowManager
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var gen = 0
    private var root: LinearLayout? = null
    private val values = ArrayList<TextView>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("ov", "Overlay", NotificationManager.IMPORTANCE_LOW)
        )
        val n = Notification.Builder(this, "ov")
            .setContentTitle("GameOverlay")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()
        startForeground(1, n)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val pkg = intent?.getStringExtra("pkg")
        if (pkg == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        gen++
        val my = gen
        if (root == null) buildOverlay()
        Thread { loop(pkg, my) }.start()
        return START_NOT_STICKY
    }

    private fun buildOverlay() {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val bg = GradientDrawable()
        bg.orientation = GradientDrawable.Orientation.TOP_BOTTOM
        bg.colors = intArrayOf(0xCC050505.toInt(), 0xCC3B3B3B.toInt())
        bg.cornerRadius = dp(18).toFloat()

        val box = LinearLayout(this)
        box.orientation = LinearLayout.HORIZONTAL
        box.background = bg
        box.setPadding(dp(8), dp(4), dp(8), dp(4))

        val labels = listOf("FPS", "CPU %", "GPU %", "RAM %")
        for (label in labels) {
            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            col.gravity = Gravity.CENTER_HORIZONTAL
            col.minimumWidth = dp(40)
            col.setPadding(dp(3), 0, dp(3), 0)

            val title = TextView(this)
            title.text = label
            title.textSize = 7f
            title.setTextColor(0xFFB8B8B8.toInt())
            title.gravity = Gravity.CENTER
            col.addView(title)

            val v = TextView(this)
            v.text = "--"
            v.textSize = 14f
            v.setTextColor(Color.WHITE)
            v.typeface = Typeface.DEFAULT_BOLD
            v.gravity = Gravity.CENTER
            col.addView(v)

            values.add(v)
            box.addView(col)
        }
        box.visibility = View.INVISIBLE

        val prefs = getSharedPreferences("ov", Context.MODE_PRIVATE)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = prefs.getInt("x", dp(40))
        lp.y = prefs.getInt("y", dp(6))

        var sx = 0
        var sy = 0
        var tx = 0f
        var ty = 0f
        box.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_DOWN) {
                sx = lp.x
                sy = lp.y
                tx = e.rawX
                ty = e.rawY
            } else if (e.action == MotionEvent.ACTION_MOVE) {
                lp.x = sx + (e.rawX - tx).toInt()
                lp.y = sy + (e.rawY - ty).toInt()
                try {
                    wm.updateViewLayout(v, lp)
                } catch (ex: Exception) {
                }
            } else if (e.action == MotionEvent.ACTION_UP) {
                prefs.edit().putInt("x", lp.x).putInt("y", lp.y).apply()
            }
            true
        }

        wm.addView(box, lp)
        root = box
    }

    private fun fmt(v: Int) = if (v < 0) "--" else v.coerceAtMost(999).toString()

    private fun findLayer(pkg: String): String? {
        val lines = Shell.run("dumpsys SurfaceFlinger --list")
            .lines()
            .map { it.trim() }
            .filter { it.contains(pkg) && !it.startsWith("Background") }
        return lines.firstOrNull { it.startsWith("SurfaceView") && it.contains("BLAST") }
            ?: lines.firstOrNull { it.startsWith("SurfaceView") }
            ?: lines.firstOrNull()
    }

    private fun loop(pkg: String, my: Int) {
        var prevTotal = 0L
        var prevIdle = 0L
        var layer: String? = null
        var lastMaxT = 0L
        var seen = false
        var miss = 0
        var ticks = 0
        val focusRe = Regex("u\\d+ ([\\w.]+)/")
        val digits = Regex("\\d+")

        while (gen == my) {
            val t0 = SystemClock.elapsedRealtime()
            ticks++

            val out = Shell.run(
                "head -n 1 /proc/stat;echo '###';" +
                    "cat /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage;echo '###';" +
                    "cat /sys/class/kgsl/kgsl-3d0/gpubusy;echo '###';" +
                    "dumpsys window | grep mCurrentFocus;echo '###';" +
                    "grep -E 'MemTotal|MemAvailable' /proc/meminfo;echo '###';" +
                    "pidof $pkg"
            )
            val parts = out.split("###").map { it.trim() }
            fun part(i: Int) = parts.getOrElse(i) { "" }

            var cpu = -1
            val nums = part(0).split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
            if (nums.size >= 5) {
                val total = nums.take(8).sum()
                val idle = nums[3] +
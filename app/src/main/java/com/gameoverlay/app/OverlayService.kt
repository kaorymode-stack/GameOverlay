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
            NotificationChannel("ov", "Оверлей", NotificationManager.IMPORTANCE_LOW)
        )
        val n = Notification.Builder(this, "ov")
            .setContentTitle("GameOverlay работает")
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

        val bg = GradientDrawable().apply {
            setColor(0xB3121212.toInt())
            cornerRadius = dp(22).toFloat()
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = bg
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        for (label in listOf("FPS", "CPU %", "GPU %", "RAM %")) {
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                minimumWidth = dp(48)
                setPadding(dp(6), 0, dp(6), 0)
            }
            col.addView(TextView(this).apply {
                text = label
                textSize = 8f
                setTextColor(0xFFB0B0B0.toInt())
                gravity = Gravity.CENTER
            })
            val v = TextView(this).apply {
                text = "--"
                textSize = 15f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
            }
            col.addView(v)
            values.add(v)
            box.addView(col)
        }
        box.visibility = View.INVISIBLE

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(40)
            y = dp(6)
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

            // CPU
            var cpu = -1
            val nums = part(0).split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
            if (nums.size >= 5) {
                val total = nums.take(8).sum()
                val idle = nums[3] + nums[4]
                if (prevTotal > 0 && total > prevTotal) {
                    cpu = (100L * ((total - prevTotal) - (idle - prevIdle)) / (total - prevTotal)).toInt()
                }
                prevTotal = total
                prevIdle = idle
            }

            // GPU
            var gpu = -1
            digits.find(part(1))?.value?.toIntOrNull()?.let { gpu = it }
            if (gpu < 0) {
                val n = digits.findAll(part(2)).mapNotNull { it.value.toLongOrNull() }.toList()
                if (n.size >= 2 && n[1] > 0) gpu = (100 * n[0] / n[1]).toInt()
            }
            if (gpu > 100) gpu = 100

            // Foreground app
            val focus = focusRe.find(part(3))?.groupValues?.get(1)
            val inGame = focus == pkg

            // RAM
            var total = 0L
            var avail = 0L
            for (line in part(4).lines()) {
                val n = digits.find(line)?.value?.toLongOrNull() ?: continue
                if (line.startsWith("MemTotal")) total = n
                else if (line.startsWith("MemAvailable")) avail = n
            }
            val ram = if (total > 0) (100 * (total - avail) / total).toInt() else -1

            // Is the game process alive
            val alive = part(5).isNotEmpty()
            if (alive) {
                seen = true
                miss = 0
            } else {
                miss++
            }
            if ((seen && miss >= 3) || (!seen && ticks > 25)) {
                ui.post { stopSelf() }
                break
            }

            // FPS
            var fps = -1
            if (inGame) {
                if (layer == null || ticks % 15 == 0) layer = findLayer(pkg) ?: layer
                val l = layer
                if (l != null) {
                    val lat = Shell.run("dumpsys SurfaceFlinger --latency '$l'")
                    val times = lat.lines().drop(1).mapNotNull { row ->
                        val c = row.trim().split(Regex("\\s+"))
                        if (c.size >= 3) c[1].toLongOrNull() else null
                    }.filter { t -> t > 0 && t < Long.MAX_VALUE / 2 }
                    if (times.isNotEmpty()) {
                        val mx = times.max()
                        fps = if (mx == lastMaxT) 0 else times.count { t -> t > mx - 1_000_000_000L }
                        lastMaxT = mx
                    }
                }
            }

            ui.post {
                if (gen == my) {
                    root?.visibility = if (inGame) View.VISIBLE else View.INVISIBLE
                    values[0].text = fmt(fps)
                    values[1].text = fmt(cpu)
                    values[2].text = fmt(gpu)
                    values[3].text = fmt(ram)
                }
            }

            val spent = SystemClock.elapsedRealtime() - t0
            try {
                Thread.sleep(maxOf(150L, 1000L - spent))
            } catch (e: InterruptedException) {
                break
            }
        }
    }

    override fun onDestroy() {
        gen++
        root?.let {
            try {
                wm.removeView(it)
            } catch (e: Exception) {
            }
        }
        root = null
        super.onDestroy()
    }
}
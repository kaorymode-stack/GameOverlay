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

        // Фон: сверху почти чёрный, снизу чуть светлее, непрозрачность 80%
        val bg = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xCC050505.toInt(), 0xCC3B3B3B.toInt())
        ).apply {
            cornerRadius = dp(18).toFloat()
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = bg
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        for (label in listOf("FPS", "CPU %", "GPU %", "RAM %")) {
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                minimumWidth = dp(40)
                setPadding(dp(3), 0, dp(3), 0)
            }
            col.addView(TextView(this).apply {
                text = label
                textSize = 7f
                setTextColor(0xFFB8B8B8.toInt())
                gravity = Gravity.CENTER
                includeFontPadding = false
            })
            val v = TextView(this).apply {
                text = "--"
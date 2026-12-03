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
    private val digitsRe = Regex("\\d+")

    // Источник нагрузки GPU: путь к файлу и формат (ratio = пара "busy total")
    private class GpuSrc(val path: String, val ratio: Boolean)

    // Известные файлы с нагрузкой GPU. Порядок = приоритет.
    // Поддерживаются маски (*), они раскрываются оболочкой.
    private val gpuCandidates = listOf(
        "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage", // Adreno (Snapdragon)
        "/sys/class/kgsl/kgsl-3d0/gpubusy",             // Adreno, пара busy total
        "/sys/class/kgsl/kgsl-3d0/devfreq/gpu_load",    // Adreno, часть ядер
        "/sys/class/misc/mali0/device/utilization",     // Mali (Pixel/Tensor, Exynos, Dimensity)
        "/sys/devices/platform/mali/utilization",
        "/sys/devices/platform/*.mali/utilization",
        "/sys/kernel/gpu/gpu_busy",                     // Exynos
        "/sys/class/devfreq/*mali*/load",               // формат 12@500000000Hz
        "/sys/class/devfreq/*gpu*/load",
        "/sys/kernel/ged/hal/gpu_utilization",          // MediaTek
        "/sys/module/ged/parameters/gpu_loading",       // MediaTek
        "/proc/mali/utilization"
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel("ov", "Overlay", NotificationManager.IMPORTANCE_LOW)
        nm.createNotificationChannel(channel)
        val builder = Notification.Builder(this, "ov")
        builder.setContentTitle("GameOverlay")
        builder.setSmallIcon(android.R.drawable.ic_menu_compass)
        startForeground(1, builder.build())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val pkg = intent?.getStringExtra("pkg")
        if (pkg == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        gen++
        val my = gen
        if (root == null) {
            buildOverlay()
        }
        Thread { loop(pkg, my) }.start()
        return START_NOT_STICKY
    }

    private fun dpToPx(v: Int): Int {
        return (v * resources.displayMetrics.density).toInt()
    }

    private fun buildOverlay() {
        val bg = GradientDrawable()
        bg.orientation = GradientDrawable.Orientation.TOP_BOTTOM
        bg.colors = intArrayOf(0xCC050505.toInt(), 0xCC3B3B3B.toInt())
        bg.cornerRadius = dpToPx(18).toFloat()
        // Тонкая (1dp) и еле заметная светло-серая рамка, как на скрине
        bg.setStroke(dpToPx(1), 0x40FFFFFF)

        val box = LinearLayout(this)
        box.orientation = LinearLayout.HORIZONTAL
        box.background = bg
        box.setPadding(dpToPx(8), dpToPx(4), dpToPx(8), dpToPx(4))

        val labels = listOf("FPS", "CPU %", "GPU %", "RAM %")
        for (label in labels) {
            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            col.gravity = Gravity.CENTER_HORIZONTAL
            col.minimumWidth = dpToPx(40)
            col.setPadding(dpToPx(3), 0, dpToPx(3), 0)

            val title = TextView(this)
            title.text = label
            title.textSize = 7f
            title.setTextColor(0xFFB8B8B8.toInt())
            title.gravity = Gravity.CENTER
            col.addView(title)

            val num = TextView(this)
            num.text = "--"
            num.textSize = 14f
            num.setTextColor(Color.WHITE)
            num.typeface = Typeface.DEFAULT_BOLD
            num.gravity = Gravity.CENTER
            col.addView(num)

            values.add(num)
            box.addView(col)
        }
        box.visibility = View.INVISIBLE

        val prefs = getSharedPreferences("ov", Context.MODE_PRIVATE)
        val winType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val winFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            winType,
            winFlags,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = prefs.getInt("x", dpToPx(40))
        lp.y = prefs.getInt("y", dpToPx(6))

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        box.setOnTouchListener { view, event ->
            val action = event.action
            if (action == MotionEvent.ACTION_DOWN) {
                startX = lp.x
                startY = lp.y
                touchX = event.rawX
                touchY = event.rawY
            }
            if (action == MotionEvent.ACTION_MOVE) {
                lp.x = startX + (event.rawX - touchX).toInt()
                lp.y = startY + (event.rawY - touchY).toInt()
                try {
                    wm.updateViewLayout(view, lp)
                } catch (ex: Exception) {
                }
            }
            if (action == MotionEvent.ACTION_UP) {
                prefs.edit().putInt("x", lp.x).putInt("y", lp.y).apply()
            }
            true
        }

        wm.addView(box, lp)
        root = box
    }

    private fun fmt(v: Int): String {
        if (v < 0) {
            return "--"
        }
        return v.coerceAtMost(999).toString()
    }

    // ---------- GPU ----------

    // Разбирает содержимое файла нагрузки GPU. Возвращает 0..100 или -1.
    private fun parseGpu(text: String, ratio: Boolean): Int {
        val n = digitsRe.findAll(text).mapNotNull { it.value.toLongOrNull() }.toList()
        if (n.isEmpty()) {
            return -1
        }
        if (ratio) {
            if (n.size < 2 || n[1] <= 0L) {
                return -1
            }
            return (100L * n[0] / n[1]).coerceIn(0L, 100L).toInt()
        }
        // "37", "37 %", "12@500000000Hz" -> берём первое число
        return n[0].coerceIn(0L, 100L).toInt()
    }

    // Один раз перебирает известные пути и возвращает первый, который реально читается.
    private fun findGpuSource(): GpuSrc? {
        val list = gpuCandidates.joinToString(" ")
        val out = Shell.run(
            "for f in $list; do if [ -r \"\$f\" ]; then echo \"\$f=>\$(cat \"\$f\" 2>/dev/null | head -c 100 | tr '\\n' ' ')\"; fi; done"
        )
        for (line in out.lines()) {
            val path = line.substringBefore("=>", "").trim()
            val body = line.substringAfter("=>", "")
            if (path.isEmpty() || body.isBlank()) {
                continue
            }
            val ratio = path.endsWith("gpubusy")
            if (parseGpu(body, ratio) >= 0) {
                return GpuSrc(path, ratio)
            }
        }
        return null
    }

    // ---------- FPS ----------

    private fun candidateLayers(pkg: String): List<String> {
        val all = Shell.run("dumpsys SurfaceFlinger --list").lines().map { it.trim() }.filter { it.isNotEmpty() }
        var lines = all.filter { it.contains(pkg) && !it.startsWith("Background") }
        if (lines.isEmpty()) {
            val key = pkg.substringAfterLast('.')
            if (key.length >= 4) {
                lines = all.filter { it.contains(key, ignoreCase = true) && !it.startsWith("Background") }
            }
        }
        if (lines.isEmpty()) {
            val bad = listOf("systemui", "launcher", "statusbar", "navigationbar", "wallpaper", "background", "screenDecor")
            lines = all.filter { l ->
                l.startsWith("SurfaceView") && bad.none { l.contains(it, ignoreCase = true) }
            }
        }
        val blast = lines.filter { it.startsWith("SurfaceView") && it.contains("BLAST") }
        val sv = lines.filter { it.startsWith("SurfaceView") && !it.contains("BLAST") }
        val other = lines.filter { !it.startsWith("SurfaceView") }
        return (blast + sv + other).distinct()
    }

    // Возвращает FPS слоя, 0 если новых кадров нет, -1 если данных нет.
    // Работает на 60/90/120/144 Гц.
    //
    // Что исправлено:
    // 1) Раньше свежесть данных проверялась сравнением таймстампов SurfaceFlinger с
    //    System.nanoTime(). Если игра грузит систему (CPU 95%) и dumpsys отвечает долго,
    //    или часы SF и nanoTime() расходятся на конкретном телефоне, получался ложный 0.
    //    Теперь свежесть определяется по прогрессу: сдвинулся ли самый новый кадр
    //    с прошлого замера. Никаких сравнений с часами телефона.
    // 2) Буфер latency хранит 128 кадров. На 144 Гц это меньше секунды, и счёт
    //    "кадров за 1 с" упирался в 128. Теперь при коротком буфере FPS считается
    //    по реальному интервалу между кадрами.
    private fun measureFps(layer: String, spaces: Regex, lastNewest: HashMap<String, Long>): Int {
        val lat = Shell.run("dumpsys SurfaceFlinger --latency '$layer'")
        val maxOk = Long.MAX_VALUE / 2
        val raw = ArrayList<Long>()
        for (row in lat.lines().drop(1)) {
            val c = row.trim().split(spaces)
            if (c.size < 3) {
                continue
            }
            var t = c[1].toLongOrNull()
            if (t == null || t <= 0L || t >= maxOk) {
                t = c[2].toLongOrNull()
            }
            if (t != null && t > 0L && t < maxOk) {
                raw.add(t)
            }
        }
        if (raw.size < 2) {
            return -1
        }
        val times = raw.distinct().sorted()
        if (times.size < 2) {
            return -1
        }
        val newest = times.last()

        // Новых кадров с прошлого замера нет, значит слой стоит
        val prev = lastNewest.put(layer, newest)
        if (prev != null && newest <= prev) {
            return 0
        }

        val buffered = newest - times.first()
        if (buffered < 1_000_000_000L) {
            // Буфер короче секунды (высокая частота кадров): считаем по интервалу
            return ((times.size - 1) * 1_000_000_000L / buffered).toInt()
        }
        val from = newest - 1_000_000_000L
        return times.count { it > from }
    }

    // Запасной способ №1: счётчик кадров из SurfaceFlinger timestats (Android 10+)
    private fun timestatsFrames(pkg: String): Map<String, Long>? {
        val out = Shell.run("dumpsys SurfaceFlinger --timestats -dump")
        if (out.isBlank()) {
            return null
        }
        val key = pkg.substringAfterLast('.')
        val res = HashMap<String, Long>()
        var name = ""
        var pack = ""
        for (line in out.lines()) {
            val t = line.trim()
            if (t.startsWith("layerName")) {
                name = t.substringAfter("=").trim()
                pack = ""
            } else if (t.startsWith("packageName")) {
                pack = t.substringAfter("=").trim()
            } else if (t.startsWith("totalFrames")) {
                val n = t.substringAfter("=").trim().toLongOrNull()
                val hit = name.contains(pkg) || pack.contains(pkg) ||
                    (key.length >= 4 && name.contains(key, ignoreCase = true))
                if (n != null && name.isNotEmpty() && hit) {
                    res[name] = n
                }
            }
        }
        return res
    }

    // Запасной способ №2: gfxinfo (приложения на HWUI)
    private fun gfxFrames(pkg: String, digits: Regex): Long? {
        val g = Shell.run("dumpsys gfxinfo $pkg | grep 'Total frames rendered'")
        return digits.find(g)?.value?.toLongOrNull()
    }

    private fun loop(pkg: String, my: Int) {
        var prevTotal = 0L
        var prevIdle = 0L
        var layer: String? = null
        var zeroStreak = 0
        var lastGoodFps = 0
        var prevTs: Map<String, Long>? = null
        var prevTsTime = 0L
        var prevGfx: Long? = null
        var prevGfxTime = 0L
        var noLayers = false
        var latNoRows = false
        var tsNone = false
        var gfxNone = false
        var seen = false
        var miss = 0
        var ticks = 0
        val lastNewest = HashMap<String, Long>()
        val focusRe = Regex("u\\d+ ([\\w.]+)/")
        val digits = Regex("\\d+")
        val spaces = Regex("\\s+")

        // Ищем рабочий источник GPU один раз, дальше читаем только его
        val gpuSrc = findGpuSource()
        val gpuCmd = if (gpuSrc != null) "cat ${gpuSrc.path} 2>/dev/null" else "echo"

        val cmdList = listOf(
            "head -n 1 /proc/stat",                                  // 0
            gpuCmd,                                                  // 1
            "dumpsys window | grep mCurrentFocus",                   // 2
            "grep -E 'MemTotal|MemAvailable' /proc/meminfo",         // 3
            "pidof $pkg"                                             // 4
        )
        val bigCmd = cmdList.joinToString(";echo '###';")

        Shell.run("dumpsys SurfaceFlinger --timestats -enable")

        while (gen == my) {
            val t0 = SystemClock.elapsedRealtime()
            ticks++

            val out = Shell.run(bigCmd)
            val parts = out.split("###").map { it.trim() }

            var cpu = -1
            val nums = parts.getOrElse(0) { "" }.split(spaces).drop(1).mapNotNull { it.toLongOrNull() }
            if (nums.size >= 5) {
                val cpuTotal = nums.take(8).sum()
                val cpuIdle = nums.subList(3, 5).sum()
                if (prevTotal > 0L && cpuTotal > prevTotal) {
                    val dTotal = cpuTotal - prevTotal
                    val dIdle = cpuIdle - prevIdle
                    cpu = (100L * (dTotal - dIdle) / dTotal).toInt()
                }
                prevTotal = cpuTotal
                prevIdle = cpuIdle
            }

            var gpu = -1
            if (gpuSrc != null) {
                gpu = parseGpu(parts.getOrElse(1) { "" }, gpuSrc.ratio)
            }

            val focus = focusRe.find(parts.getOrElse(2) { "" })?.groupValues?.get(1)
            val inGame = focus == pkg

            var memTotal = 0L
            var memAvail = 0L
            for (line in parts.getOrElse(3) { "" }.lines()) {
                val n = digits.find(line)?.value?.toLongOrNull()
                if (n == null) {
                    continue
                }
                if (line.startsWith("MemTotal")) {
                    memTotal = n
                } else if (line.startsWith("MemAvailable")) {
                    memAvail = n
                }
            }
            var ram = -1
            if (memTotal > 0L) {
                ram = (100L * (memTotal - memAvail) / memTotal).toInt()
            }

            val alive = parts.getOrElse(4) { "" }.isNotEmpty()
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

            var fps = -1
            if (inGame) {
                val cur = layer
                val needPick = cur == null || ticks % 15 == 0 || (zeroStreak >= 2 && ticks % 2 == 0)
                if (needPick) {
                    val cands = candidateLayers(pkg).take(6)
                    noLayers = cands.isEmpty()
                    var bestL: String? = null
                    var bestF = -1
                    for (cand in cands) {
                        val f = measureFps(cand, spaces, lastNewest)
                        if (f > bestF) {
                            bestF = f
                            bestL = cand
                        }
                    }
                    latNoRows = cands.isNotEmpty() && bestF < 0
                    if (bestL != null) {
                        layer = bestL
                        fps = bestF
                    }
                } else if (cur != null) {
                    fps = measureFps(cur, spaces, lastNewest)
                    latNoRows = fps < 0
                }

                // Если основной способ не дал данных (или показал 0), пробуем запасные
                if (fps <= 0) {
                    val nowMs = SystemClock.elapsedRealtime()
                    var f = -1

                    val ts = timestatsFrames(pkg)
                    tsNone = ts == null || ts.isEmpty()
                    if (ts != null && ts.isNotEmpty()) {
                        val prev = prevTs
                        val dt = nowMs - prevTsTime
                        if (prev != null && dt in 1L..8000L) {
                            var best = -1L
                            for ((k, v) in ts) {
                                val p = prev[k]
                                if (p != null && v - p > best) {
                                    best = v - p
                                }
                            }
                            if (best >= 0L) {
                                f = ((best * 1000L + dt / 2) / dt).toInt()
                            }
                        }
                        prevTs = ts
                        prevTsTime = nowMs
                    }

                    if (f < 0) {
                        val g = gfxFrames(pkg, digits)
                        gfxNone = g == null
                        if (g != null) {
                            val pg = prevGfx
                            val dtg = nowMs - prevGfxTime
                            if (pg != null && dtg in 1L..8000L && g >= pg) {
                                f = (((g - pg) * 1000L + dtg / 2) / dtg).toInt()
                            }
                            prevGfx = g
                            prevGfxTime = nowMs
                        }
                    }

                    if (f >= 0 && (f > 0 || fps < 0)) {
                        fps = f
                    }
                }
                zeroStreak = if (fps <= 0) zeroStreak + 1 else 0
                if (fps > 0) {
                    lastGoodFps = fps
                }
            } else {
                lastGoodFps = 0
                zeroStreak = 0
            }

            // Не показываем одиночный ложный 0: держим прошлое значение до 2 тиков подряд
            val shownFps = if (fps == 0 && zeroStreak <= 2 && lastGoodFps > 0) lastGoodFps else fps

            // Код диагностики: показывается вместо "--", если FPS получить не удалось
            val mask = (if (noLayers) 1 else 0) + (if (latNoRows) 2 else 0) +
                (if (tsNone) 4 else 0) + (if (gfxNone) 8 else 0)
            val fpsText = if (fps < 0 && inGame && ticks > 3) "E$mask" else fmt(shownFps)

            val vis = if (inGame) View.VISIBLE else View.INVISIBLE
            val shownCpu = cpu
            val shownRam = ram
            // Если у телефона нет читаемого источника GPU, честно пишем N/A вместо "--"
            val gpuText = if (gpuSrc == null) "N/A" else fmt(gpu)
            ui.post {
                if (gen == my) {
                    root?.visibility = vis
                    values[0].text = fpsText
                    values[1].text = fmt(shownCpu)
                    values[2].text = gpuText
                    values[3].text = fmt(shownRam)
                }
            }

            val spent = SystemClock.elapsedRealtime() - t0
            val wait = 1000L - spent
            try {
                Thread.sleep(if (wait > 150L) wait else 150L)
            } catch (e: InterruptedException) {
                break
            }
        }
    }

    override fun onDestroy() {
        gen++
        val r = root
        if (r != null) {
            try {
                wm.removeView(r)
            } catch (e: Exception) {
            }
        }
        root = null
        super.onDestroy()
    }
}

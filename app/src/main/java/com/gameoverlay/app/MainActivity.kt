package com.gameoverlay.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

class MainActivity : Activity() {

    private class App(val label: String, val pkg: String, val icon: Drawable)

    private lateinit var status: TextView
    private val apps = ArrayList<App>()

    private val permListener = Shizuku.OnRequestPermissionResultListener { _, _ ->
        runOnUiThread { refreshStatus() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(8))
        }
        status = TextView(this).apply { textSize = 15f }
        val b1 = Button(this).apply {
            text = "Разрешить оверлей"
            setOnClickListener {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            }
        }
        val b2 = Button(this).apply {
            text = "Разрешить Shizuku"
            setOnClickListener {
                try {
                    if (!Shizuku.pingBinder()) {
                        toast("Сначала запустите Shizuku")
                    } else if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                        Shizuku.requestPermission(1)
                    } else {
                        refreshStatus()
                    }
                } catch (e: Throwable) {
                    toast("Сначала запустите Shizuku")
                }
            }
        }
        val title = TextView(this).apply {
            text = "Запустить с оверлеем:"
            textSize = 18f
            setPadding(0, dp(12), 0, 0)
        }
        header.addView(status)
        header.addView(b1)
        header.addView(b2)
        header.addView(title)

        loadApps()

        val list = ListView(this)
        list.addHeaderView(header, null, false)
        list.adapter = object : BaseAdapter() {
            override fun getCount() = apps.size
            override fun getItem(position: Int) = apps[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(8), dp(16), dp(8))
                    addView(ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                    })
                    addView(TextView(context).apply {
                        textSize = 16f
                        setPadding(dp(12), 0, 0, 0)
                    })
                }
                val a = apps[position]
                (row.getChildAt(0) as ImageView).setImageDrawable(a.icon)
                (row.getChildAt(1) as TextView).text = a.label
                return row
            }
        }
        list.setOnItemClickListener { _, _, pos, _ ->
            val i = pos - 1
            if (i in apps.indices) launch(apps[i].pkg)
        }
        setContentView(list)

        Shizuku.addRequestPermissionResultListener(permListener)
    }

    private fun loadApps() {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        packageManager.queryIntentActivities(i, 0)
            .filter { it.activityInfo.packageName != packageName }
            .map {
                App(
                    it.loadLabel(packageManager).toString(),
                    it.activityInfo.packageName,
                    it.loadIcon(packageManager)
                )
            }
            .distinctBy { it.pkg }
            .sortedWith(compareBy({ !it.pkg.contains("mojang") }, { it.label.lowercase() }))
            .forEach { apps.add(it) }
    }

    private fun launch(pkg: String) {
        if (!Settings.canDrawOverlays(this)) {
            toast("Сначала разрешите оверлей")
            return
        }
        if (!Shell.available()) {
            toast("Запустите Shizuku и разрешите доступ")
            return
        }
        val launchIntent = packageManager.getLaunchIntentForPackage(pkg) ?: return
        startForegroundService(Intent(this, OverlayService::class.java).putExtra("pkg", pkg))
        startActivity(launchIntent)
    }

    private fun refreshStatus() {
        val ov = Settings.canDrawOverlays(this)
        val sh = Shell.available()
        status.text = "Оверлей: " + (if (ov) "разрешён ✓" else "не разрешён ✗") +
            "\nShizuku: " + (if (sh) "работает ✓" else "не запущен или нет доступа ✗")
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permListener)
        super.onDestroy()
    }
}
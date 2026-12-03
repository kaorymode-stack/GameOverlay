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

class AppItem(val label: String, val pkg: String, val icon: Drawable)

class MainActivity : Activity() {

    private lateinit var status: TextView
    private val apps = ArrayList<AppItem>()

    private val permListener = Shizuku.OnRequestPermissionResultListener { _, _ ->
        runOnUiThread { refreshStatus() }
    }

    private fun dpToPx(v: Int): Int {
        return (v * resources.displayMetrics.density).toInt()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 33) {
            val granted = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            if (granted != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
            }
        }

        val header = LinearLayout(this)
        header.orientation = LinearLayout.VERTICAL
        header.setPadding(dpToPx(16), dpToPx(16), dpToPx(16), dpToPx(8))

        status = TextView(this)
        status.textSize = 15f

        val b1 = Button(this)
        b1.text = "Allow overlay"
        b1.setOnClickListener {
            val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + packageName))
            startActivity(i)
        }

        val b2 = Button(this)
        b2.text = "Allow Shizuku"
        b2.setOnClickListener {
            try {
                if (!Shizuku.pingBinder()) {
                    toast("Start Shizuku first")
                } else if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                    Shizuku.requestPermission(1)
                } else {
                    refreshStatus()
                }
            } catch (e: Throwable) {
                toast("Start Shizuku first")
            }
        }

        val title = TextView(this)
        title.text = "Launch with overlay:"
        title.textSize = 18f
        title.setPadding(0, dpToPx(12), 0, 0)

        header.addView(status)
        header.addView(b1)
        header.addView(b2)
        header.addView(title)

        loadApps()

        val list = ListView(this)
        list.addHeaderView(header, null, false)
        list.adapter = AppAdapter()
        list.setOnItemClickListener { _, _, pos, _ ->
            val idx = pos - 1
            if (idx >= 0 && idx < apps.size) {
                launchGame(apps[idx].pkg)
            }
        }
        setContentView(list)

        Shizuku.addRequestPermissionResultListener(permListener)
    }

    private inner class AppAdapter : BaseAdapter() {
        override fun getCount(): Int = apps.size

        override fun getItem(position: Int): Any = apps[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row: LinearLayout
            if (convertView is LinearLayout) {
                row = convertView
            } else {
                row = LinearLayout(this@MainActivity)
                row.orientation = LinearLayout.HORIZONTAL
                row.gravity = Gravity.CENTER_VERTICAL
                row.setPadding(dpToPx(16), dpToPx(8), dpToPx(16), dpToPx(8))

                val iv = ImageView(this@MainActivity)
                iv.layoutParams = LinearLayout.LayoutParams(dpToPx(40), dpToPx(40))
                row.addView(iv)

                val tv = TextView(this@MainActivity)
                tv.textSize = 16f
                tv.setPadding(dpToPx(12), 0, 0, 0)
                row.addView(tv)
            }
            val item = apps[position]
            (row.getChildAt(0) as ImageView).setImageDrawable(item.icon)
            (row.getChildAt(1) as TextView).text = item.label
            return row
        }
    }

    private fun loadApps() {
        val i = Intent(Intent.ACTION_MAIN)
        i.addCategory(Intent.CATEGORY_LAUNCHER)
        val found = packageManager.queryIntentActivities(i, 0)
        val seen = HashSet<String>()
        val result = ArrayList<AppItem>()
        for (ri in found) {
            val p = ri.activityInfo.packageName
            if (p == packageName) {
                continue
            }
            if (!seen.add(p)) {
                continue
            }
            result.add(AppItem(ri.loadLabel(packageManager).toString(), p, ri.loadIcon(packageManager)))
        }
        result.sortWith(Comparator { a, b ->
            val am = a.pkg.contains("mojang")
            val bm = b.pkg.contains("mojang")
            if (am && !bm) {
                -1
            } else if (!am && bm) {
                1
            } else {
                a.label.lowercase().compareTo(b.label.lowercase())
            }
        })
        apps.addAll(result)
    }

    private fun launchGame(pkg: String) {
        if (!Settings.canDrawOverlays(this)) {
            toast("Allow overlay first")
            return
        }
        if (!Shell.available()) {
            toast("Start Shizuku and allow access")
            return
        }
        val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
        if (launchIntent == null) {
            return
        }
        val svc = Intent(this, OverlayService::class.java)
        svc.putExtra("pkg", pkg)
        startForegroundService(svc)
        startActivity(launchIntent)
    }

    private fun refreshStatus() {
        val ov = Settings.canDrawOverlays(this)
        val sh = Shell.available()
        val line1 = "Overlay: " + (if (ov) "OK" else "not allowed")
        val line2 = "Shizuku: " + (if (sh) "OK" else "not running or no access")
        status.text = line1 + "\n" + line2
    }

    private fun toast(s: String) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permListener)
        super.onDestroy()
    }
}

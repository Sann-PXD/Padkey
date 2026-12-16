package com.example.padkey

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

class MainActivity : Activity() {
    private lateinit var box: LinearLayout
    private var status: TextView? = null
    private val onPerm = Shizuku.OnRequestPermissionResultListener { _, _ -> runOnUiThread { refresh() } }
    private val onBinder = Shizuku.OnBinderReceivedListener { runOnUiThread { refresh() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        setContentView(ScrollView(this).apply { addView(box) })
        Shizuku.addRequestPermissionResultListener(onPerm)
        Shizuku.addBinderReceivedListener(onBinder)
        render()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(onPerm)
        Shizuku.removeBinderReceivedListener(onBinder)
        super.onDestroy()
    }

    private fun edit(f: (KeyStore) -> Unit) {
        val s = KeyStore(this)
        f(s)
        s.save()
        if (OverlayService.running) {
            startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_RELOAD))
        }
    }

    private fun render() {
        box.removeAllViews()
        val st = KeyStore(this)
        box.addView(tv("PadKey", 28f))
        val s = tv("", 16f)
        status = s
        box.addView(s)
        box.addView(btn("1. Izinkan tampil di atas aplikasi lain") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        box.addView(btn("2. Izinkan Shizuku") {
            if (!ShizukuShell.binderAlive()) toast("Buka aplikasi Shizuku dan jalankan dulu")
            else Shizuku.requestPermission(1)
        })
        box.addView(btn("Hubungkan ulang layanan tombol") {
            ShizukuShell.reset(applicationContext)
            box.postDelayed({ refresh() }, 1500)
        })
        box.addView(btn("Sumber input: ${KeyStore.SOURCES[st.sourceIdx].first}\n(ketuk untuk ganti)") {
            edit { it.sourceIdx = (it.sourceIdx + 1) % KeyStore.SOURCES.size }
            render()
        })

        box.addView(tv("\nProfil aktif: ${st.profile().name} (${st.cur + 1}/${st.profiles.size})", 16f))
        box.addView(btn("Ganti profil") {
            edit { it.cur = (it.cur + 1) % it.profiles.size }
            render()
        })
        box.addView(btn("Profil baru") {
            ask("Nama profil", "") { n ->
                edit {
                    it.profiles.add(Profile(n))
                    it.cur = it.profiles.size - 1
                }
                render()
            }
        })
        box.addView(btn("Ganti nama profil") {
            ask("Nama baru", st.profile().name) { n ->
                edit { it.profile().name = n }
                render()
            }
        })
        if (st.profiles.size > 1) {
            box.addView(btn("Hapus profil ini") {
                edit {
                    it.profiles.removeAt(it.cur)
                    it.cur = 0
                }
                render()
            })
        }

        box.addView(tv("\nTampilan", 16f))
        slider("Transparansi (kepekatan)", 30, 100, st.opacity) { v -> edit { it.opacity = v } }
        slider("Ukuran tombol", 70, 160, st.scale) { v -> edit { it.scale = v } }
        sw("Getar saat tombol ditekan", st.haptic) { c -> edit { it.haptic = c } }
        sw("Auto-ulang saat tombol ditahan", st.autoRepeat) { c -> edit { it.autoRepeat = c } }

        box.addView(tv("\nFPS & Ping (pojok kiri atas)", 16f))
        sw("Tampilkan FPS & Ping", st.hud) { c -> edit { it.hud = c } }
        slider("Geser dari kiri (hindari notch)", 0, 120, st.hudX, " dp") { v -> edit { it.hudX = v } }
        box.addView(btn("Server ping: ${st.pingHost}\n(ketuk untuk ganti, format host:port)") {
            ask("Server ping (host:port)", st.pingHost) { n ->
                edit { it.pingHost = n }
                render()
            }
        })
        box.addView(
            tv(
                "FPS dibaca dari SurfaceFlinger lewat Shizuku, jadi Shizuku harus aktif. " +
                    "Ping = waktu sambung TCP ke server di atas. Overlay ini tembus sentuhan.",
                12f
            )
        )

        box.addView(tv("", 8f))
        box.addView(btn("Mulai") { start() })
        box.addView(btn("Berhenti") { stopService(Intent(this, OverlayService::class.java)) })
        box.addView(
            tv(
                "\nTap + = buka/tutup panel.\nTahan + = pilih tombol / rekam makro.\nSeret + untuk memindahkan.\n" +
                    "Ketuk 2x cepat pada tombol = menu (Panel/Mandiri, Kunci, Ketuk titik, Ukuran, Hapus).\n" +
                    "Tombol ✎ di panel = mode atur posisi tombol Mandiri.",
                13f
            )
        )
        refresh()
    }

    private fun start() {
        if (!Settings.canDrawOverlays(this)) {
            toast("Beri izin overlay dulu")
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        if (!ShizukuShell.ready()) toast("Shizuku belum siap, tombol belum akan berfungsi")
        ShizukuShell.connect(applicationContext)
        startForegroundService(Intent(this, OverlayService::class.java))
    }

    private fun refresh() {
        val sv = status ?: return
        ShizukuShell.connect(applicationContext)
        val o = if (Settings.canDrawOverlays(this)) "✅" else "❌"
        val s = when {
            ShizukuShell.ready() -> "✅"
            ShizukuShell.binderAlive() -> "⚠️ belum diizinkan"
            else -> "❌ belum berjalan"
        }
        val l = if (ShizukuShell.connected()) {
            "✅ " + ShizukuShell.status()
        } else {
            "⏳ " + ShizukuShell.lastError.ifEmpty { "menyambung..." }
        }
        sv.text = "Overlay: $o\nShizuku: $s\nLayanan tombol: $l"
    }

    private fun ask(title: String, initial: String, ok: (String) -> Unit) {
        val et = EditText(this)
        et.setText(initial)
        et.setSingleLine()
        AlertDialog.Builder(this).setTitle(title).setView(et)
            .setPositiveButton("OK") { _, _ ->
                val t = et.text.toString().trim()
                if (t.isNotEmpty()) ok(t)
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun slider(
        name: String, minV: Int, maxV: Int, value: Int, unit: String = "%", onDone: (Int) -> Unit
    ) {
        val label = tv("$name: $value$unit", 14f)
        val sb = SeekBar(this)
        sb.max = maxV - minV
        sb.progress = value - minV
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                label.text = "$name: ${p + minV}$unit"
            }

            override fun onStartTrackingTouch(s: SeekBar?) {}

            override fun onStopTrackingTouch(s: SeekBar?) {
                onDone((s?.progress ?: 0) + minV)
            }
        })
        box.addView(label)
        box.addView(sb)
    }

    private fun sw(label: String, on: Boolean, f: (Boolean) -> Unit) {
        val s = Switch(this)
        s.text = label
        s.isChecked = on
        s.setOnCheckedChangeListener { _, c -> f(c) }
        box.addView(s)
    }

    private fun tv(t: String, size: Float): TextView {
        val v = TextView(this)
        v.text = t
        v.textSize = size
        return v
    }

    private fun btn(t: String, f: () -> Unit): Button {
        val b = Button(this)
        b.text = t
        b.setOnClickListener { f() }
        return b
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}

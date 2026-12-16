package com.example.padkey

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowManager.LayoutParams as WLP
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class OverlayService : Service() {
    companion object {
        const val ACTION_STOP = "com.example.padkey.STOP"
        const val ACTION_RELOAD = "com.example.padkey.RELOAD"

        @Volatile
        var running = false
    }

    private lateinit var wm: WindowManager
    private lateinit var store: KeyStore
    private lateinit var lp: WLP
    private lateinit var bubble: TextView
    private lateinit var panel: LinearLayout
    private lateinit var chip: TextView
    private lateinit var editBtn: TextView
    private lateinit var grid: GridLayout
    private var root: LinearLayout? = null
    private var picker: View? = null
    private var menu: View? = null
    private var editMode = false
    private var lastWarn = 0L
    private val active = HashMap<Int, KeyCfg>()
    private val held = HashSet<Int>()
    private val freeViews = HashMap<Int, View>()
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    // ---- HUD FPS & Ping ----
    private var hud: TextView? = null
    private var hudLp: WLP? = null

    @Volatile
    private var hudOn = false

    @Volatile
    private var pingMs = -1
    private var hudTickCount = 0
    private val hudBusy = AtomicBoolean(false)
    private val pingBusy = AtomicBoolean(false)
    private val hudWorker = Executors.newSingleThreadExecutor()
    private val pingWorker = Executors.newSingleThreadExecutor()

    private val hudTick = object : Runnable {
        override fun run() {
            if (!hudOn) return
            if (hudBusy.compareAndSet(false, true)) {
                hudWorker.execute {
                    try {
                        val r = ShizukuShell.fps()
                        val v = r?.substringBefore('|')?.toIntOrNull() ?: -1
                        handler.post { updateHud(v) }
                    } finally {
                        hudBusy.set(false)
                    }
                }
            }
            hudTickCount++
            if (hudTickCount % 2 == 1 && pingBusy.compareAndSet(false, true)) {
                pingWorker.execute {
                    try {
                        pingMs = measurePing()
                    } finally {
                        pingBusy.set(false)
                    }
                }
            }
            handler.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val act = intent?.action
        if (act == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (act == ACTION_RELOAD) {
            if (root != null) {
                store.reload()
                rebuildKeys()
                applyHud()
            }
            return START_STICKY
        }
        if (root == null) {
            startAsForeground()
            wm = getSystemService(WINDOW_SERVICE) as WindowManager
            store = KeyStore(this)
            ShizukuShell.connect(applicationContext)
            buildOverlay()
            running = true
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        hudOn = false
        handler.removeCallbacksAndMessages(null)
        if (root != null) {
            releaseAll()
            removeWin(root)
            removeWin(picker)
            removeWin(menu)
            removeWin(hud)
            hud = null
            for (v in freeViews.values) removeWin(v)
            freeViews.clear()
        }
        worker.shutdown()
        hudWorker.shutdown()
        pingWorker.shutdown()
        super.onDestroy()
    }

    private fun removeWin(v: View?) {
        if (v == null) return
        try {
            wm.removeView(v)
        } catch (_: Exception) {
        }
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("pk", "PadKey", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 0, Intent(this, OverlayService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        @Suppress("DEPRECATION")
        val n = Notification.Builder(this, "pk")
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle("PadKey aktif")
            .addAction(0, "Berhenti", stop)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, n)
    }

    // ---------- helper tampilan ----------
    private fun dpi(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun dpf(v: Float): Int = (v * resources.displayMetrics.density).toInt()

    private fun bg(color: Int, r: Int, oval: Boolean = false): GradientDrawable {
        val d = GradientDrawable()
        d.setColor(color)
        if (oval) d.shape = GradientDrawable.OVAL else d.cornerRadius = dpi(r).toFloat()
        return d
    }

    private fun wlp(w: Int, h: Int): WLP {
        val p = WLP(
            w, h, WLP.TYPE_APPLICATION_OVERLAY,
            WLP.FLAG_NOT_FOCUSABLE or WLP.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.TOP or Gravity.START
        return p
    }

    private fun style(v: TextView, on: Boolean) {
        val cfg = v.tag as? KeyCfg
        val free = cfg != null && cfg.free
        val base = if (free) 0xFF37474F.toInt() else 0xFF424242.toInt()
        val d = bg(if (on) 0xFF1565C0.toInt() else base, if (free) 14 else 6)
        if (editMode && free) d.setStroke(dpi(2), 0xFFFFA000.toInt())
        v.background = d
    }

    private fun keyView(label: String, sp: Float): TextView {
        val v = TextView(this)
        v.text = label
        v.textSize = sp
        v.gravity = Gravity.CENTER
        v.maxLines = 2
        v.setTextColor(Color.WHITE)
        v.isClickable = true
        v.setPadding(dpi(2), 0, dpi(2), 0)
        style(v, false)
        return v
    }

    private fun pill(t: String, f: () -> Unit): TextView {
        val v = TextView(this)
        v.text = t
        v.setTextColor(Color.WHITE)
        v.textSize = 12f
        v.setPadding(dpi(10), dpi(8), dpi(10), dpi(8))
        v.background = bg(0xFF1565C0.toInt(), 8)
        v.setOnClickListener { f() }
        val p = LinearLayout.LayoutParams(-2, -2)
        p.leftMargin = dpi(4)
        v.layoutParams = p
        return v
    }

    private fun labelOf(c: KeyCfg): String {
        val base = if (c.label.isNotEmpty()) c.label else KeyLayout.labelOf(c.code)
        return if (c.tap) base + "◎" else base
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    private fun warn() {
        val now = SystemClock.uptimeMillis()
        if (now - lastWarn > 2000) {
            lastWarn = now
            ShizukuShell.connect(applicationContext)
            if (!ShizukuShell.ready()) {
                toast("Shizuku belum aktif / belum diizinkan")
            } else {
                toast("Layanan tombol belum tersambung. Buka PadKey lalu ketuk Hubungkan ulang.")
            }
        }
    }

    // ---------- HUD FPS & Ping ----------
    private fun applyHud() {
        val want = store.hud
        if (want && hud == null) {
            val tv = TextView(this)
            tv.textSize = 12f
            tv.typeface = Typeface.MONOSPACE
            tv.setTextColor(Color.WHITE)
            tv.setPadding(dpi(8), dpi(3), dpi(8), dpi(3))
            tv.background = bg(0x99000000.toInt(), 6)
            tv.text = "FPS --   PING --"
            val p = WLP(
                WLP.WRAP_CONTENT, WLP.WRAP_CONTENT, WLP.TYPE_APPLICATION_OVERLAY,
                WLP.FLAG_NOT_FOCUSABLE or WLP.FLAG_NOT_TOUCHABLE or
                    WLP.FLAG_LAYOUT_IN_SCREEN or WLP.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
            p.gravity = Gravity.TOP or Gravity.START
            p.x = dpi(6 + store.hudX)
            p.y = dpi(6)
            if (Build.VERSION.SDK_INT >= 28) {
                p.layoutInDisplayCutoutMode = WLP.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            wm.addView(tv, p)
            hud = tv
            hudLp = p
            hudOn = true
            hudTickCount = 0
            handler.post(hudTick)
        } else if (!want && hud != null) {
            hudOn = false
            handler.removeCallbacks(hudTick)
            removeWin(hud)
            hud = null
            hudLp = null
        } else if (want && hud != null) {
            val p = hudLp
            if (p != null) {
                p.x = dpi(6 + store.hudX)
                try {
                    wm.updateViewLayout(hud, p)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun measurePing(): Int {
        val hp = store.pingHost.trim()
        val host = hp.substringBeforeLast(':', hp)
        val port = hp.substringAfterLast(':', "").toIntOrNull() ?: 443
        val s = Socket()
        return try {
            val addr = InetSocketAddress(host, port)
            val t0 = System.nanoTime()
            s.connect(addr, 1500)
            ((System.nanoTime() - t0) / 1_000_000L).toInt()
        } catch (_: Throwable) {
            -1
        } finally {
            try {
                s.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun SpannableStringBuilder.addColored(t: String, c: Int) {
        val s = length
        append(t)
        setSpan(ForegroundColorSpan(c), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun updateHud(fps: Int) {
        val v = hud ?: return
        val sb = SpannableStringBuilder()
        sb.addColored("FPS ", 0xFFE0E0E0.toInt())
        val fc = when {
            fps < 0 -> 0xFFBDBDBD.toInt()
            fps >= 55 -> 0xFF66BB6A.toInt()
            fps >= 30 -> 0xFFFFCA28.toInt()
            else -> 0xFFEF5350.toInt()
        }
        sb.addColored(if (fps >= 0) fps.toString() else "--", fc)
        sb.addColored("   PING ", 0xFFE0E0E0.toInt())
        val p = pingMs
        val pc = when {
            p < 0 -> 0xFFBDBDBD.toInt()
            p < 60 -> 0xFF66BB6A.toInt()
            p < 120 -> 0xFFFFCA28.toInt()
            else -> 0xFFEF5350.toInt()
        }
        sb.addColored(if (p >= 0) "$p ms" else "--", pc)
        v.text = sb
    }

    // ---------- bubble + panel ----------
    private fun buildOverlay() {
        bubble = TextView(this)
        bubble.text = "+"
        bubble.textSize = 26f
        bubble.gravity = Gravity.CENTER
        bubble.setTextColor(Color.WHITE)
        bubble.background = bg(0xE61565C0.toInt(), 0, true)

        chip = TextView(this)
        chip.textSize = 12f
        chip.setTextColor(Color.WHITE)
        chip.gravity = Gravity.CENTER_VERTICAL
        chip.setPadding(dpi(8), 0, dpi(8), 0)
        chip.maxLines = 1
        chip.background = bg(0xFF263238.toInt(), 6)
        chip.setOnClickListener { cycleProfile() }

        editBtn = TextView(this)
        editBtn.text = "✎"
        editBtn.textSize = 16f
        editBtn.gravity = Gravity.CENTER
        editBtn.setTextColor(Color.WHITE)
        editBtn.setOnClickListener {
            editMode = !editMode
            rebuildKeys()
        }

        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.addView(chip, LinearLayout.LayoutParams(0, dpi(34), 1f))
        val ep = LinearLayout.LayoutParams(dpi(40), dpi(34))
        ep.leftMargin = dpi(4)
        top.addView(editBtn, ep)

        grid = GridLayout(this)
        grid.columnCount = 4

        panel = LinearLayout(this)
        panel.orientation = LinearLayout.VERTICAL
        panel.visibility = View.GONE
        panel.background = bg(0xF2212121.toInt(), 12)
        panel.setPadding(dpi(6), dpi(6), dpi(6), dpi(6))
        panel.minimumWidth = dpi(216)
        panel.addView(top, LinearLayout.LayoutParams(-1, -2))
        val gp = LinearLayout.LayoutParams(-2, -2)
        gp.topMargin = dpi(4)
        panel.addView(grid, gp)

        val r = LinearLayout(this)
        r.orientation = LinearLayout.VERTICAL
        r.addView(bubble, LinearLayout.LayoutParams(dpi(52), dpi(52)))
        val pp = LinearLayout.LayoutParams(-2, -2)
        pp.topMargin = dpi(4)
        r.addView(panel, pp)
        root = r

        lp = wlp(WLP.WRAP_CONTENT, WLP.WRAP_CONTENT)
        lp.x = dpi(8)
        lp.y = dpi(200)
        attachDrag(bubble)
        wm.addView(r, lp)
        rebuildKeys()
        applyHud()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDrag(v: View) {
        var sx = 0f
        var sy = 0f
        var ox = 0
        var oy = 0
        var moved = false
        var longFired = false
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        val longRun = Runnable {
            longFired = true
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            openPicker()
        }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX
                    sy = e.rawY
                    ox = lp.x
                    oy = lp.y
                    moved = false
                    longFired = false
                    handler.postDelayed(longRun, 500)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - sx).toInt()
                    val dy = (e.rawY - sy).toInt()
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) {
                        moved = true
                        handler.removeCallbacks(longRun)
                    }
                    if (moved) {
                        lp.x = ox + dx
                        lp.y = oy + dy
                        wm.updateViewLayout(root, lp)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longRun)
                    if (!moved && !longFired) togglePanel()
                }
                MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(longRun)
            }
            true
        }
    }

    private fun togglePanel() {
        val open = panel.visibility != View.VISIBLE
        panel.visibility = if (open) View.VISIBLE else View.GONE
        bubble.text = if (open) "–" else "+"
        wm.updateViewLayout(root, lp)
    }

    private fun cycleProfile() {
        store.cur = (store.cur + 1) % store.profiles.size
        store.save()
        rebuildKeys()
    }

    private fun commit() {
        store.save()
        rebuildKeys()
    }

    // ---------- bangun semua tombol (panel + mandiri) ----------
    private fun releaseAll() {
        for (c in active.values.toList()) keyUp(c)
        active.clear()
        held.clear()
    }

    private fun rebuildKeys() {
        releaseAll()
        grid.removeAllViews()
        for (v in freeViews.values) removeWin(v)
        freeViews.clear()
        val sc = store.scale / 100f
        val prof = store.profile()
        chip.text = "▾ " + prof.name
        editBtn.background = bg(if (editMode) 0xFFFFA000.toInt() else 0xFF263238.toInt(), 6)
        var panelCount = 0
        for (cfg in prof.keys) {
            val v = keyView(labelOf(cfg), if (cfg.free) 13f else 11f)
            v.tag = cfg
            style(v, false)
            if (cfg.free) {
                val s = dpf(cfg.size * sc)
                val w = wlp(s, s)
                w.x = cfg.x
                w.y = cfg.y
                v.alpha = store.opacity / 100f
                bindKey(v, cfg, w)
                wm.addView(v, w)
                freeViews[cfg.uid] = v
            } else {
                bindKey(v, cfg, null)
                val gl = GridLayout.LayoutParams()
                gl.width = dpf(48 * sc)
                gl.height = dpf(44 * sc)
                gl.setMargins(dpi(2), dpi(2), dpi(2), dpi(2))
                grid.addView(v, gl)
                panelCount++
            }
        }
        if (panelCount == 0) {
            val hint = TextView(this)
            hint.text = "Tahan + untuk\ntambah tombol"
            hint.setTextColor(Color.WHITE)
            hint.textSize = 12f
            grid.addView(hint, GridLayout.LayoutParams(GridLayout.spec(0), GridLayout.spec(0, 4)))
        }
        root?.alpha = store.opacity / 100f
        root?.let { wm.updateViewLayout(it, lp) }
    }

    // ---------- kirim tombol ----------
    private fun sendKey(action: Int, code: Int): Boolean =
        ShizukuShell.send(action, code, ShizukuShell.metaOf(held), KeyStore.SOURCES[store.sourceIdx].second)

    private fun keyDown(cfg: KeyCfg) {
        active[cfg.uid] = cfg
        if (cfg.macro.isNotEmpty()) {
            runMacro(cfg.macro)
        } else if (cfg.tap) {
            if (!ShizukuShell.touch(0, cfg.uid, cfg.tx.toFloat(), cfg.ty.toFloat())) warn()
        } else {
            held.add(cfg.code)
            if (!sendKey(KeyEvent.ACTION_DOWN, cfg.code)) warn()
        }
    }

    private fun keyUp(cfg: KeyCfg) {
        active.remove(cfg.uid)
        if (cfg.macro.isNotEmpty()) return
        if (cfg.tap) {
            ShizukuShell.touch(1, cfg.uid, 0f, 0f)
        } else {
            held.remove(cfg.code)
            sendKey(KeyEvent.ACTION_UP, cfg.code)
        }
    }

    private fun runMacro(s: String) {
        val src = KeyStore.SOURCES[store.sourceIdx].second
        worker.execute {
            for (step in s.split(";")) {
                val c = step.split("+").mapNotNull { it.toIntOrNull() }
                if (c.isEmpty()) continue
                val mods = c.dropLast(1)
                val k = c.last()
                val meta = ShizukuShell.metaOf(mods)
                for (m in mods) ShizukuShell.send(KeyEvent.ACTION_DOWN, m, meta, src)
                ShizukuShell.send(KeyEvent.ACTION_DOWN, k, meta, src)
                Thread.sleep(40)
                ShizukuShell.send(KeyEvent.ACTION_UP, k, meta, src)
                for (m in mods.reversed()) ShizukuShell.send(KeyEvent.ACTION_UP, m, 0, src)
                Thread.sleep(90)
            }
        }
    }

    private fun pressDown(v: TextView, cfg: KeyCfg) {
        if (store.haptic) v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (cfg.latch) {
            if (active.containsKey(cfg.uid)) {
                keyUp(cfg)
                style(v, false)
            } else {
                keyDown(cfg)
                style(v, true)
            }
        } else {
            keyDown(cfg)
            style(v, true)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindKey(v: TextView, cfg: KeyCfg, w: WLP?) {
        var sx = 0f
        var sy = 0f
        var ox = 0
        var oy = 0
        var lastTap = 0L
        var consumed = false
        var dragging = false
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        val rep = object : Runnable {
            override fun run() {
                if (active.containsKey(cfg.uid)) {
                    sendKey(KeyEvent.ACTION_DOWN, cfg.code)
                    handler.postDelayed(this, 70)
                }
            }
        }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val now = SystemClock.uptimeMillis()
                    dragging = false
                    if (now - lastTap < 300) {
                        lastTap = 0
                        consumed = true
                        if (cfg.latch && active.containsKey(cfg.uid)) {
                            keyUp(cfg)
                            style(v, false)
                        }
                        showMenu(cfg)
                    } else {
                        lastTap = now
                        consumed = false
                        if (w != null) {
                            sx = e.rawX
                            sy = e.rawY
                            ox = w.x
                            oy = w.y
                        }
                        if (!editMode) {
                            pressDown(v, cfg)
                            if (store.autoRepeat && !cfg.latch && !cfg.tap && cfg.macro.isEmpty() &&
                                !KeyLayout.MODIFIERS.contains(cfg.code)
                            ) handler.postDelayed(rep, 400)
                        }
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (editMode && w != null && !consumed) {
                        val dx = (e.rawX - sx).toInt()
                        val dy = (e.rawY - sy).toInt()
                        if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                        if (dragging) {
                            w.x = ox + dx
                            w.y = oy + dy
                            wm.updateViewLayout(v, w)
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(rep)
                    if (!consumed) {
                        if (editMode) {
                            if (dragging && w != null) {
                                cfg.x = w.x
                                cfg.y = w.y
                                store.save()
                            }
                        } else if (!cfg.latch) {
                            keyUp(cfg)
                            style(v, false)
                        }
                    }
                }
            }
            true
        }
    }

    // ---------- menu ketuk 2x ----------
    private fun closeMenu() {
        removeWin(menu)
        menu = null
    }

    private fun showMenu(cfg: KeyCfg) {
        closeMenu()
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.background = bg(0xF2101010.toInt(), 12)
        box.setPadding(dpi(6), dpi(6), dpi(6), dpi(6))

        val head = TextView(this)
        head.text = "Tombol: " + labelOf(cfg)
        head.setTextColor(0xFF90CAF9.toInt())
        head.textSize = 13f
        head.setPadding(dpi(16), dpi(8), dpi(16), dpi(8))
        box.addView(head)

        fun item(t: String, f: () -> Unit) {
            val tv = TextView(this)
            tv.text = t
            tv.setTextColor(Color.WHITE)
            tv.textSize = 14f
            tv.setPadding(dpi(16), dpi(10), dpi(16), dpi(10))
            tv.setOnClickListener {
                closeMenu()
                f()
            }
            box.addView(tv)
        }

        item(if (cfg.free) "📌 Pindah ke Panel" else "🎯 Jadikan Mandiri") {
            cfg.free = !cfg.free
            if (cfg.free && cfg.x == 0 && cfg.y == 0) {
                cfg.x = lp.x + dpi(60)
                cfg.y = lp.y
            }
            commit()
        }
        if (cfg.macro.isEmpty()) {
            item(if (cfg.latch) "🔓 Kunci: ON (ketuk untuk matikan)" else "🔒 Kunci: OFF (ketuk untuk nyalakan)") {
                cfg.latch = !cfg.latch
                commit()
            }
            item(if (cfg.tap) "⌨ Ganti ke mode keyboard" else "👆 Mode ketuk titik layar") {
                if (cfg.tap) {
                    cfg.tap = false
                    commit()
                } else {
                    pickTarget(cfg)
                }
            }
        }
        if (cfg.free) {
            item("➕ Perbesar") {
                cfg.size = min(cfg.size + 8, 120)
                commit()
            }
            item("➖ Perkecil") {
                cfg.size = max(cfg.size - 8, 32)
                commit()
            }
        }
        item("🗑 Hapus") {
            store.profile().keys.remove(cfg)
            commit()
        }
        item("Tutup") {}

        val mp = wlp(WLP.WRAP_CONTENT, WLP.WRAP_CONTENT)
        mp.gravity = Gravity.CENTER
        wm.addView(box, mp)
        menu = box
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun pickTarget(cfg: KeyCfg) {
        val v = TextView(this)
        v.text = "Ketuk titik di layar yang mau ditekan oleh tombol ini"
        v.gravity = Gravity.CENTER
        v.setTextColor(Color.WHITE)
        v.textSize = 16f
        v.setBackgroundColor(0x88000000.toInt())
        v.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                cfg.tap = true
                cfg.tx = e.rawX.toInt()
                cfg.ty = e.rawY.toInt()
                removeWin(v)
                commit()
            }
            true
        }
        val p = wlp(WLP.MATCH_PARENT, WLP.MATCH_PARENT)
        p.flags = p.flags or WLP.FLAG_LAYOUT_IN_SCREEN or WLP.FLAG_LAYOUT_NO_LIMITS
        wm.addView(v, p)
    }

    // ---------- picker keyboard penuh + rekam makro ----------
    private fun saveMacro(buf: List<Int>) {
        val steps = mutableListOf<List<Int>>()
        val pend = mutableListOf<Int>()
        for (c in buf) {
            if (KeyLayout.MODIFIERS.contains(c)) {
                pend.add(c)
            } else {
                steps.add(pend + c)
                pend.clear()
            }
        }
        if (steps.isEmpty()) return
        val macro = steps.joinToString(";") { s -> s.joinToString("+") }
        val label = steps.joinToString(" ") { s -> s.joinToString("+") { KeyLayout.labelOf(it) } }.take(10)
        store.profile().keys.add(KeyCfg(code = -1, macro = macro, label = label))
        commit()
    }

    private fun openPicker() {
        if (picker != null) return
        var macroMode = false
        val buf = mutableListOf<Int>()
        val normalTitle = "Ketuk tombol untuk tambah / hapus"

        val title = TextView(this)
        title.text = normalTitle
        title.setTextColor(Color.WHITE)
        title.textSize = 12f
        title.maxLines = 2

        val saveBtn = pill("Simpan") {
            saveMacro(buf)
            buf.clear()
            title.text = "Makro tersimpan ✓ (rekam lagi atau Selesai)"
        }
        saveBtn.visibility = View.GONE
        val macroBtn = pill("Makro") {}
        macroBtn.setOnClickListener {
            macroMode = !macroMode
            buf.clear()
            macroBtn.text = if (macroMode) "Makro ✓" else "Makro"
            saveBtn.visibility = if (macroMode) View.VISIBLE else View.GONE
            title.text = if (macroMode) "Rekam makro: ketuk tombol berurutan" else normalTitle
        }
        val done = pill("Selesai") { closePicker() }

        fun isSel(code: Int): Boolean = store.profile().keys.any { it.code == code && it.macro.isEmpty() }

        val unit = dpi(34)
        val kb = LinearLayout(this)
        kb.orientation = LinearLayout.HORIZONTAL
        kb.setPadding(dpi(8), dpi(4), dpi(8), dpi(8))

        for ((i, rows) in KeyLayout.sections.withIndex()) {
            if (i > 0) kb.addView(View(this), LinearLayout.LayoutParams(dpi(14), 1))
            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            for (row in rows) {
                val r = LinearLayout(this)
                r.orientation = LinearLayout.HORIZONTAL
                for (k in row) {
                    val w = (k.w * unit).toInt()
                    if (k.code < 0) {
                        r.addView(View(this), LinearLayout.LayoutParams(w, dpi(40)))
                    } else {
                        val v = keyView(k.label, 11f)
                        style(v, isSel(k.code))
                        v.setOnClickListener {
                            if (macroMode) {
                                buf.add(k.code)
                                title.text = "Makro: " + buf.joinToString(" ") { c -> KeyLayout.labelOf(c) }
                            } else {
                                val ks = store.profile().keys
                                val removed = ks.removeAll { it.code == k.code && it.macro.isEmpty() }
                                if (!removed) {
                                    ks.add(KeyCfg(code = k.code, latch = KeyLayout.MODIFIERS.contains(k.code)))
                                }
                                style(v, isSel(k.code))
                                commit()
                            }
                        }
                        val kp = LinearLayout.LayoutParams(w - dpi(2), dpi(38))
                        kp.setMargins(dpi(1), dpi(1), dpi(1), dpi(1))
                        r.addView(v, kp)
                    }
                }
                col.addView(r)
            }
            kb.addView(col)
        }

        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        header.setPadding(dpi(12), dpi(8), dpi(12), dpi(4))
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(macroBtn)
        header.addView(saveBtn)
        header.addView(done)

        val scroll = HorizontalScrollView(this)
        scroll.addView(kb)

        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.background = bg(0xF2101010.toInt(), 0)
        box.addView(header)
        box.addView(scroll)

        val pp = wlp(WLP.MATCH_PARENT, WLP.WRAP_CONTENT)
        pp.gravity = Gravity.BOTTOM
        wm.addView(box, pp)
        picker = box
    }

    private fun closePicker() {
        removeWin(picker)
        picker = null
    }
}

package com.example.padkey

import android.os.IBinder
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.system.exitProcess

class KeyService : IKeyService.Stub() {
    private class P(val id: Int, val x: Float, val y: Float)

    private val ptrs = LinkedHashMap<Int, P>()
    private var downTime = 0L
    private var injector: ((InputEvent) -> Boolean)? = null
    private var initError = ""
    private var lastErr = ""
    private val fpsLock = Any()
    private var fpsPkg = ""
    private var fpsLayer = ""
    private var fpsResolvedAt = 0L
    private var fpsLastNewest = 0L

    init {
        setupInjector()
    }

    private fun errName(t: Throwable): String {
        val c = t.cause ?: t
        return c.javaClass.simpleName + ":" + (c.message ?: "")
    }

    private fun setupInjector() {
        val errs = StringBuilder()
        val intT = Int::class.javaPrimitiveType

        try {
            val c = Class.forName("android.hardware.input.InputManagerGlobal")
            val inst = c.getMethod("getInstance").invoke(null)
            val m = c.getMethod("injectInputEvent", InputEvent::class.java, intT)
            if (inst != null) injector = { ev -> m.invoke(inst, ev, 0) == true }
        } catch (t: Throwable) {
            errs.append("A:").append(errName(t)).append(' ')
        }

        if (injector == null) {
            try {
                val c = Class.forName("android.hardware.input.InputManager")
                val inst = c.getMethod("getInstance").invoke(null)
                val m = c.getMethod("injectInputEvent", InputEvent::class.java, intT)
                if (inst != null) injector = { ev -> m.invoke(inst, ev, 0) == true }
            } catch (t: Throwable) {
                errs.append("B:").append(errName(t)).append(' ')
            }
        }

        if (injector == null) {
            try {
                val sm = Class.forName("android.os.ServiceManager")
                val binder = sm.getMethod("getService", String::class.java).invoke(null, "input") as IBinder
                val stub = Class.forName("android.hardware.input.IInputManager\$Stub")
                val im = stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
                val m = Class.forName("android.hardware.input.IInputManager")
                    .getMethod("injectInputEvent", InputEvent::class.java, intT)
                if (im != null) injector = { ev -> m.invoke(im, ev, 0) == true }
            } catch (t: Throwable) {
                errs.append("C:").append(errName(t)).append(' ')
            }
        }
        initError = errs.toString()
    }

    private fun doInject(ev: InputEvent) {
        val f = injector ?: return
        try {
            f(ev)
        } catch (t: Throwable) {
            lastErr = errName(t)
        }
    }

    override fun destroy() {
        exitProcess(0)
    }

    override fun status(): String {
        if (injector == null) return "ERR: " + initError
        if (lastErr.isNotEmpty()) return "OK (inj: " + lastErr + ")"
        return "OK"
    }

    override fun key(action: Int, code: Int, meta: Int, source: Int) {
        val now = SystemClock.uptimeMillis()
        val ev = KeyEvent(now, now, action, code, 0, meta, -1, 0, 0, source)
        doInject(ev)
    }

    @Synchronized
    override fun touch(action: Int, key: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (action == 0) {
            if (ptrs.containsKey(key)) return
            val used = ptrs.values.map { it.id }.toSet()
            val id = (0..9).firstOrNull { it !in used } ?: return
            val first = ptrs.isEmpty()
            if (first) downTime = now
            ptrs[key] = P(id, x, y)
            val idx = ptrs.keys.indexOf(key)
            send(
                if (first) MotionEvent.ACTION_DOWN
                else MotionEvent.ACTION_POINTER_DOWN or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                now
            )
        } else {
            if (!ptrs.containsKey(key)) return
            val idx = ptrs.keys.indexOf(key)
            send(
                if (ptrs.size == 1) MotionEvent.ACTION_UP
                else MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                now
            )
            ptrs.remove(key)
        }
    }

    private fun send(act: Int, now: Long) {
        val n = ptrs.size
        val props = Array(n) { MotionEvent.PointerProperties() }
        val coords = Array(n) { MotionEvent.PointerCoords() }
        var i = 0
        for (p in ptrs.values) {
            props[i].id = p.id
            props[i].toolType = MotionEvent.TOOL_TYPE_FINGER
            coords[i].x = p.x
            coords[i].y = p.y
            coords[i].pressure = 1f
            coords[i].size = 1f
            i++
        }
        val ev = MotionEvent.obtain(
            downTime, now, act, n, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0
        )
        doInject(ev)
        ev.recycle()
    }

    // ---------------- FPS lewat SurfaceFlinger ----------------

    private fun run(vararg a: String): String {
        return try {
            val p = ProcessBuilder(*a).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor()
            out
        } catch (t: Throwable) {
            ""
        }
    }

    private fun foregroundPkg(): String {
        val out = run("sh", "-c", "dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'")
        val m = Regex("([A-Za-z][A-Za-z0-9_.]*)/[A-Za-z0-9_.\$]+").find(out)
        return m?.groupValues?.get(1) ?: ""
    }

    private fun layersFor(pkg: String): List<String> {
        val out = run("dumpsys", "SurfaceFlinger", "--list")
        return out.lines().map { it.trim() }.filter {
            it.isNotEmpty() && it.contains(pkg) &&
                !it.startsWith("Background for") && !it.startsWith("Bounds for") &&
                !it.contains("ActivityRecord") && !it.startsWith("WindowToken")
        }.distinct()
    }

    // hasil: Pair(timestamp frame terbaru, fps)
    private fun sample(layer: String): Pair<Long, Double>? {
        val out = run("dumpsys", "SurfaceFlinger", "--latency", layer)
        val lines = out.lines()
        if (lines.size < 3) return null
        val ts = ArrayList<Long>()
        for (i in 1 until lines.size) {
            val parts = lines[i].trim().split(Regex("\\s+"))
            if (parts.size >= 3) {
                val t = parts[1].toLongOrNull()
                if (t != null && t > 0L && t < Long.MAX_VALUE / 2) ts.add(t)
            }
        }
        if (ts.size < 2) return Pair(0L, 0.0)
        ts.sort()
        val newest = ts[ts.size - 1]
        val start = newest - 1_000_000_000L
        var n = 0
        var first = newest
        for (t in ts) {
            if (t > start) {
                n++
                if (t < first) first = t
            }
        }
        val span = newest - first
        val fps = if (n >= 2 && span > 0L) (n - 1) * 1e9 / span else n.toDouble()
        return Pair(newest, fps)
    }

    private fun resolveLayer() {
        fpsResolvedAt = SystemClock.uptimeMillis()
        val pkg = foregroundPkg()
        fpsPkg = pkg
        fpsLayer = ""
        fpsLastNewest = 0L
        if (pkg.isEmpty()) return
        var bestNewest = -1L
        var best = ""
        for (l in layersFor(pkg).take(6)) {
            val r = sample(l) ?: continue
            if (r.first > bestNewest) {
                bestNewest = r.first
                best = l
            }
        }
        fpsLayer = best
    }

    private fun computeFps(): String {
        try {
            val nowMs = SystemClock.uptimeMillis()
            if (fpsLayer.isEmpty() || nowMs - fpsResolvedAt > 5000L) resolveLayer()
            if (fpsLayer.isEmpty()) return "-1|" + fpsPkg
            val r = sample(fpsLayer)
            if (r == null) {
                fpsLayer = ""
                return "-1|" + fpsPkg
            }
            val fps = if (r.first == fpsLastNewest) 0.0 else r.second
            fpsLastNewest = r.first
            return fps.toInt().toString() + "|" + fpsPkg
        } catch (t: Throwable) {
            return "-1|err"
        }
    }

    override fun fpsInfo(): String {
        return synchronized(fpsLock) { computeFps() }
    }
}

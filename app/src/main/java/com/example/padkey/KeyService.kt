package com.example.padkey

import android.os.IBinder
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import java.lang.reflect.Method
import kotlin.system.exitProcess

class KeyService : IKeyService.Stub() {
    private class P(val id: Int, val x: Float, val y: Float)

    private val im: Any
    private val inject: Method
    private val ptrs = LinkedHashMap<Int, P>()
    private var downTime = 0L

    init {
        val sm = Class.forName("android.os.ServiceManager")
        val binder = sm.getMethod("getService", String::class.java).invoke(null, "input") as IBinder
        val stub = Class.forName("android.hardware.input.IInputManager\$Stub")
        im = stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
        inject = Class.forName("android.hardware.input.IInputManager")
            .getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
    }

    override fun destroy() { exitProcess(0) }

    override fun key(action: Int, code: Int, meta: Int, source: Int) {
        val now = SystemClock.uptimeMillis()
        val ev = KeyEvent(now, now, action, code, 0, meta, -1, 0, 0, source)
        try { inject.invoke(im, ev, 0) } catch (_: Throwable) {}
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
        try { inject.invoke(im, ev, 0) } catch (_: Throwable) {}
        ev.recycle()
    }
}

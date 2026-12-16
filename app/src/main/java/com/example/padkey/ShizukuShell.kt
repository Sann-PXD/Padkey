package com.example.padkey

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku

object ShizukuShell {
    @Volatile private var svc: IKeyService? = null
    @Volatile private var binding = false

    fun binderAlive(): Boolean = try { Shizuku.pingBinder() } catch (_: Throwable) { false }

    fun ready(): Boolean = binderAlive() &&
        try { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED } catch (_: Throwable) { false }

    fun connected(): Boolean = svc != null

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName?, b: IBinder?) {
            svc = if (b != null && b.pingBinder()) IKeyService.Stub.asInterface(b) else null
            binding = false
        }

        override fun onServiceDisconnected(n: ComponentName?) {
            svc = null
            binding = false
        }
    }

    fun connect(ctx: Context) {
        if (svc != null || binding || !ready()) return
        binding = true
        try {
            val args = Shizuku.UserServiceArgs(ComponentName(ctx.packageName, KeyService::class.java.name))
                .processNameSuffix("keys")
                .daemon(false)
                .version(2)
            Shizuku.bindUserService(args, conn)
        } catch (_: Throwable) {
            binding = false
        }
    }

    fun send(action: Int, code: Int, meta: Int, source: Int): Boolean {
        val s = svc ?: return false
        return try { s.key(action, code, meta, source); true } catch (_: Throwable) { false }
    }

    fun touch(action: Int, key: Int, x: Float, y: Float): Boolean {
        val s = svc ?: return false
        return try { s.touch(action, key, x, y); true } catch (_: Throwable) { false }
    }

    fun metaOf(held: Collection<Int>): Int {
        var m = 0
        for (c in held) m = m or when (c) {
            59 -> 0x1 or 0x40
            60 -> 0x1 or 0x80
            57 -> 0x2 or 0x10
            58 -> 0x2 or 0x20
            113 -> 0x1000 or 0x2000
            114 -> 0x1000 or 0x4000
            117 -> 0x10000 or 0x20000
            else -> 0
        }
        return m
    }
}

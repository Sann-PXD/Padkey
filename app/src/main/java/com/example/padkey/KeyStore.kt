package com.example.padkey

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

private val UID = AtomicInteger(1)

data class KeyCfg(
    var code: Int = 0,
    var macro: String = "",
    var label: String = "",
    var free: Boolean = false,
    var x: Int = 0,
    var y: Int = 0,
    var size: Int = 52,
    var latch: Boolean = false,
    var tap: Boolean = false,
    var tx: Int = 0,
    var ty: Int = 0
) {
    val uid: Int = UID.getAndIncrement()
}

class Profile(var name: String, val keys: MutableList<KeyCfg> = mutableListOf())

class KeyStore(private val ctx: Context) {
    companion object {
        val SOURCES = listOf(
            "Keyboard" to 0x101,
            "Dpad" to 0x201,
            "Layar sentuh" to 0x1002,
            "Tidak diketahui" to 0
        )
    }

    private val sp = ctx.getSharedPreferences("padkey2", Context.MODE_PRIVATE)
    var profiles = mutableListOf<Profile>()
    var cur = 0
    var opacity = 100
    var scale = 100
    var haptic = true
    var autoRepeat = false
    var sourceIdx = 0
    var hud = false
    var hudX = 0
    var pingHost = "1.1.1.1:443"

    init { reload() }

    fun profile(): Profile = profiles[cur.coerceIn(0, profiles.size - 1)]

    fun reload() {
        profiles = mutableListOf()
        val s = sp.getString("data", null)
        if (s != null) try {
            val o = JSONObject(s)
            cur = o.optInt("cur")
            opacity = o.optInt("opacity", 100)
            scale = o.optInt("scale", 100)
            haptic = o.optBoolean("haptic", true)
            autoRepeat = o.optBoolean("repeat", false)
            sourceIdx = o.optInt("src", 0)
            hud = o.optBoolean("hud", false)
            hudX = o.optInt("hudx", 0)
            pingHost = o.optString("ph", "1.1.1.1:443")
            val ps = o.getJSONArray("profiles")
            for (i in 0 until ps.length()) {
                val po = ps.getJSONObject(i)
                val p = Profile(po.getString("name"))
                val ks = po.getJSONArray("keys")
                for (j in 0 until ks.length()) {
                    val k = ks.getJSONObject(j)
                    p.keys.add(
                        KeyCfg(
                            k.optInt("c"), k.optString("m"), k.optString("l"), k.optBoolean("f"),
                            k.optInt("x"), k.optInt("y"), k.optInt("s", 52), k.optBoolean("L"),
                            k.optBoolean("t"), k.optInt("tx"), k.optInt("ty")
                        )
                    )
                }
                profiles.add(p)
            }
        } catch (_: Exception) {}
        if (profiles.isEmpty()) profiles.add(Profile("Default"))
        cur = cur.coerceIn(0, profiles.size - 1)
        sourceIdx = sourceIdx.coerceIn(0, SOURCES.size - 1)
        if (pingHost.isBlank()) pingHost = "1.1.1.1:443"
    }

    fun save() {
        val ps = JSONArray()
        for (p in profiles) {
            val ks = JSONArray()
            for (k in p.keys) {
                ks.put(
                    JSONObject().put("c", k.code).put("m", k.macro).put("l", k.label)
                        .put("f", k.free).put("x", k.x).put("y", k.y).put("s", k.size)
                        .put("L", k.latch).put("t", k.tap).put("tx", k.tx).put("ty", k.ty)
                )
            }
            ps.put(JSONObject().put("name", p.name).put("keys", ks))
        }
        val o = JSONObject().put("cur", cur).put("opacity", opacity).put("scale", scale)
            .put("haptic", haptic).put("repeat", autoRepeat).put("src", sourceIdx)
            .put("hud", hud).put("hudx", hudX).put("ph", pingHost)
            .put("profiles", ps)
        sp.edit().putString("data", o.toString()).apply()
    }
}

package com.liuxi.bionicclicker

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import java.security.SecureRandom

/**
 * 点击配置与点位的唯一入口，数据全部存在 Rust 内核里。
 *
 * Android 侧只负责：
 *  - 首次启动时把 v1.4 的散装 SharedPreferences 迁移成一条内核配置串；
 *  - 每次改动后把内核序列化结果写回一个 SharedPreferences 键，用于冷启动恢复。
 * 点击逻辑（模式、抖动、间隔、轮询、结束判定）不在 Kotlin 里再算一遍。
 */
object ClickConfig {

    const val STATUS_OK = 0
    const val STATUS_NEED_POINT = 1
    const val STATUS_FINISHED = 2

    private const val PREFS_NAME = "bionic_prefs"
    private const val KEY_BLOB = "core_v15"

    private var sp: SharedPreferences? = null
    private var handle = 0L
    private var loaded = false

    /** 主线程调用一次即可；同进程内 Activity 与 Service 共享同一个内核实例。 */
    fun init(context: Context) {
        if (loaded) return
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp = p
        System.loadLibrary("bionic_core")
        handle = nativeCreate()
        nativeLoad(handle, p.getString(KEY_BLOB, null) ?: migrate(p))
        p.edit().putString(KEY_BLOB, nativeSave(handle)).apply()
        loaded = true
    }

    fun isReady(): Boolean = loaded

    /** 单元测试专用：丢弃进程级单例，让下一个 init 重新加载内核配置。 */
    internal fun resetForTest() {
        loaded = false
        sp = null
        handle = 0L
    }

    fun coreVersion(): String = if (loaded) nativeVersion() else ""

    private fun persist() {
        val p = sp ?: return
        if (!loaded) return
        p.edit().putString(KEY_BLOB, nativeSave(handle)).apply()
    }

    // ---------- 配置读写 ----------

    fun getInt(key: String, def: Int): Int = if (!loaded) def else nativeGetInt(handle, key, def)

    fun setInt(key: String, value: Int) {
        if (!loaded) return
        nativeSetInt(handle, key, value)
        persist()
    }

    // ---------- 点位 ----------

    fun loadPoints(): MutableList<ClickPoint> {
        val list = mutableListOf<ClickPoint>()
        if (!loaded) return list
        val blob = nativePoints(handle)
        if (blob.isEmpty()) return list
        for (item in blob.split('|')) {
            val parts = item.split(',')
            if (parts.size < 3) continue
            val x = parts[0].trim().toIntOrNull() ?: continue
            val y = parts[1].trim().toIntOrNull() ?: continue
            list.add(ClickPoint(x, y, parts[2].trim() != "0"))
        }
        return list
    }

    fun savePoints(points: List<ClickPoint>) {
        if (!loaded) return
        nativeSetPoints(handle, points.joinToString("|") { "${it.x},${it.y},${if (it.enabled) 1 else 0}" })
        persist()
    }

    fun addPoint(x: Int, y: Int) {
        val list = loadPoints()
        list.add(ClickPoint(x, y))
        savePoints(list)
    }

    fun removeLastPoint() {
        val list = loadPoints()
        if (list.isNotEmpty()) {
            list.removeAt(list.size - 1)
            savePoints(list)
        }
    }

    fun removeAt(index: Int) {
        val list = loadPoints()
        if (index in list.indices) {
            list.removeAt(index)
            savePoints(list)
        }
    }

    fun toggleAt(index: Int) {
        val list = loadPoints()
        val p = list.getOrNull(index) ?: return
        p.enabled = !p.enabled
        savePoints(list)
    }

    // ---------- 任务 ----------

    /** 重置随机源与计数器；无可用点位时返回 false（与 Kotlin 版 startEngine 一致）。 */
    fun startTask(): Boolean {
        if (!loaded) return false
        val seed = SecureRandom()
        return nativeStartTask(handle, seed.nextLong(), seed.nextLong())
    }

    /**
     * 取下一步：out = [x, y, press, sleep, index, await]
     * 返回 STATUS_OK / STATUS_NEED_POINT / STATUS_FINISHED。
     */
    fun nextStep(out: DoubleArray): Int = if (!loaded) STATUS_FINISHED else nativeNextStep(handle, out)

    fun stopTask() {
        if (loaded) nativeStopTask(handle)
    }

    fun isRunning(): Boolean = loaded && nativeIsRunning(handle)

    fun clickCount(): Int = if (loaded) nativeClickCount(handle) else 0

    // ---------- 旧版本迁移 ----------

    private fun migrate(p: SharedPreferences): String {
        val sb = StringBuilder()
        sb.append("mode=").append(p.getInt("mode", 1)).append(';')
        sb.append("endMode=").append(p.getInt("endMode", 0)).append(';')
        sb.append("endCount=").append(p.getInt("endCount", 100)).append(';')
        sb.append("countdown=").append(p.getInt("countdown", 3)).append(';')
        sb.append("interval=").append(p.getInt("interval", 100)).append(';')
        sb.append("intervalScheme=").append(p.getInt("intervalScheme", 1)).append(';')
        sb.append("speedPct=").append(p.getInt("speedPct", 100)).append(';')
        sb.append("jitterRange=").append(p.getInt("jitterRange", 20)).append(';')
        val pts = StringBuilder()
        runCatching {
            val arr = JSONArray(p.getString("points", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (pts.isNotEmpty()) pts.append('|')
                pts.append(o.getInt("x")).append(',').append(o.getInt("y")).append(',')
                    .append(if (o.optBoolean("enabled", true)) 1 else 0)
            }
        }
        sb.append("points=").append(pts)
        return sb.toString()
    }
}

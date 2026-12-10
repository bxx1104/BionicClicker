package com.liuxi.bionicclicker

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** SharedPreferences 持久化：配置、点位、方案。 */
object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("bionic_prefs", Context.MODE_PRIVATE)

    fun getInt(c: Context, k: String, d: Int): Int = sp(c).getInt(k, d)
    fun setInt(c: Context, k: String, v: Int) = sp(c).edit().putInt(k, v).apply()
    fun getBool(c: Context, k: String, d: Boolean): Boolean = sp(c).getBoolean(k, d)
    fun setBool(c: Context, k: String, v: Boolean) = sp(c).edit().putBoolean(k, v).apply()
    fun getString(c: Context, k: String, d: String): String = sp(c).getString(k, d) ?: d
    fun setString(c: Context, k: String, v: String) = sp(c).edit().putString(k, v).apply()

    fun loadPoints(c: Context): MutableList<ClickPoint> {
        val list = mutableListOf<ClickPoint>()
        runCatching {
            val arr = JSONArray(getString(c, "points", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(ClickPoint(o.getInt("x"), o.getInt("y"), o.optBoolean("enabled", true)))
            }
        }
        return list
    }

    fun savePoints(c: Context, pts: List<ClickPoint>) {
        val arr = JSONArray()
        pts.forEach { p ->
            arr.put(JSONObject().put("x", p.x).put("y", p.y).put("enabled", p.enabled))
        }
        setString(c, "points", arr.toString())
    }

    fun loadSchemes(c: Context): MutableList<JSONObject> {
        val list = mutableListOf<JSONObject>()
        runCatching {
            val arr = JSONArray(getString(c, "schemes", "[]"))
            for (i in 0 until arr.length()) list.add(arr.getJSONObject(i))
        }
        return list
    }

    fun saveSchemes(c: Context, list: List<JSONObject>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        setString(c, "schemes", arr.toString())
    }
}
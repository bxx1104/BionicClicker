package com.liuxi.bionicclicker

import android.content.Context
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 可选运行日志：记录每次点击的时间戳/坐标/按压/间隔，用于验证随机分布。 */
class ClickLogger(context: Context, enabled: Boolean) {
    private var writer: BufferedWriter? = null
    var file: File? = null
        private set
    private var lines = 0

    init {
        if (enabled) {
            runCatching {
                val dir = File(context.getExternalFilesDir(null), "logs")
                dir.mkdirs()
                val ts = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val f = File(dir, "click-$ts.csv")
                writer = BufferedWriter(FileWriter(f)).apply {
                    write("index,timestamp_ms,x,y,press_ms,sleep_ms\n")
                }
                file = f
            }
        }
    }

    fun log(i: Int, x: Float, y: Float, press: Long, sleep: Long) {
        writer?.let {
            runCatching {
                it.write("$i,${System.currentTimeMillis()},$x,$y,$press,$sleep\n")
                if (++lines % 50 == 0) it.flush()
            }
        }
    }

    fun close() {
        runCatching {
            writer?.flush()
            writer?.close()
        }
        writer = null
    }
}
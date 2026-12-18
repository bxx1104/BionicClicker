package com.liuxi.bionicclicker

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Root 点击通道：持有一个常驻的 `su` shell（只弹一次授权），
 * 每次点击通过 `input tap` / `input swipe` 注入触摸事件，不依赖无障碍服务。
 *
 * 用哨兵行（echo __BIONIC_DONE_n__）判断命令何时执行完，便于上层补偿命令自身耗时。
 */
class RootShell private constructor(private val proc: Process) : ClickChannel {

    private val stdin: BufferedWriter = BufferedWriter(OutputStreamWriter(proc.outputStream))
    private val lines = LinkedBlockingQueue<String>()
    private val writeLock = Any()

    @Volatile
    private var alive = true
    private var seq = 0

    init {
        val reader = Thread {
            try {
                BufferedReader(InputStreamReader(proc.inputStream)).use { r ->
                    while (true) {
                        val line = r.readLine() ?: break
                        lines.put(line)
                    }
                }
            } catch (_: Exception) {
            } finally {
                alive = false
                lines.put(EOF)
            }
        }
        reader.isDaemon = true
        reader.start()
    }

    /** 发送一条命令并等待哨兵，返回该命令期间的全部输出；超时/断开返回 null。 */
    private fun exec(cmd: String, timeoutMs: Long): String? {
        if (!alive) return null
        val token = "__BIONIC_DONE_${++seq}__"
        synchronized(writeLock) {
            try {
                stdin.write(cmd)
                stdin.write("\n")
                stdin.write("echo $token\n")
                stdin.flush()
            } catch (_: Exception) {
                alive = false
                return null
            }
        }
        val out = StringBuilder()
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            val remainMs = (deadline - System.nanoTime()) / 1_000_000L
            if (remainMs <= 0) return null
            val line = try {
                lines.poll(remainMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            } ?: return null
            if (line == EOF) {
                alive = false
                return null
            }
            if (line == token) return out.toString()
            out.append(line).append('\n')
        }
    }

    override fun click(x: Float, y: Float, pressMs: Long): Boolean {
        val xi = x.roundToInt()
        val yi = y.roundToInt()
        // 短按用 tap；有按压时长时用原地 swipe 模拟按住 pressMs 再抬起
        val touch = if (pressMs >= 40L) {
            "input swipe $xi $yi $xi $yi $pressMs"
        } else {
            "input tap $xi $yi"
        }
        val out = exec("$touch || echo __BIONIC_FAIL__", 5000L) ?: return false
        return !out.contains("__BIONIC_FAIL__")
    }

    override fun close() {
        alive = false
        runCatching { stdin.close() }
        runCatching { proc.destroy() }
    }

    companion object {
        private const val EOF = "__BIONIC_EOF__"

        /**
         * 一次性检测 su 是否已授权。会触发 root 授权弹窗，阻塞，必须在后台线程调用。
         */
        fun checkRootSync(): Boolean {
            return try {
                val p = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
                val finished = p.waitFor(6, TimeUnit.SECONDS)
                if (!finished) {
                    p.destroy()
                    false
                } else {
                    val out = p.inputStream.bufferedReader().use { it.readText() }
                    out.contains("uid=0")
                }
            } catch (_: Exception) {
                false
            }
        }

        /**
         * 打开常驻 su shell 并握手（`id` 输出含 uid=0 才算成功）。
         * 首次可能等待用户在 root 授权弹窗点允许，最多等 20 秒；失败返回 null。
         */
        fun open(): RootShell? {
            var shell: RootShell? = null
            return try {
                val p = ProcessBuilder("su").redirectErrorStream(true).start()
                shell = RootShell(p)
                val out = shell.exec("id", 20_000L)
                if (out != null && out.contains("uid=0")) shell else {
                    shell.close()
                    null
                }
            } catch (_: Exception) {
                runCatching { shell?.close() }
                null
            }
        }
    }
}
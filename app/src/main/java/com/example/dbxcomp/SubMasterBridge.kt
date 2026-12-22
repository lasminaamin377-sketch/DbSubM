package com.example.dbxcomp

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder

object SubMasterBridge {
    private const val HELPER = "com.example.dbxcomp.SubMasterMain"
    private val main = Handler(Looper.getMainLooper())

    @Volatile var isRunning = false
        private set
    @Volatile var targetPackage: String = ""
    var onStatus: ((String) -> Unit)? = null
    private var proc: java.lang.Process? = null

    fun start(context: Context) {
        if (isRunning) return
        val pkgArg = targetPackage.ifEmpty { "-" }
        val cmd = "CLASSPATH='${context.packageCodePath}' exec app_process /system/bin $HELPER ${Process.myUid()} '$pkgArg'"
        val p = try {
            ProcessBuilder("su", "-c", cmd).start()
        } catch (e: Exception) {
            notifyStatus("Sub Master gagal (su tidak tersedia): ${e.message}")
            return
        }
        proc = p
        isRunning = true
        AudioEngine.nativeSetSubMasterActive(true)

        // Baca log status & error
        Thread {
            runCatching {
                p.errorStream.bufferedReader().forEachLine { line ->
                    Log.i("DbxComp", "SubMaster: $line")
                    if (line.startsWith("ERR:")) notifyStatus("Sub Master error: ${line.removePrefix("ERR:")}")
                    else if (line.startsWith("OK:")) notifyStatus(line.removePrefix("OK:"))
                }
            }
        }.also { it.isDaemon = true; it.start() }

        // Thread 1: Kirim audio Master -> Sub Master (stdin)
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val out = p.outputStream
            val floatBuf = FloatArray(1920)
            val byteBuf = ByteBuffer.allocate(floatBuf.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            try {
                while (isRunning) {
                    val n = AudioEngine.nativeReadSubMaster(floatBuf)
                    if (n > 0) {
                        byteBuf.clear()
                        for (i in 0 until n) {
                            val s = (floatBuf[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                            byteBuf.putShort(s)
                        }
                        out.write(byteBuf.array(), 0, n * 2)
                        out.flush()
                    } else Thread.sleep(5)
                }
            } catch (_: Exception) {
                if (isRunning) notifyStatus("Sub Master berhenti tak terduga")
            } finally { stop() }
        }, "dbx-submaster-out").also { it.start() }

        // Thread 2: Terima audio Aplikasi Siar -> Monitor Siar (stdout)
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val inp = p.inputStream
            val bytes = ByteArray(1920)
            val floats = FloatArray(960)
            try {
                while (isRunning) {
                    var off = 0
                    while (off < bytes.size) {
                        val n = inp.read(bytes, off, bytes.size - off)
                        if (n < 0) throw EOFException()
                        off += n
                    }
                    var j = 0
                    for (i in floats.indices) {
                        val s = (bytes[j + 1].toInt() shl 8) or (bytes[j].toInt() and 0xff)
                        floats[i] = s / 32768f
                        j += 2
                    }
                    AudioEngine.nativePushMonitorSiar(floats, floats.size)
                }
            } catch (_: Exception) {
            }
        }, "dbx-submaster-in").also { it.isDaemon = true; it.start() }
    }

    fun restartIfRunning(context: Context) {
        if (isRunning) { stop(); start(context) }
    }

    fun stop() {
        val was = isRunning
        isRunning = false
        AudioEngine.nativeSetSubMasterActive(false)
        runCatching { proc?.outputStream?.close() }
        runCatching { proc?.destroy() }
        proc = null
        Thread { runCatching { ProcessBuilder("su", "-c", "pkill -f $HELPER").start().waitFor() } }.also { it.isDaemon = true; it.start() }
        if (was) notifyStatus("Sub Master mati")
    }

    private fun notifyStatus(msg: String) = main.post { onStatus?.invoke(msg) }
}

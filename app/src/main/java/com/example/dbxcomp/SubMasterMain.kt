package com.example.dbxcomp

import android.content.Context
import android.os.Looper
import android.os.Process
import java.io.EOFException
import java.io.FileDescriptor
import java.io.FileInputStream
import kotlin.system.exitProcess

object SubMasterMain {
    private fun systemContext(): Context {
        val atClass = Class.forName("android.app.ActivityThread")
        val ctor = atClass.getDeclaredConstructor()
        ctor.isAccessible = true
        val at = ctor.newInstance()
        val cur = atClass.getDeclaredField("sCurrentActivityThread")
        cur.isAccessible = true
        if (cur.get(null) == null) cur.set(null, at)
        return atClass.getMethod("getSystemContext").invoke(at) as Context
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val appUid = args.getOrNull(0)?.toIntOrNull() ?: -1
        runCatching { Looper.prepareMainLooper() }
        val ctx = try { systemContext() } catch (e: Throwable) {
            System.err.println("ERR:systemContext gagal: $e"); exitProcess(2)
        }
        val sub = SubMaster(ctx)
        val uids = if (appUid > 0) intArrayOf(appUid, Process.myUid()) else intArrayOf(Process.myUid())
        try { sub.mulai(uids) } catch (e: Throwable) {
            System.err.println("ERR:${e.cause?.message ?: e.message}"); exitProcess(3)
        }
        System.err.println("OK:SubMaster aktif (UID ${Process.myUid()})")

        val inp = FileInputStream(FileDescriptor.`in`)
        val bytes = ByteArray(1920)
        val shorts = ShortArray(960)
        try {
            while (true) {
                var off = 0
                while (off < bytes.size) {
                    val n = inp.read(bytes, off, bytes.size - off)
                    if (n < 0) throw EOFException()
                    off += n
                }
                var j = 0
                for (i in shorts.indices) {
                    val s = (bytes[j + 1].toInt() shl 8) or (bytes[j].toInt() and 0xff)
                    shorts[i] = s.toShort()
                    j += 2
                }
                sub.tulis(shorts, shorts.size)
            }
        } catch (_: Throwable) {
        } finally { sub.berhenti() }
        exitProcess(0)
    }
}

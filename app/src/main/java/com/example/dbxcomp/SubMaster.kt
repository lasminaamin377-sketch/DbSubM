package com.example.dbxcomp

import android.content.Context
import android.media.*
import android.os.Build
import java.util.concurrent.*

class SubMaster(private val ctx: Context) {
    @Volatile var volume = 1f
    @Volatile private var hidup = false
    private var policy: Any? = null
    private var track: AudioTrack? = null
    private var monRec: AudioRecord? = null
    private var pekerja: Thread? = null
    private var monThread: Thread? = null
    private val antrean = ArrayBlockingQueue<ShortArray>(4)

    private val audio get() = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val ruleCls = Class.forName("android.media.audiopolicy.AudioMixingRule")
    private val ruleBld = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
    private val mixCls = Class.forName("android.media.audiopolicy.AudioMix")
    private val mixBld = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
    private val polCls = Class.forName("android.media.audiopolicy.AudioPolicy")
    private val polBld = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
    private val intT = Int::class.javaPrimitiveType!!

    fun mulai(uidKecuali: IntArray, targetUid: Int = -1, onMonitorPcm: ((ByteArray, Int) -> Unit)? = null) {
        if (hidup) return
        val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        val loop = mixCls.getField("ROUTE_FLAG_LOOP_BACK").getInt(null)
        val uidRule = ruleCls.getField("RULE_MATCH_UID").getInt(null)

        // 1. Mix A: Sub Master -> Mic Virtual (eksklusif targetUid bila dipilih)
        val rb = ruleBld.getConstructor().newInstance()
        val addRule = ruleBld.getMethod("addRule", AudioAttributes::class.java, intT)
        val setPreset = AudioAttributes.Builder::class.java.getMethod("setCapturePreset", intT)
        val capRule = ruleCls.getField("RULE_MATCH_ATTRIBUTE_CAPTURE_PRESET").getInt(null)
        for (p in intArrayOf(1, 6, 7)) runCatching {
            val b = AudioAttributes.Builder(); setPreset.invoke(b, p); addRule.invoke(rb, b.build(), capRule)
        }
        if (targetUid > 0) {
            ruleBld.getMethod("addMixRule", intT, Any::class.java).invoke(rb, uidRule, Integer.valueOf(targetUid))
        } else {
            val exclude = ruleBld.getMethod("excludeMixRule", intT, Any::class.java)
            for (u in uidKecuali) exclude.invoke(rb, uidRule, Integer.valueOf(u))
        }
        val mb = mixBld.getConstructor(ruleCls).newInstance(ruleBld.getMethod("build").invoke(rb))
        mixBld.getMethod("setFormat", AudioFormat::class.java).invoke(mb, fmt)
        mixBld.getMethod("setRouteFlags", intT).invoke(mb, loop)
        val mixIn = mixBld.getMethod("build").invoke(mb)

        val pb = polBld.getConstructor(Context::class.java).newInstance(ctx)
        polBld.getMethod("addMix", mixCls).invoke(pb, mixIn)

        // 2. Mix B (opsional): Cegat output audio khusus Aplikasi Siar -> Monitor Siar
        var mixMon: Any? = null
        if (targetUid > 0 && onMonitorPcm != null) {
            runCatching {
                val rb2 = ruleBld.getConstructor().newInstance()
                val usageRule = ruleCls.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null)
                for (u in intArrayOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_VOICE_COMMUNICATION, AudioAttributes.USAGE_GAME)) {
                    val attr = AudioAttributes.Builder().setUsage(u).build()
                    addRule.invoke(rb2, attr, usageRule)
                }
                ruleBld.getMethod("addMixRule", intT, Any::class.java).invoke(rb2, uidRule, Integer.valueOf(targetUid))
                val mb2 = mixBld.getConstructor(ruleCls).newInstance(ruleBld.getMethod("build").invoke(rb2))
                val outFmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
                mixBld.getMethod("setFormat", AudioFormat::class.java).invoke(mb2, outFmt)
                mixBld.getMethod("setRouteFlags", intT).invoke(mb2, loop)
                val m2 = mixBld.getMethod("build").invoke(mb2)
                polBld.getMethod("addMix", mixCls).invoke(pb, m2)
                mixMon = m2
            }
        }

        val pol = polBld.getMethod("build").invoke(pb)
        val rc = AudioManager::class.java.getMethod("registerAudioPolicy", polCls).invoke(audio, pol) as Int
        check(rc == 0) { "registerAudioPolicy gagal, kode $rc" }
        policy = pol

        try {
            val t = polCls.getMethod("createAudioTrackSource", mixCls).invoke(pol, mixIn) as? AudioTrack
                ?: error("createAudioTrackSource null")
            t.play(); track = t; hidup = true; antrean.clear()
            pekerja = Thread({
                while (hidup) {
                    val blok = antrean.poll(100, TimeUnit.MILLISECONDS) ?: continue
                    var off = 0
                    while (hidup && off < blok.size) {
                        val w = t.write(blok, off, blok.size - off, AudioTrack.WRITE_BLOCKING)
                        if (w < 0) hidup = false else off += w
                    }
                }
            }, "dbx-submaster").also { it.start() }

            if (mixMon != null && onMonitorPcm != null) {
                runCatching {
                    val rec = polCls.getMethod("createAudioRecordSink", mixCls).invoke(pol, mixMon) as? AudioRecord
                    if (rec != null) {
                        rec.startRecording(); monRec = rec
                        monThread = Thread({
                            val b = ByteArray(1920)
                            while (hidup) {
                                val r = rec.read(b, 0, b.size)
                                if (r > 0) onMonitorPcm(b, r) else if (r < 0) break
                            }
                        }, "dbx-mon-siar").also { it.isDaemon = true; it.start() }
                    }
                }
            }
        } catch (e: Throwable) { berhenti(); throw e }
    }

    fun tulis(master: ShortArray, n: Int = master.size) {
        if (!hidup) return
        val v = volume
        val salin = ShortArray(n) { (master[it] * v).toInt().coerceIn(-32768, 32767).toShort() }
        if (!antrean.offer(salin)) { antrean.poll(); antrean.offer(salin) }
    }

    fun berhenti() {
        hidup = false
        runCatching { track?.stop() }; runCatching { monRec?.stop() }
        runCatching { pekerja?.join(1000) }; runCatching { monThread?.join(500) }
        runCatching { track?.release() }; runCatching { monRec?.release() }
        track = null; monRec = null; pekerja = null; monThread = null
        policy?.let { runCatching { AudioManager::class.java.getMethod("unregisterAudioPolicy", polCls).invoke(audio, it) } }
        policy = null
    }
}

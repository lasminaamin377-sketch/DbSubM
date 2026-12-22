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
    private var pekerja: Thread? = null
    private val antrean = ArrayBlockingQueue<ShortArray>(4)

    private val audio get() = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val ruleCls = Class.forName("android.media.audiopolicy.AudioMixingRule")
    private val ruleBld = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
    private val mixCls = Class.forName("android.media.audiopolicy.AudioMix")
    private val mixBld = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
    private val polCls = Class.forName("android.media.audiopolicy.AudioPolicy")
    private val polBld = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
    private val intT = Int::class.javaPrimitiveType!!

    fun mulai(uidKecuali: IntArray) {
        if (hidup) return
        val rb = ruleBld.getConstructor().newInstance()
        val addRule = ruleBld.getMethod("addRule", AudioAttributes::class.java, intT)
        val setPreset = AudioAttributes.Builder::class.java.getMethod("setCapturePreset", intT)
        val capRule = ruleCls.getField("RULE_MATCH_ATTRIBUTE_CAPTURE_PRESET").getInt(null)
        val presets = if (Build.VERSION.SDK_INT >= 29) intArrayOf(0, 1, 5, 6, 7, 9, 10) else intArrayOf(1, 5, 6, 7, 9)
        var n = 0
        for (p in presets) runCatching {
            val b = AudioAttributes.Builder(); setPreset.invoke(b, p); addRule.invoke(rb, b.build(), capRule); n++
        }
        check(n > 0) { "tidak ada preset yang diterima" }
        val uidRule = ruleCls.getField("RULE_MATCH_UID").getInt(null)
        val exclude = ruleBld.getMethod("excludeMixRule", intT, Any::class.java)
        for (u in uidKecuali) exclude.invoke(rb, uidRule, Integer.valueOf(u))
        val rule = ruleBld.getMethod("build").invoke(rb)

        val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        val mb = mixBld.getConstructor(ruleCls).newInstance(rule)
        mixBld.getMethod("setFormat", AudioFormat::class.java).invoke(mb, fmt)
        mixBld.getMethod("setRouteFlags", intT).invoke(mb, mixCls.getField("ROUTE_FLAG_LOOP_BACK").getInt(null))
        val mix = mixBld.getMethod("build").invoke(mb)

        val pb = polBld.getConstructor(Context::class.java).newInstance(ctx)
        polBld.getMethod("addMix", mixCls).invoke(pb, mix)
        val pol = polBld.getMethod("build").invoke(pb)
        val rc = AudioManager::class.java.getMethod("registerAudioPolicy", polCls).invoke(audio, pol) as Int
        check(rc == 0) { "registerAudioPolicy gagal, kode $rc" }
        policy = pol

        try {
            val t = polCls.getMethod("createAudioTrackSource", mixCls).invoke(pol, mix) as? AudioTrack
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
        runCatching { track?.stop() }; runCatching { pekerja?.join(1000) }; runCatching { track?.release() }
        track = null; pekerja = null
        policy?.let { runCatching { AudioManager::class.java.getMethod("unregisterAudioPolicy", polCls).invoke(audio, it) } }
        policy = null
    }
}

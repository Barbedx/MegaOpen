package ua.megaopen.companion.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.io.File

/**
 * The microphone test (Service › Мікрофон і голос): what inputs Android lists, which one a
 * recording really takes, who else records, and the level / noise / spectrum of a few seconds.
 * Blocking calls: run them off the main thread. Reads the audio system only; changes nothing
 * but the app's own [AudioRecord] preferred device while a test runs.
 */
class MicDiag(private val ctx: Context) {
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /** One input device, as the report words it. */
    class Dev(val info: AudioDeviceInfo) {
        val id: Int get() = info.id
        val type: String get() = typeName(info.type)
        val line: String get() = buildString {
            append("#${info.id} $type")
            val name = info.productName?.toString().orEmpty()
            if (name.isNotEmpty()) append(" \"$name\"")
            if (Build.VERSION.SDK_INT >= 28 && info.address.isNotEmpty()) append(" addr=${info.address}")
            append(" ch=").append(info.channelCounts.joinToString("/").ifEmpty { "any" })
            append(" rates=").append(info.sampleRates.joinToString("/").ifEmpty { "any" })
        }
    }

    /** One test's outcome. [stats] null when nothing was recorded; [wav] the clip kept for playback. */
    class Run(
        val label: String,
        val source: String,
        val error: String = "",
        val rate: Int = 0,
        val firstBufferMs: Long = 0,
        val routed: String = "",
        val preferred: String = "",
        val preferredAccepted: Boolean? = null,
        val mics: List<String> = emptyList(),
        val recordings: List<String> = emptyList(),
        val stats: MicMath.Stats? = null,
        val wav: File? = null,
    ) {
        /** Report lines. */
        fun lines(): List<String> {
            val out = ArrayList<String>()
            out.add("$label: source=$source" + if (preferred.isNotEmpty()) ", preferred=$preferred (accepted=${preferredAccepted})" else "")
            if (error.isNotEmpty()) { out.add("  error: $error"); return out }
            out.add("  rate=$rate Hz, first buffer ${firstBufferMs} ms, routed=${routed.ifEmpty { "?" }}")
            if (mics.isNotEmpty()) out.add("  active mics: " + mics.joinToString("; "))
            out.add("  recordings now (${recordings.size}): " + recordings.joinToString("; ").ifEmpty { "-" })
            stats?.let {
                out.add("  " + it.line())
                out.add("  verdict: " + MicMath.verdicts(it).joinToString(", "))
            }
            wav?.let { out.add("  clip: ${it.absolutePath}") }
            return out
        }
    }

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** The input devices the system lists. */
    fun inputs(): List<Dev> = am.getDevices(AudioManager.GET_DEVICES_INPUTS).map { Dev(it) }

    /** Who records now (any app), one line each; the system hides the package name. */
    fun recordingsNow(): List<String> {
        if (Build.VERSION.SDK_INT < 24) return emptyList()
        return am.activeRecordingConfigurations.map { c ->
            buildString {
                append("src=").append(sourceName(c.clientAudioSource))
                c.audioDevice?.let { append(" dev=#").append(it.id).append(' ').append(typeName(it.type)) }
                append(" session=").append(c.clientAudioSessionId)
                if (Build.VERSION.SDK_INT >= 29 && c.isClientSilenced) append(" SILENCED")
            }
        }
    }

    /** The system's facts about the audio path, for the report's head. */
    @Suppress("DEPRECATION")
    fun facts(): List<String> {
        val out = ArrayList<String>()
        out.add("mode=${modeName(am.mode)} micMuted=${am.isMicrophoneMute} btSco=${am.isBluetoothScoOn} " +
            "scoAvailable=${am.isBluetoothScoAvailableOffCall} speaker=${am.isSpeakerphoneOn} wired=${am.isWiredHeadsetOn}")
        for (p in listOf("android.media.property.OUTPUT_SAMPLE_RATE", "android.media.property.OUTPUT_FRAMES_PER_BUFFER",
            "android.media.property.SUPPORT_AUDIO_SOURCE_UNPROCESSED", "android.media.property.SUPPORT_MIC_NEAR_ULTRASOUND"))
            out.add(p.substringAfterLast('.') + "=" + (am.getProperty(p) ?: "-"))
        val pm = ctx.packageManager
        out.add("hardware: microphone=${pm.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)} " +
            "pro=${pm.hasSystemFeature(PackageManager.FEATURE_AUDIO_PRO)} lowLatency=${pm.hasSystemFeature(PackageManager.FEATURE_AUDIO_LOW_LATENCY)}")
        return out
    }

    /**
     * Record [seconds] from [source] (a MediaRecorder.AudioSource), optionally asking for [prefer]
     * first. Keeps the PCM in [dir]/[name].wav when [dir] is given.
     */
    fun record(label: String, source: Int, seconds: Double, prefer: AudioDeviceInfo? = null, dir: File? = null, name: String = ""): Run {
        val src = sourceName(source)
        val pref = prefer?.let { "#${it.id} ${typeName(it.type)}" }.orEmpty()
        // The check itself, not hasPermission(): lint (MissingPermission) sees only a check in this function.
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            return Run(label, src, error = "RECORD_AUDIO not granted", preferred = pref)
        var rate = 16000
        var min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) { rate = 44100; min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) }
        if (min <= 0) return Run(label, src, error = "no buffer size for 16 k / 44.1 k mono ($min)", preferred = pref)
        val rec = try {
            AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 4)
        } catch (e: Exception) {
            return Run(label, src, error = "AudioRecord: ${e.javaClass.simpleName}: ${e.message}", preferred = pref)
        }
        try {
            if (rec.state != AudioRecord.STATE_INITIALIZED) return Run(label, src, error = "not initialized (state ${rec.state})", preferred = pref)
            val accepted = prefer?.let { if (Build.VERSION.SDK_INT >= 23) rec.setPreferredDevice(it) else null }
            val want = (rate * seconds).toInt()
            val pcm = ShortArray(want)
            val t0 = SystemClock.elapsedRealtime()
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING)
                return Run(label, src, error = "startRecording refused (state ${rec.recordingState})", rate = rate, preferred = pref, preferredAccepted = accepted)
            var got = 0; var first = -1L
            val buf = ShortArray(min)
            val limit = t0 + (seconds * 3000).toLong() + 2000
            var routed = ""; var mics = emptyList<String>(); var others = emptyList<String>()
            while (got < want && SystemClock.elapsedRealtime() < limit) {
                val n = rec.read(buf, 0, minOf(buf.size, want - got))
                if (n < 0) return Run(label, src, error = "read returned $n", rate = rate, preferred = pref, preferredAccepted = accepted)
                if (n > 0 && first < 0) {
                    first = SystemClock.elapsedRealtime() - t0
                    routed = routedText(rec)
                    mics = micsText(rec)
                    others = recordingsNow()
                }
                System.arraycopy(buf, 0, pcm, got, n); got += n
            }
            rec.stop()
            val clip = if (got == want) pcm else pcm.copyOf(got)
            val file = if (dir != null && got > 0) {
                dir.mkdirs()
                File(dir, "$name.wav").also { it.writeBytes(MicMath.wav(clip, rate)) }
            } else null
            return Run(label, src, rate = rate, firstBufferMs = maxOf(first, 0), routed = routed, preferred = pref,
                preferredAccepted = accepted, mics = mics, recordings = others,
                stats = MicMath.analyze(clip, rec.sampleRate.takeIf { it > 0 } ?: rate), wav = file,
                error = if (got < want) "only $got of $want samples in time" else "")
        } catch (e: Exception) {
            return Run(label, src, error = "${e.javaClass.simpleName}: ${e.message}", preferred = pref)
        } finally {
            rec.release()
        }
    }

    private fun routedText(rec: AudioRecord): String {
        if (Build.VERSION.SDK_INT < 23) return ""
        val d = rec.routedDevice ?: return "none"
        return "#${d.id} ${typeName(d.type)}"
    }

    private fun micsText(rec: AudioRecord): List<String> {
        if (Build.VERSION.SDK_INT < 28) return emptyList()
        return try {
            rec.activeMicrophones.map { m ->
                "${m.description} #${m.id} loc=${m.location} dir=${m.directionality} sens=${"%.1f".format(m.sensitivity)} dB pos=${m.position.x},${m.position.y},${m.position.z}"
            }
        } catch (e: Exception) { listOf("activeMicrophones: ${e.javaClass.simpleName}") }
    }

    /** Plays a recorded 16-bit mono WAV through the media stream; blocks until it ends. */
    fun play(wav: File) {
        val bytes = wav.readBytes()
        if (bytes.size <= 44) return
        val rate = java.nio.ByteBuffer.wrap(bytes, 24, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
        val data = bytes.size - 44
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(data).setTransferMode(AudioTrack.MODE_STATIC).build()
        try {
            track.write(bytes, 44, data)
            track.play()
            val ms = data * 1000L / (rate * 2)
            SystemClock.sleep(ms + 300)
            track.stop()
        } finally { track.release() }
    }

    companion object {
        /** The sources worth comparing, in the order the report lists them. */
        val SOURCES: List<Int> = buildList {
            add(MediaRecorder.AudioSource.MIC)
            add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            add(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            add(MediaRecorder.AudioSource.CAMCORDER)
            if (Build.VERSION.SDK_INT >= 24) add(MediaRecorder.AudioSource.UNPROCESSED)
        }

        fun sourceName(s: Int): String = when (s) {
            0 -> "DEFAULT"; 1 -> "MIC"; 2 -> "VOICE_UPLINK"; 3 -> "VOICE_DOWNLINK"; 4 -> "VOICE_CALL"
            5 -> "CAMCORDER"; 6 -> "VOICE_RECOGNITION"; 7 -> "VOICE_COMMUNICATION"; 8 -> "REMOTE_SUBMIX"
            9 -> "UNPROCESSED"; 10 -> "VOICE_PERFORMANCE"; 1999 -> "HOTWORD"; 1998 -> "RADIO_TUNER"
            else -> "src#$s"
        }

        fun modeName(m: Int): String = when (m) {
            AudioManager.MODE_NORMAL -> "NORMAL"; AudioManager.MODE_RINGTONE -> "RINGTONE"
            AudioManager.MODE_IN_CALL -> "IN_CALL"; AudioManager.MODE_IN_COMMUNICATION -> "IN_COMMUNICATION"
            else -> "mode#$m"
        }

        /** AudioDeviceInfo.TYPE_* by number, so the names do not depend on the API level. */
        fun typeName(t: Int): String = when (t) {
            1 -> "BUILTIN_EARPIECE"; 2 -> "BUILTIN_SPEAKER"; 3 -> "WIRED_HEADSET"; 4 -> "WIRED_HEADPHONES"
            5 -> "LINE_ANALOG"; 6 -> "LINE_DIGITAL"; 7 -> "BLUETOOTH_SCO"; 8 -> "BLUETOOTH_A2DP"
            9 -> "HDMI"; 10 -> "HDMI_ARC"; 11 -> "USB_DEVICE"; 12 -> "USB_ACCESSORY"; 13 -> "DOCK"
            14 -> "FM"; 15 -> "BUILTIN_MIC"; 16 -> "FM_TUNER"; 17 -> "TV_TUNER"; 18 -> "TELEPHONY"
            19 -> "AUX_LINE"; 20 -> "IP"; 21 -> "BUS"; 22 -> "USB_HEADSET"; 23 -> "HEARING_AID"
            24 -> "BUILTIN_SPEAKER_SAFE"; 25 -> "REMOTE_SUBMIX"; 26 -> "BLE_HEADSET"; 27 -> "BLE_SPEAKER"
            else -> "type#$t"
        }
    }
}

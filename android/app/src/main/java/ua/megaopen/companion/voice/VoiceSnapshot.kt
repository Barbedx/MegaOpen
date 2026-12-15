package ua.megaopen.companion.voice

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * One press, one report of what the head unit has for a voice assistant: Google services, the
 * voice-ish packages, the default assistant and recognizer in the settings, what answers
 * RecognizerIntent / SpeechRecognizer and in which languages, the text-to-speech engines and
 * their voices, the settings the head unit keeps for voice. Reads only; nothing is started
 * except a text-to-speech engine's own init and the language-details broadcast.
 */
class VoiceSnapshot(private val ctx: Context) {
    private val pm = ctx.packageManager

    /** The report's sections: title to lines. */
    suspend fun collect(): List<Pair<String, List<String>>> = withContext(Dispatchers.Default) {
        listOf(
            "Android" to android(),
            "Google" to google(),
            "Packages (voice, assistants, head unit)" to packages(),
            "Defaults in Settings" to defaults(),
            "Who answers" to answers(),
            "Recognition languages" to recognitionLanguages(),
            "Text to speech" to tts(),
            "Head unit's voice settings" to voiceSettings(),
        )
    }

    private fun android(): List<String> = listOf(
        "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), security patch ${if (Build.VERSION.SDK_INT >= 23) Build.VERSION.SECURITY_PATCH else "-"}",
        "${Build.MANUFACTURER} ${Build.MODEL} / ${Build.DEVICE} / ${Build.PRODUCT}, brand ${Build.BRAND}, hardware ${Build.HARDWARE}",
        "build ${Build.DISPLAY}",
        "fingerprint ${Build.FINGERPRINT}",
        "ABIs ${Build.SUPPORTED_ABIS.joinToString()}",
        "locale ${Locale.getDefault().toLanguageTag()}",
    )

    private fun google(): List<String> = listOf(
        "com.google.android.gms" to "Google Play services",
        "com.android.vending" to "Play Store",
        "com.google.android.googlequicksearchbox" to "Google app (assistant, voice search)",
        "com.google.android.tts" to "Google text-to-speech",
        "com.google.android.apps.googleassistant" to "Google Assistant app",
        "com.google.android.voicesearch" to "old voice search",
    ).map { (p, what) -> "${version(p)}  $what" }

    /** `name 1.2.3 (code) [system]` or `name: not installed`. */
    @Suppress("DEPRECATION")
    private fun version(pkg: String): String = try {
        val i = pm.getPackageInfo(pkg, 0)
        val code = if (Build.VERSION.SDK_INT >= 28) i.longVersionCode else i.versionCode.toLong()
        val sys = if (i.applicationInfo?.let { it.flags and ApplicationInfo.FLAG_SYSTEM != 0 } == true) " [system]" else ""
        val on = if (i.applicationInfo?.enabled == false) " [DISABLED]" else ""
        "$pkg ${i.versionName ?: "?"} ($code)$sys$on"
    } catch (e: PackageManager.NameNotFoundException) { "$pkg: not installed" }

    private fun packages(): List<String> {
        val apps = try { pm.getInstalledApplications(0) } catch (e: Exception) { return listOf("package list refused: ${e.javaClass.simpleName}") }
        val hits = apps.filter { matches(it.packageName) }.sortedBy { it.packageName }
        val out = ArrayList<String>()
        out.add("${apps.size} packages installed, ${hits.size} look voice-related" +
            if (apps.size < 40) " (few: the system may hide the rest from this app)" else "")
        for (a in hits.take(80)) out.add(version(a.packageName) + "  " + (pm.getApplicationLabel(a)))
        if (hits.size > 80) out.add("... and ${hits.size - 80} more")
        return out
    }

    private fun defaults(): List<String> {
        val out = ArrayList<String>()
        for (k in listOf("assistant", "voice_interaction_service", "voice_recognition_service", "default_input_method", "tts_default_synth", "tts_default_locale", "enabled_accessibility_services"))
            out.add("secure/$k = " + (try { Settings.Secure.getString(ctx.contentResolver, k) } catch (e: Exception) { "refused" } ?: "(not set)"))
        for (k in listOf("tts_default_rate", "tts_default_pitch"))
            out.add("secure/$k = " + (try { Settings.Secure.getString(ctx.contentResolver, k) } catch (e: Exception) { "refused" } ?: "(not set)"))
        return out
    }

    private fun answers(): List<String> {
        val out = ArrayList<String>()
        out.add("SpeechRecognizer.isRecognitionAvailable = ${SpeechRecognizer.isRecognitionAvailable(ctx)}")
        if (Build.VERSION.SDK_INT >= 31) out.add("isOnDeviceRecognitionAvailable = ${SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)}")
        for ((name, action) in listOf(
            "ACTION_RECOGNIZE_SPEECH" to RecognizerIntent.ACTION_RECOGNIZE_SPEECH,
            "ACTION_WEB_SEARCH" to RecognizerIntent.ACTION_WEB_SEARCH,
            "ACTION_ASSIST" to Intent.ACTION_ASSIST,
            "ACTION_VOICE_COMMAND" to Intent.ACTION_VOICE_COMMAND,
            "ACTION_SEARCH_LONG_PRESS" to Intent.ACTION_SEARCH_LONG_PRESS,
        )) {
            val r = pm.queryIntentActivities(Intent(action), 0)
            out.add("$name: " + if (r.isEmpty()) "nobody" else r.joinToString { it.activityInfo.packageName + "/" + it.activityInfo.name.substringAfterLast('.') })
        }
        for ((name, action) in listOf(
            "RecognitionService" to RecognitionService.SERVICE_INTERFACE,
            "VoiceInteractionService" to "android.service.voice.VoiceInteractionService",
            "TextToSpeech service" to "android.intent.action.TTS_SERVICE",
        )) {
            val r = pm.queryIntentServices(Intent(action), 0)
            out.add("$name: " + if (r.isEmpty()) "nobody" else r.joinToString { it.serviceInfo.packageName + "/" + it.serviceInfo.name.substringAfterLast('.') })
        }
        return out
    }

    /** The recognizer's languages, asked by the system's broadcast; a few seconds at most. */
    private suspend fun recognitionLanguages(): List<String> {
        val intent = RecognizerIntent.getVoiceDetailsIntent(ctx) ?: return listOf("no voice-details receiver (no voice search app to ask)")
        val done = CompletableDeferred<List<String>>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                val x = getResultExtras(false)
                val langs = x?.getStringArrayList(RecognizerIntent.EXTRA_SUPPORTED_LANGUAGES)
                val pref = x?.getString(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE)
                done.complete(
                    if (langs == null) listOf("answered without a language list (result $resultCode)")
                    else listOf("preferred: ${pref ?: "-"}", "${langs.size} languages",
                        "uk: ${langs.filter { it.startsWith("uk") }.ifEmpty { listOf("NO") }.joinToString()}",
                        "pl: ${langs.filter { it.startsWith("pl") }.ifEmpty { listOf("NO") }.joinToString()}",
                        "ru: ${langs.filter { it.startsWith("ru") }.ifEmpty { listOf("NO") }.joinToString()}",
                        "en: ${langs.filter { it.startsWith("en") }.take(4).ifEmpty { listOf("NO") }.joinToString()}",
                        "all: ${langs.joinToString()}"))
            }
        }
        return try {
            ctx.sendOrderedBroadcast(intent, null, receiver, Handler(Looper.getMainLooper()), Activity.RESULT_OK, null, null)
            withTimeoutOrNull(4000) { done.await() } ?: listOf("no answer in 4 s (the receiver is not there or not Google's)")
        } catch (e: Exception) { listOf("broadcast refused: ${e.javaClass.simpleName}: ${e.message}") }
    }

    private suspend fun tts(): List<String> = withContext(Dispatchers.Main) {
        val out = ArrayList<String>()
        val first = ttsOne(null)
        if (first == null) { out.add("the default engine did not start in 5 s (or there is none)"); return@withContext out }
        out.addAll(first.lines)
        for (e in first.engines.filter { it != first.engine }.take(6)) {
            out.add("-- engine $e")
            out.addAll(ttsOne(e)?.lines ?: listOf("did not start in 5 s"))
        }
        out
    }

    private class Tts(val engine: String, val engines: List<String>, val lines: List<String>)

    private suspend fun ttsOne(engine: String?): Tts? {
        val done = CompletableDeferred<Tts?>()
        var tts: TextToSpeech? = null
        tts = TextToSpeech(ctx, { status ->
            val t = tts
            if (t == null || status != TextToSpeech.SUCCESS) { done.complete(null); t?.shutdown() }
            else done.complete(try { read(t) } catch (e: Exception) { Tts("", emptyList(), listOf("read failed: ${e.javaClass.simpleName}")) }.also { t.shutdown() })
        }, engine)
        val r = withTimeoutOrNull(5000) { done.await() }
        if (r == null) tts?.shutdown()
        return r
    }

    private fun read(t: TextToSpeech): Tts {
        val lines = ArrayList<String>()
        val engines = t.engines.map { it.name }
        lines.add("default engine ${t.defaultEngine}; installed: " + t.engines.joinToString { "${it.name} (${it.label})" })
        val langs = listOf("uk-UA", "pl-PL", "ru-RU", "en-US", "en-GB")
        lines.add("languages: " + langs.joinToString { tag ->
            val l = Locale.forLanguageTag(tag)
            tag + "=" + when (t.isLanguageAvailable(l)) {
                TextToSpeech.LANG_AVAILABLE -> "lang"; TextToSpeech.LANG_COUNTRY_AVAILABLE -> "country"
                TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE -> "full"; TextToSpeech.LANG_MISSING_DATA -> "NO DATA"
                TextToSpeech.LANG_NOT_SUPPORTED -> "NO"; else -> "?"
            }
        })
        val voices = try { t.voices.orEmpty() } catch (e: Exception) { emptySet() }
        lines.add("${voices.size} voices")
        for (lang in listOf("uk", "pl")) {
            val v = voices.filter { it.locale.language == lang }
            lines.add("$lang voices (${v.size}): " + v.take(8).joinToString { "${it.name}${if (it.isNetworkConnectionRequired) " [net]" else ""} q${it.quality}" }.ifEmpty { "none" })
        }
        return Tts(t.defaultEngine ?: "", engines, lines)
    }

    /** Settings rows (system / secure / global) whose key or value speaks of voice, mic or assistants. */
    private fun voiceSettings(): List<String> {
        val out = ArrayList<String>()
        for ((table, uri) in listOf("system" to Settings.System.CONTENT_URI, "secure" to Settings.Secure.CONTENT_URI, "global" to Settings.Global.CONTENT_URI)) {
            try {
                ctx.contentResolver.query(uri, arrayOf("name", "value"), null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val k = c.getString(0) ?: continue
                        val v = c.getString(1) ?: ""
                        if (SETTING_WORDS.containsMatchIn(k.lowercase(Locale.ROOT)) || (v.length < 120 && VOICE_PKG.containsMatchIn(v.lowercase(Locale.ROOT))))
                            out.add("$table/$k = ${v.take(120)}")
                    }
                } ?: out.add("$table: no cursor")
            } catch (e: Exception) { out.add("$table: refused (${e.javaClass.simpleName})") }
        }
        if (out.isEmpty()) out.add("none found")
        // The head unit's own list of apps whose recording mutes the music, if this build ships it where an app may read.
        for (p in listOf("/odm/etc/voice_app.txt", "/system/etc/voice_app.txt", "/vendor/etc/voice_app.txt", "/oem/voice_app.txt")) {
            val f = java.io.File(p)
            if (f.canRead()) out.add("$p: " + f.readLines().take(60).joinToString(","))
        }
        return out
    }

    companion object {
        private val VOICE_PKG = Regex("txznet|\\.syu\\.|iflytek|alice|marus|electroscope|voiceassist|googlequicksearchbox|speech|ecar")
        private val SETTING_WORDS = Regex("voice|mic|assist|speech|txz|asr|record|siri|alice|marus|wake|audio_in|talk")

        /** A package name that looks voice-related, assistant-related or the head unit's own. */
        fun matches(pkg: String): Boolean = NAMES.containsMatchIn(pkg.lowercase(Locale.ROOT))

        private val NAMES = Regex(
            "voice|speech|assist|\\btts\\b|\\.tts|\\.asr|txznet|\\.syu\\.|iflytek|alice|marus|electroscope|yandex|ecar|" +
                "dudu|micphone|microphone|googlequicksearchbox|com\\.google\\.android\\.(gms|tts|apps\\.googleassistant)|com\\.android\\.vending|" +
                "recogn|baidu|tencent|atoto|carlink|zlink|carplay|android\\.auto|gearhead|btphone|bluetooth\\.(phone|hfp)|\\.audio\\b",
        )

    }
}

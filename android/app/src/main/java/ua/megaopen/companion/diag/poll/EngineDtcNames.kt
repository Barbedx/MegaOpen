package ua.megaopen.companion.diag.poll

import org.json.JSONObject

/**
 * The engine's fault texts (S3000, this car's 10088), `assets/diag/s3000_dtc.json` made by
 * `tools/gen_engine_dtc.ts` from pyren-web's database until RenScan gives car.json: the code as
 * `17 FF 00` gives it ("0235") -> "DF004 <text>". Pure: PollClientsTest.
 */
class EngineDtcNames(private val codes: Map<String, String>) {
    fun name(code: Int): String? = codes["%04X".format(code)]

    companion object {
        const val ASSET = "diag/s3000_dtc.json"

        /** The asset's text; anything unreadable: no names. */
        fun parse(text: String?): EngineDtcNames {
            val o = runCatching { JSONObject(text ?: return EngineDtcNames(emptyMap())).getJSONObject("codes") }.getOrNull()
                ?: return EngineDtcNames(emptyMap())
            return EngineDtcNames(o.keys().asSequence().associate { it.uppercase() to o.optString(it) })
        }
    }
}

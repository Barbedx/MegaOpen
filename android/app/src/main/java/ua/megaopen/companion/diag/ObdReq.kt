package ua.megaopen.companion.diag

/** A diagnostic request's bytes from its hex text ("21 C1"); null: empty, odd or not hex. */
object ObdReq {
    fun hexBytes(s: String): ByteArray? {
        val t = s.filter { !it.isWhitespace() }
        if (t.isEmpty() || t.length % 2 != 0 || !t.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) return null
        return ByteArray(t.length / 2) { t.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}

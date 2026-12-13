package app.sendfpl

/**
 * The route of [link]'s first `route=` query item, as a web form encodes it: a `+` is a space, and
 * `%XX` a byte of UTF-8. Both apps read a `sendfpl:` link here, so they agree on every form of it.
 */
internal fun linkRoute(link: String): String? {
    val query = link.substringBefore('#').substringAfter('?', "")
    val item = query.split('&').firstOrNull { it.startsWith("route=") } ?: return null
    return percentDecode(item.removePrefix("route=").replace('+', ' '))
}

/** [s] with each `%XX` read as the byte it escapes, as UTF-8. Any other `%` stays as it is. */
private fun percentDecode(s: String): String {
    // A character takes at most three bytes of UTF-8, and a surrogate pair, two characters, four.
    val bytes = ByteArray(s.length * 3)
    var n = 0
    var i = 0
    while (i < s.length) {
        val high = if (s[i] == '%' && i + 2 < s.length) s[i + 1].digitToIntOrNull(16) else null
        val low = if (high != null) s[i + 2].digitToIntOrNull(16) else null
        if (high != null && low != null) {
            bytes[n++] = (high * 16 + low).toByte()
            i += 3
            continue
        }
        val end = if (s[i].isHighSurrogate() && i + 1 < s.length) i + 2 else i + 1
        for (b in s.substring(i, end).encodeToByteArray()) bytes[n++] = b
        i = end
    }
    return bytes.decodeToString(0, n)
}

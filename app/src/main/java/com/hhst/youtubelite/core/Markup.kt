package com.hhst.youtubelite.core

/** Escaping for synthetic manifests and the cast player page. */
object Markup {
    fun xml(value: String): String =
        value.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")

    fun html(value: String): String = xml(value).replace("'", "&#39;")

    /** `<` is a JS Unicode escape because the call site embeds this in `<script>`: raw `</script>`/`<!--` would terminate the element. */
    fun jsString(value: String): String = buildString(value.length + 2) {
        append('"')
        for (c in value) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '<' -> append("\\u003C")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\u2028' -> append("\\u2028")
                '\u2029' -> append("\\u2029")
                else -> append(c)
            }
        }
        append('"')
    }
}

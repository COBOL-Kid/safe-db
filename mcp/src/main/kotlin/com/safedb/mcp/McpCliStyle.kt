package com.safedb.mcp

internal class CliStyle(val enabled: Boolean) {
    fun bold(text: String): String = wrap("1", text)

    fun dim(text: String): String = wrap("2", text)

    fun accent(text: String): String = wrap("36", text)

    fun success(text: String): String = wrap("32", text)

    fun warn(text: String): String = wrap("33", text)

    fun error(text: String): String = wrap("31", text)

    private fun wrap(code: String, text: String): String =
        if (enabled) "\u001B[${code}m$text\u001B[0m" else text
}

internal fun detectAnsiSupport(
    tty: Boolean,
    osName: String = System.getProperty("os.name").orEmpty(),
    env: Map<String, String> = System.getenv(),
): Boolean {
    if (!tty) return false
    if (!env["NO_COLOR"].isNullOrEmpty()) return false
    if (env["CLICOLOR"] == "0") return false
    val term = env["TERM"]
    if (term.equals("dumb", ignoreCase = true)) return false
    val forceColor = env["FORCE_COLOR"]?.trim()
    if (!forceColor.isNullOrEmpty()) {
        return forceColor != "0" && !forceColor.equals("false", ignoreCase = true)
    }
    if (osName.startsWith("Windows", ignoreCase = true)) {
        return !env["WT_SESSION"].isNullOrEmpty() ||
            !term.isNullOrEmpty() ||
            !env["TERM_PROGRAM"].isNullOrEmpty() ||
            !env["ANSICON"].isNullOrEmpty() ||
            env["ConEmuANSI"].equals("ON", ignoreCase = true)
    }
    return true
}

package com.safedb.mcp

internal data class MenuOption<T>(
    val value: T,
    val aliases: Set<String> = emptySet(),
)

internal class Prompter(
    val io: CliIo,
    val style: CliStyle = CliStyle(io.supportsColor),
) {
    fun say(line: String = "") = io.print(line)

    fun warn(text: String) = io.print(style.warn(text))

    fun error(text: String) = io.print(style.error(text))

    fun section(title: String, hint: String? = null) {
        say("")
        say(if (hint == null) style.bold(title) else style.bold(title) + style.dim(" ($hint)"))
    }

    fun readLine(prompt: String): String =
        io.readLine(prompt)
            ?: run {
                io.print("")
                throw SetupCanceledException()
            }

    fun readSecret(prompt: String): String =
        io.readPassword(prompt)
            ?: run {
                io.print("")
                throw SetupCanceledException()
            }

    fun <T : Any> ask(prompt: String, parse: (String) -> Result<T>): T {
        while (true) {
            val result = parse(readLine(prompt))
            result.getOrNull()?.let {
                return it
            }
            val failure = result.exceptionOrNull()!!
            error(failure.message ?: failure.toString())
        }
    }

    fun askString(
        label: String,
        default: String? = null,
        requiredMessage: String = "$label is required.",
        validate: (String) -> String? = { null },
    ): String {
        val prompt = if (default != null) "$label [$default]: " else "$label: "
        return ask(prompt) { raw ->
            val candidate = raw.trim().ifEmpty { default.orEmpty() }
            val failure = if (candidate.isEmpty()) requiredMessage else validate(candidate)
            if (failure != null) {
                Result.failure(IllegalArgumentException(failure))
            } else {
                Result.success(candidate)
            }
        }
    }

    fun <T> menu(
        prompt: String,
        options: List<MenuOption<T>>,
        default: T? = null,
        invalidMessage: String,
        parseExtra: ((String) -> T?)? = null,
    ): T {
        while (true) {
            val raw = readLine(prompt).trim()
            if (raw.isEmpty() && default != null) return default
            raw.toIntOrNull()?.let { index ->
                if (index in 1..options.size) return options[index - 1].value
            }
            options
                .firstOrNull { option -> option.aliases.any { it.equals(raw, ignoreCase = true) } }
                ?.let {
                    return it.value
                }
            parseExtra?.invoke(raw)?.let {
                return it
            }
            warn(invalidMessage)
        }
    }
}

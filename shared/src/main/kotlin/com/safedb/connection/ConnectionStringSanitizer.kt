package com.safedb.connection

import com.safedb.model.isSensitiveDriverPropertyName
import java.util.regex.Pattern

private val BEST_EFFORT_KV_PASSWORD_PREFIX_REGEX =
    Regex("""(?i)(?:^|[;:])\s*(?:password|pwd)\s*=""")

private val BEST_EFFORT_URI_QUERY_PASSWORD_PREFIX_REGEX =
    Regex("""(?i)[?&]\s*(?:password|pwd)\s*=""")

private fun scrubBestEffortDelimitedPasswords(
    input: String,
    prefixRegex: Regex,
    stopChars: String,
): String {
    var match = prefixRegex.find(input, 0) ?: return input
    val out = StringBuilder(input.length)
    var pos = 0
    while (true) {
        val valueStart = match.range.last + 1
        out.append(input, pos, valueStart)
        var i = valueStart
        while (i < input.length && input[i].isWhitespace()) {
            i += 1
        }
        if (i < input.length) {
            val close =
                when (input[i]) {
                    '{' -> '}'
                    '"' -> '"'
                    '\'' -> '\''
                    else -> '\u0000'
                }
            if (close != '\u0000') {
                i += 1
                while (i < input.length) {
                    if (input[i] == close) {
                        if (i + 1 < input.length && input[i + 1] == close) {
                            i += 2
                        } else {
                            i += 1
                            break
                        }
                    } else {
                        i += 1
                    }
                }
            }
        }
        while (i < input.length && input[i] !in stopChars) {
            i += 1
        }
        pos = i
        match = prefixRegex.find(input, pos) ?: break
    }
    out.append(input, pos, input.length)
    return out.toString()
}

private val ORACLE_TNS_PREFIX_PATTERN =
    Pattern.compile("""\(\s*description\s*=""", Pattern.CASE_INSENSITIVE)
private val ORACLE_NESTED_TNS_PREFIX_PATTERN =
    Pattern.compile(
        """\(\s*description\s*=\s*\(\s*[a-z_][a-z0-9_]*\s*=""",
        Pattern.CASE_INSENSITIVE,
    )
private const val ORACLE_PROTOCOL_PREFIX_PATTERN = """(?:tcps?:)?(?://)?"""
private const val ORACLE_HOST_PATTERN =
    """(?:\[[0-9a-fA-F:.]+(?:%25[a-zA-Z0-9._-]+)?]|[^/?#@\s:]+)"""
private const val ORACLE_HOST_WITH_PORT_PATTERN =
    """$ORACLE_PROTOCOL_PREFIX_PATTERN$ORACLE_HOST_PATTERN:\d{1,5}"""
private const val ORACLE_HOST_OPT_PORT_PATTERN =
    """$ORACLE_PROTOCOL_PREFIX_PATTERN$ORACLE_HOST_PATTERN(?::\d{1,5})?"""
private const val ORACLE_PATH_PATTERN = """/+[^/?#@\s][^?#@\s]*"""
private const val ORACLE_STRICT_QUERY_PATTERN = """(?:\?[^@#\s]*)?"""
private const val ORACLE_AT_QUERY_PATTERN = """(?:\?(?:[^@#\s]*|[^/?#@&=\s]+=[^#\s]*))?"""
private const val ORACLE_STRICT_FRAGMENT_PATTERN = """(?:#[^@#\s]*)?"""
private const val ORACLE_RELAXED_FRAGMENT_PATTERN = """(?:#[^#\s]*)?"""

private fun oracleEasyConnectPattern(
    hostPattern: String,
    queryPattern: String,
    fragmentPattern: String,
): Pattern =
    Pattern.compile(
        """$hostPattern$ORACLE_PATH_PATTERN$queryPattern$fragmentPattern""",
        Pattern.CASE_INSENSITIVE,
    )

private fun oracleSidPattern(queryPattern: String, fragmentPattern: String): Pattern =
    Pattern.compile(
        """$ORACLE_HOST_WITH_PORT_PATTERN:[^/?#@\s:]+$queryPattern$fragmentPattern""",
        Pattern.CASE_INSENSITIVE,
    )

private val ORACLE_EASY_CONNECT_STRICT_PATTERN =
    oracleEasyConnectPattern(
        ORACLE_HOST_OPT_PORT_PATTERN,
        ORACLE_STRICT_QUERY_PATTERN,
        ORACLE_STRICT_FRAGMENT_PATTERN,
    )
private val ORACLE_EASY_CONNECT_WITH_PORT_STRICT_PATTERN =
    oracleEasyConnectPattern(
        ORACLE_HOST_WITH_PORT_PATTERN,
        ORACLE_STRICT_QUERY_PATTERN,
        ORACLE_STRICT_FRAGMENT_PATTERN,
    )
private val ORACLE_EASY_CONNECT_AT_QUERY_PATTERN =
    oracleEasyConnectPattern(
        ORACLE_HOST_OPT_PORT_PATTERN,
        ORACLE_AT_QUERY_PATTERN,
        ORACLE_STRICT_FRAGMENT_PATTERN,
    )
private val ORACLE_EASY_CONNECT_WITH_PORT_AT_QUERY_PATTERN =
    oracleEasyConnectPattern(
        ORACLE_HOST_WITH_PORT_PATTERN,
        ORACLE_AT_QUERY_PATTERN,
        ORACLE_STRICT_FRAGMENT_PATTERN,
    )
private val ORACLE_EASY_CONNECT_STRICT_QUERY_RELAXED_FRAG_PATTERN =
    oracleEasyConnectPattern(
        ORACLE_HOST_OPT_PORT_PATTERN,
        ORACLE_STRICT_QUERY_PATTERN,
        ORACLE_RELAXED_FRAGMENT_PATTERN,
    )
private val ORACLE_EASY_CONNECT_WITH_PORT_STRICT_QUERY_RELAXED_FRAG_PATTERN =
    oracleEasyConnectPattern(
        ORACLE_HOST_WITH_PORT_PATTERN,
        ORACLE_STRICT_QUERY_PATTERN,
        ORACLE_RELAXED_FRAGMENT_PATTERN,
    )
private val ORACLE_EASY_CONNECT_RELAXED_PATTERN =
    oracleEasyConnectPattern(
        ORACLE_HOST_OPT_PORT_PATTERN,
        ORACLE_AT_QUERY_PATTERN,
        ORACLE_RELAXED_FRAGMENT_PATTERN,
    )
private val ORACLE_EASY_CONNECT_WITH_PORT_RELAXED_PATTERN =
    oracleEasyConnectPattern(
        ORACLE_HOST_WITH_PORT_PATTERN,
        ORACLE_AT_QUERY_PATTERN,
        ORACLE_RELAXED_FRAGMENT_PATTERN,
    )
private val ORACLE_SID_STRICT_PATTERN =
    oracleSidPattern(ORACLE_STRICT_QUERY_PATTERN, ORACLE_STRICT_FRAGMENT_PATTERN)
private val ORACLE_SID_AT_QUERY_PATTERN =
    oracleSidPattern(ORACLE_AT_QUERY_PATTERN, ORACLE_STRICT_FRAGMENT_PATTERN)
private val ORACLE_SID_STRICT_QUERY_RELAXED_FRAG_PATTERN =
    oracleSidPattern(ORACLE_STRICT_QUERY_PATTERN, ORACLE_RELAXED_FRAGMENT_PATTERN)
private val ORACLE_SID_RELAXED_PATTERN =
    oracleSidPattern(ORACLE_AT_QUERY_PATTERN, ORACLE_RELAXED_FRAGMENT_PATTERN)

private val ORACLE_THIN_PREFIX_REGEX = Regex("^jdbc:oracle:thin:", RegexOption.IGNORE_CASE)
private val PREFIXLESS_TCPS_NO_SLASH_REGEX = Regex("^tcps?:(?!//)", RegexOption.IGNORE_CASE)
private val QUERY_OR_FRAGMENT_CHARS = charArrayOf('?', '#')
private val ORACLE_AUTHORITY_END_CHARS = charArrayOf('/', '?', '#')

// A balanced parenthesized block ending at the final `')'` can start at most once: walking
// backwards from `trimmed.lastIndex`, the first index where depth returns to 0 is the unique
// candidate opening `'('`. This guarantees O(N) time even on thousands of unclosed
// `@(description=`. When the block spans an `@` (`atIndex < lastAtIndex`), require nested TNS
// clause structure `(\s*description\s*=\s*(` so unbalanced password text cannot cross `@` into
// a valid Easy Connect URL ending in `)`.
private fun findUniqueBalancedOracleTnsAtIndex(trimmed: String, lastAtIndex: Int): Int {
    if (trimmed.length <= 2 || trimmed.last() != ')') return -1
    var depth = 0
    for (index in trimmed.lastIndex downTo 1) {
        when (trimmed[index]) {
            ')' -> depth += 1
            '(' -> {
                depth -= 1
                if (depth == 0) {
                    val atIndex = index - 1
                    if (atIndex <= 0 || trimmed[atIndex] != '@') return -1
                    val prefixPattern =
                        if (atIndex == lastAtIndex) {
                            ORACLE_TNS_PREFIX_PATTERN
                        } else {
                            ORACLE_NESTED_TNS_PREFIX_PATTERN
                        }
                    return if (
                        prefixPattern.matcher(trimmed).region(index, trimmed.length).lookingAt()
                    ) {
                        atIndex
                    } else {
                        -1
                    }
                }
            }
        }
    }
    return -1
}

private fun startsWithExplicitEasyConnectMarker(rest: String, atIndex: Int): Boolean {
    val start = atIndex + 1
    return rest.startsWith("//", startIndex = start) ||
        rest.startsWith("tcps:", startIndex = start, ignoreCase = true) ||
        rest.startsWith("tcp:", startIndex = start, ignoreCase = true)
}

private fun matchesRegion(pattern: Pattern, input: String, start: Int): Boolean =
    pattern.matcher(input).region(start, input.length).matches()

private fun collectCandidateAtIndicesDesc(
    rest: String,
    minExclusive: Int,
    maxInclusive: Int = rest.length - 2,
): IntArray {
    val start = minOf(maxInclusive, rest.length - 2)
    val end = maxOf(1, minExclusive + 1)
    if (start < end) return intArrayOf()
    val result = mutableListOf<Int>()
    for (index in start downTo end) {
        if (rest[index] != '@') continue
        val next = rest[index + 1]
        if (next == '@' || next == '?' || next == '#' || next.isWhitespace()) continue
        result.add(index)
    }
    return result.toIntArray()
}

private enum class MarkerRequirement {
    ExplicitOnly,
    MarkerlessOnly,
    Any,
}

private data class OracleTargetRule(
    val pattern: Pattern,
    val markerRequirement: MarkerRequirement = MarkerRequirement.Any,
)

private val ORACLE_AT_QUERY_RULES =
    listOf(
        OracleTargetRule(ORACLE_EASY_CONNECT_AT_QUERY_PATTERN, MarkerRequirement.ExplicitOnly),
        OracleTargetRule(
            ORACLE_EASY_CONNECT_WITH_PORT_AT_QUERY_PATTERN,
            MarkerRequirement.MarkerlessOnly,
        ),
        OracleTargetRule(ORACLE_SID_AT_QUERY_PATTERN),
    )

private val ORACLE_STRICT_QUERY_RELAXED_FRAGMENT_RULES =
    listOf(
        OracleTargetRule(
            ORACLE_EASY_CONNECT_STRICT_QUERY_RELAXED_FRAG_PATTERN,
            MarkerRequirement.ExplicitOnly,
        ),
        OracleTargetRule(
            ORACLE_EASY_CONNECT_WITH_PORT_STRICT_QUERY_RELAXED_FRAG_PATTERN,
            MarkerRequirement.MarkerlessOnly,
        ),
        OracleTargetRule(ORACLE_SID_STRICT_QUERY_RELAXED_FRAG_PATTERN),
    )

private val ORACLE_AT_QUERY_RELAXED_FRAGMENT_RULES =
    listOf(
        OracleTargetRule(ORACLE_EASY_CONNECT_RELAXED_PATTERN, MarkerRequirement.ExplicitOnly),
        OracleTargetRule(
            ORACLE_EASY_CONNECT_WITH_PORT_RELAXED_PATTERN,
            MarkerRequirement.MarkerlessOnly,
        ),
        OracleTargetRule(ORACLE_SID_RELAXED_PATTERN),
    )

private val ORACLE_PORTLESS_AT_QUERY_RULES =
    listOf(OracleTargetRule(ORACLE_EASY_CONNECT_AT_QUERY_PATTERN))

private val ORACLE_PORTLESS_RELAXED_RULES =
    listOf(OracleTargetRule(ORACLE_EASY_CONNECT_RELAXED_PATTERN))

private fun findLastMatchingAt(
    rest: String,
    candidatesDesc: IntArray,
    rules: List<OracleTargetRule>,
): Int {
    if (candidatesDesc.isEmpty()) return -1
    val matchers = rules.map { it.pattern.matcher(rest) }
    for (atIndex in candidatesDesc) {
        val explicitMarker = startsWithExplicitEasyConnectMarker(rest, atIndex)
        for (i in rules.indices) {
            val allowed =
                when (rules[i].markerRequirement) {
                    MarkerRequirement.ExplicitOnly -> explicitMarker
                    MarkerRequirement.MarkerlessOnly -> !explicitMarker
                    MarkerRequirement.Any -> true
                }
            if (!allowed) continue
            if (matchers[i].region(atIndex + 1, rest.length).matches()) return atIndex
        }
    }
    return -1
}

internal fun hasPrefixlessTcpsCredentials(rest: String): Boolean {
    if (!PREFIXLESS_TCPS_NO_SLASH_REGEX.containsMatchIn(rest)) return false
    val firstAt = rest.indexOf('@')
    if (firstAt < 0) return false
    val firstDelim = rest.indexOfAny(QUERY_OR_FRAGMENT_CHARS)
    if (firstDelim !in 0..firstAt) return true
    val trimmed = rest.trimEnd()
    if (!matchesRegion(ORACLE_EASY_CONNECT_RELAXED_PATTERN, trimmed, 0)) return true
    return findPrefixedOracleAuthSeparator(trimmed, includePortlessAndFallback = false) > 0
}

private fun scrubLeadingAtSlashAuthority(prefix: String, rest: String): String {
    val authorityStart = 3
    val authorityEnd =
        rest.indexOfAny(ORACLE_AUTHORITY_END_CHARS, authorityStart).let {
            if (it < 0) rest.length else it
        }
    val authority = rest.substring(authorityStart, authorityEnd)
    val atIndex = authority.lastIndexOf('@')
    if (atIndex < 0) return prefix + rest
    val colonIndex = authority.substring(0, atIndex).indexOf(':')
    if (colonIndex < 0) return prefix + rest
    return prefix + rest.removeRange(authorityStart + colonIndex, authorityStart + atIndex)
}

private fun scrubBestEffortOracleAuth(raw: String): String {
    val prefix = ORACLE_THIN_PREFIX_REGEX.find(raw)?.value.orEmpty()
    val rest = raw.substring(prefix.length)
    if (rest.startsWith("@")) {
        return if (rest.startsWith("@//")) scrubLeadingAtSlashAuthority(prefix, rest) else raw
    }
    val isPrefixlessTcpsWithAt = prefix.isEmpty() && hasPrefixlessTcpsCredentials(rest)
    val atIndex =
        findOracleAuthSeparator(
            rest,
            hasOraclePrefix = prefix.isNotEmpty() || isPrefixlessTcpsWithAt,
        )
    if (atIndex <= 0) {
        if (prefix.isNotEmpty() && atIndex < 0) {
            val slashIndex = rest.indexOf('/')
            if (slashIndex >= 0) return prefix + rest.substring(0, slashIndex)
        }
        return raw
    }
    val auth = rest.substring(0, atIndex)
    if (
        prefix.isEmpty() &&
            !isPrefixlessTcpsWithAt &&
            auth.any { it == ';' || it == '=' || it.isWhitespace() }
    ) {
        return raw
    }
    val slashIndex = auth.indexOf('/')
    val passwordSepIndex =
        if (isPrefixlessTcpsWithAt) {
            val passwordColon = auth.indexOf(':', auth.indexOf(':') + 1)
            when {
                slashIndex < 0 -> passwordColon
                passwordColon < 0 -> slashIndex
                else -> minOf(slashIndex, passwordColon)
            }
        } else {
            slashIndex
        }
    if (passwordSepIndex < 0) return raw
    return prefix + auth.substring(0, passwordSepIndex) + rest.substring(atIndex)
}

private fun findPrefixedOracleAuthSeparator(
    rest: String,
    includePortlessAndFallback: Boolean,
): Int {
    val trimmed = rest.trimEnd()
    val lastAtIndex = trimmed.lastIndexOf('@')
    if (lastAtIndex <= 0) return -1

    // Tier 1a: Balanced TNS block with no embedded `@` (`tnsAtIndex == lastAtIndex`) is
    // unambiguous and returns immediately. If a balanced TNS block spans an `@`, it requires
    // nested `(\s*description\s*=\s*(` structure and is deferred until after Tiers 1–3 so valid
    // Easy Connect / SID URLs ending in `)` always win.
    val tnsAtIndex = findUniqueBalancedOracleTnsAtIndex(trimmed, lastAtIndex)
    if (tnsAtIndex == lastAtIndex) return tnsAtIndex

    val lastWhitespace = trimmed.indexOfLast { it.isWhitespace() }
    val lastHash = trimmed.lastIndexOf('#')
    val secondLastHash = if (lastHash > 0) trimmed.lastIndexOf('#', lastHash - 1) else -1
    val minEcSidIndex = maxOf(lastWhitespace, secondLastHash)

    if (lastAtIndex > minEcSidIndex && startsWithExplicitEasyConnectMarker(trimmed, lastAtIndex)) {
        if (
            matchesRegion(ORACLE_EASY_CONNECT_STRICT_PATTERN, trimmed, lastAtIndex + 1) ||
                matchesRegion(ORACLE_SID_STRICT_PATTERN, trimmed, lastAtIndex + 1)
        ) {
            return lastAtIndex
        }
    }

    // Tier 1b: Markerless strict Easy Connect WITH `:port`, then markerless strict SID.
    if (lastAtIndex > minEcSidIndex) {
        if (
            matchesRegion(
                ORACLE_EASY_CONNECT_WITH_PORT_STRICT_PATTERN,
                trimmed,
                lastAtIndex + 1,
            ) || matchesRegion(ORACLE_SID_STRICT_PATTERN, trimmed, lastAtIndex + 1)
        ) {
            return lastAtIndex
        }
    }

    val hasAtInFragment = lastHash in 0 until lastAtIndex
    val strictFragmentMinIndex =
        if (hasAtInFragment) maxOf(minEcSidIndex, lastHash) else minEcSidIndex
    // An `@`-query suffix can only match before `lastAtIndex` when a `?` appears before
    // `lastAtIndex` (and candidates must precede the final `?`).
    val firstQuestion = trimmed.indexOf('?')
    val strictFragmentCandidates =
        if (firstQuestion in 0 until lastAtIndex) {
            val lastQuestion = trimmed.lastIndexOf('?')
            collectCandidateAtIndicesDesc(
                trimmed,
                minExclusive = strictFragmentMinIndex,
                maxInclusive = lastQuestion - 1,
            )
        } else {
            intArrayOf()
        }

    // Tier 2: Explicit marker or markerless WITH `:port` (Easy Connect / SID), allowing `@` in
    // `?key=val` query (strict fragment, no whitespace) — rightmost match wins.
    findLastMatchingAt(trimmed, strictFragmentCandidates, ORACLE_AT_QUERY_RULES).let {
        if (it > 0) return it
    }

    // Tier 3: Relaxed fragment (`#[^#\s]*` allowing `@`) with explicit marker or markerless
    // WITH `:port` (strict query before `@`-query) — rightmost match wins. Only reachable when an
    // `@` appears after `#`.
    val relaxedFragmentCandidates =
        if (hasAtInFragment) collectCandidateAtIndicesDesc(trimmed, minEcSidIndex) else intArrayOf()
    if (hasAtInFragment) {
        findLastMatchingAt(
                trimmed,
                relaxedFragmentCandidates,
                ORACLE_STRICT_QUERY_RELAXED_FRAGMENT_RULES,
            )
            .let { if (it > 0) return it }
        findLastMatchingAt(
                trimmed,
                relaxedFragmentCandidates,
                ORACLE_AT_QUERY_RELAXED_FRAGMENT_RULES,
            )
            .let { if (it > 0) return it }
    }

    // Deferred Tier 1a: Nested balanced TNS block containing `@` (e.g. `(USER=a/b@c)`), checked
    // after explicit-marker and `:port` Easy Connect / SID tiers and before portless Tier 4.
    if (tnsAtIndex > 0) return tnsAtIndex

    if (!includePortlessAndFallback) return -1

    // Tier 4: Portless markerless Easy Connect (`host/svc` without `:port`), strict query first,
    // then `@`-query, then relaxed fragment — rightmost match wins.
    if (
        lastAtIndex > minEcSidIndex &&
            matchesRegion(ORACLE_EASY_CONNECT_STRICT_PATTERN, trimmed, lastAtIndex + 1)
    ) {
        return lastAtIndex
    }
    findLastMatchingAt(trimmed, strictFragmentCandidates, ORACLE_PORTLESS_AT_QUERY_RULES).let {
        if (it > 0) return it
    }
    if (hasAtInFragment) {
        findLastMatchingAt(trimmed, relaxedFragmentCandidates, ORACLE_PORTLESS_RELAXED_RULES).let {
            if (it > 0) return it
        }
    }

    // Tier 5: Best-effort fallback for malformed/incomplete targets. Taking the final `@`
    // guarantees any `@` in `rest` splits credentials rather than leaking `?k=v`, `#`, or
    // `@(description=...)` password suffixes on parse failure.
    return lastAtIndex
}

internal fun findOracleAuthSeparator(rest: String, hasOraclePrefix: Boolean = true): Int {
    if (hasOraclePrefix) {
        return findPrefixedOracleAuthSeparator(rest, includePortlessAndFallback = true)
    }
    val queryStart =
        rest.indexOfAny(QUERY_OR_FRAGMENT_CHARS).let { if (it < 0) rest.length else it }
    val schemeStart = rest.indexOf("://")
    if (schemeStart in 0 until queryStart && '@' !in rest.substring(0, schemeStart)) {
        return -1
    }
    val authLimit = if (schemeStart in 0 until queryStart) schemeStart else queryStart
    return rest.substring(0, authLimit).lastIndexOf('@')
}

fun sanitizeBestEffortConnectionString(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    var sanitized = scrubBestEffortOracleAuth(trimmed)
    if (!sanitized.startsWith("jdbc:sqlserver://", ignoreCase = true)) {
        findUrlAuthorityAuth(sanitized)?.let { passwordSpan ->
            sanitized = sanitized.removeRange(passwordSpan)
        }
    }
    sanitized =
        scrubBestEffortDelimitedPasswords(
            sanitized,
            BEST_EFFORT_KV_PASSWORD_PREFIX_REGEX,
            stopChars = ";",
        )
    return scrubBestEffortDelimitedPasswords(
        sanitized,
        BEST_EFFORT_URI_QUERY_PASSWORD_PREFIX_REGEX,
        stopChars = "&#",
    )
}

internal fun sanitizeUrlPassword(url: ParsedUrl): String {
    val user = url.rawUserInfo?.substringBefore(':')
    val authorityPrefix = user?.let { "${encodeComponent(decodeComponent(it))}@" }.orEmpty()
    val portPart = if (url.port != -1) ":${url.port}" else ""
    val safeQuery =
        urlQueryPairs(url)
            .filterNot { (name, _) -> isSensitiveDriverPropertyName(name) }
            .joinToString("&") { (name, value) ->
                "${encodeComponent(name)}=${encodeComponent(value)}"
            }
    val queryPart = safeQuery.takeIf(String::isNotEmpty)?.let { "?$it" }.orEmpty()
    val refPart = url.rawFragment?.let { "#$it" }.orEmpty()
    return "${url.scheme}://$authorityPrefix${url.host}$portPart${url.rawPath}$queryPart$refPart"
}

internal fun sanitizeSqlServerKeyValue(raw: String): String =
    splitSemicolonRecords(raw).joinToString(";") { record ->
        val eqIndex = record.indexOf('=')
        if (eqIndex < 0) return@joinToString record
        val key = record.substring(0, eqIndex).trim()
        if (isSensitiveDriverPropertyName(key)) {
            "$key="
        } else {
            record
        }
    }

internal fun sanitizeOracleInput(raw: String): String {
    val prefixMatch = ORACLE_THIN_PREFIX_REGEX.find(raw)
    val prefix = prefixMatch?.value.orEmpty()
    val rest = raw.substring(prefix.length)
    if (rest.startsWith("@")) return sanitizeSensitiveQueryProperties(raw)

    val atIndex = findOracleAuthSeparator(rest, hasOraclePrefix = prefix.isNotEmpty())
    if (atIndex < 0) return sanitizeSensitiveQueryProperties(raw)

    val auth = rest.substring(0, atIndex)
    val slashIndex = auth.indexOf('/')
    if (slashIndex < 0) return sanitizeSensitiveQueryProperties(raw)

    return sanitizeSensitiveQueryProperties(prefix + rest.substring(atIndex))
}

private fun sanitizeSensitiveQueryProperties(raw: String): String {
    val queryStart = raw.indexOf('?')
    if (queryStart < 0) return raw
    val fragmentStart = raw.indexOf('#', queryStart)
    val queryEnd = if (fragmentStart < 0) raw.length else fragmentStart
    val safeQuery =
        raw.substring(queryStart + 1, queryEnd)
            .split('&')
            .filter(String::isNotEmpty)
            .filterNot { part ->
                val name = decodeComponent(part.substringBefore('='))
                isSensitiveDriverPropertyName(name)
            }
            .joinToString("&")
    val fragment = if (fragmentStart < 0) "" else raw.substring(fragmentStart)
    return raw.substring(0, queryStart) +
        safeQuery.takeIf(String::isNotEmpty)?.let { "?$it" }.orEmpty() +
        fragment
}

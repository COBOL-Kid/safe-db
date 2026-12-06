package com.safedb.adapter

import com.safedb.connection.formatHostPort
import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.TransportSecurityMode
import java.net.UnknownHostException
import java.security.cert.CertPathBuilderException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.sql.SQLException
import java.util.Collections
import java.util.IdentityHashMap
import javax.net.ssl.SSLException

enum class ConnectionFailureKind {
    Authentication,
    TlsHandshake,
    Unreachable,
}

class ConnectionFailedException(
    message: String,
    cause: Throwable? = null,
    val kind: ConnectionFailureKind? = null,
) : IllegalStateException(message, cause)

internal fun collectThrowableChain(error: Throwable): List<Throwable> {
    val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    val queue = ArrayDeque<Throwable>()
    val chain = mutableListOf<Throwable>()
    if (seen.add(error)) queue.addLast(error)
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        chain += current
        current.cause?.let { if (seen.add(it)) queue.addLast(it) }
        if (current is SQLException) {
            current.nextException?.let { if (seen.add(it)) queue.addLast(it) }
        }
    }
    return chain
}

fun classifyConnectionFailure(error: Throwable, def: ConnectionDef): ConnectionFailureKind {
    val chain = collectThrowableChain(error)
    if (
        chain.any { it is UnknownHostException } &&
            chain.none {
                it.isTlsThrowable() ||
                    (it is SQLException && it.hasExplicitAuthOrTlsCode(def.dialect))
            }
    ) {
        return ConnectionFailureKind.Unreachable
    }
    val rawTexts =
        chain.filterNot { it is UnknownHostException }.mapNotNull { it.message }.joinToString("\n")
    val texts = maskHostInTexts(rawTexts, def.host)
    return when {
        isAuthenticationFailure(chain, texts) -> ConnectionFailureKind.Authentication
        isTlsHandshakeFailure(def, chain, texts) -> ConnectionFailureKind.TlsHandshake
        else -> ConnectionFailureKind.Unreachable
    }
}

private fun Throwable.isTlsThrowable(): Boolean =
    this is SSLException ||
        this is CertificateException ||
        this is CertPathValidatorException ||
        this is CertPathBuilderException

private fun SQLException.hasExplicitAuthOrTlsCode(dialect: Dialect): Boolean {
    if (sqlState?.uppercase()?.startsWith("28") == true) return true
    if (errorCode in AUTH_SQL_ERROR_CODES) return true
    return when (dialect) {
        Dialect.MySql -> errorCode == 3159
        Dialect.Oracle -> errorCode in ORACLE_TLS_ERROR_CODES
        Dialect.Postgres,
        Dialect.Mssql,
        Dialect.Db2 -> false
    }
}

private fun maskHostInTexts(texts: String, rawHost: String): String {
    val host = rawHost.trim().removeSurrounding("[", "]")
    if (host.isEmpty()) return texts
    val lowerHost = host.lowercase()
    val mayFalseMatchFragment =
        '.' in host ||
            AUTH_MESSAGE_FRAGMENTS.any { it in lowerHost } ||
            UNCONDITIONAL_TLS_MESSAGE_FRAGMENTS.any { it in lowerHost } ||
            HANDSHAKE_08_MESSAGE_FRAGMENTS.any { it in lowerHost }
    if (!mayFalseMatchFragment) return texts
    val pattern =
        Regex(
            """(?<![a-z0-9_-])(?<![a-z0-9]\.)${Regex.escape(host)}(?![a-z0-9_-])(?!\.[a-z0-9])""",
            RegexOption.IGNORE_CASE,
        )
    return pattern.replace(texts, "")
}

fun formatConnectionFailure(
    error: Throwable,
    def: ConnectionDef,
    kind: ConnectionFailureKind = classifyConnectionFailure(error, def),
): String {
    val target = formatHostPort(def.host, def.port)
    return when (kind) {
        ConnectionFailureKind.Authentication -> "Authentication failed for user ${def.username}"
        ConnectionFailureKind.TlsHandshake ->
            "Could not connect to $target (TLS handshake failed; check the transport setting)"
        ConnectionFailureKind.Unreachable -> "Could not connect to $target"
    }
}

private fun isTlsHandshakeFailure(
    def: ConnectionDef,
    chain: List<Throwable>,
    texts: String,
): Boolean {
    if (chain.any { it.isTlsThrowable() }) return true
    val sqlErrors = chain.filterIsInstance<SQLException>()
    when (def.dialect) {
        Dialect.MySql -> if (sqlErrors.any { it.errorCode == 3159 }) return true
        Dialect.Oracle -> if (sqlErrors.any { it.errorCode in ORACLE_TLS_ERROR_CODES }) return true
        Dialect.Postgres,
        Dialect.Mssql,
        Dialect.Db2 -> Unit
    }
    val lower = texts.lowercase()
    if (UNCONDITIONAL_TLS_MESSAGE_FRAGMENTS.any { it in lower }) return true
    val has08SqlState = sqlErrors.any { it.sqlState?.uppercase()?.startsWith("08") == true }
    if (!has08SqlState) return false
    if (HANDSHAKE_08_MESSAGE_FRAGMENTS.any { it in lower }) return true
    // JCC 12 with sslConnection=true against a plain-TCP DRDA listener (e.g. Db2 port 50000)
    // stalls waiting for TLS ServerHello in Reply.fill() and throws 08001 / -4499 Read timed out.
    return def.dialect == Dialect.Db2 &&
        def.transportSecurity.mode != TransportSecurityMode.Disabled &&
        sqlErrors.any { it.sqlState == "08001" && it.errorCode == -4499 } &&
        "reply.fill()" in lower &&
        "read timed out" in lower
}

private val ORACLE_TLS_ERROR_CODES = setOf(17957, 28759, 29024)

private val UNCONDITIONAL_TLS_MESSAGE_FRAGMENTS =
    listOf(
        "does not support ssl",
        "ssl handshake",
        "ssl error",
        "ssl connection",
        "ssl encryption",
        "secure sockets layer",
        "unrecognized ssl",
        "require_secure_transport",
        "insecure transport",
        "ora-17957",
        "ora-28759",
        "ora-29024",
        "unable to initialize the key store",
    )

private val HANDSHAKE_08_MESSAGE_FRAGMENTS =
    listOf(
        "ssl root certificate",
        "remote host terminated the handshake",
        "closed connection during handshake",
        "received fatal alert",
        "handshake_failure",
        "pkix path",
        "unable to find valid certification path",
        "no subject alternative",
    )

private fun isAuthenticationFailure(chain: List<Throwable>, texts: String): Boolean {
    for (error in chain) {
        val sqlError = error as? SQLException ?: continue
        val state = sqlError.sqlState?.uppercase().orEmpty()
        if (state.startsWith("28")) return true
        if (sqlError.errorCode in AUTH_SQL_ERROR_CODES) return true
    }
    val lower = texts.lowercase()
    return AUTH_MESSAGE_FRAGMENTS.any { it in lower }
}

private val AUTH_SQL_ERROR_CODES = setOf(1045, 18456, 1017, 1005)

private val AUTH_MESSAGE_FRAGMENTS =
    listOf(
        "password authentication failed",
        "access denied for user",
        "login failed for user",
        "authentication failed",
        "invalid authorization",
        "invalid username/password",
        "ora-01017",
        "ora-01005",
        "sql30082",
    )

private val UNREACHABLE_MESSAGE_FRAGMENTS =
    listOf(
        "connection refused",
        "unknown host",
        "unknownhost",
        "no route to host",
        "connection timed out",
        "connect timed out",
        "communications link failure",
        "the connection attempt failed",
        "failed to connect",
        "network is unreachable",
        "host is down",
        "connection reset",
        "timed out after",
    )

private val TIMEOUT_OR_CONNECTION_FRAGMENTS =
    UNREACHABLE_MESSAGE_FRAGMENTS +
        listOf(
            "timed out",
            "timeout",
            "i/o error",
            "an i/o error occurred",
            "broken pipe",
            "connection closed",
            "the last packet",
            "link failure",
            "connection aborted",
            "could not communicate",
        )

fun isTimeoutOrConnectionFailure(message: String): Boolean {
    val lower = message.lowercase()
    return TIMEOUT_OR_CONNECTION_FRAGMENTS.any { it in lower }
}

internal fun isServerPlanTimeout(chain: List<Throwable>, texts: String): Boolean {
    // 3024 = MySQL MAX_EXECUTION_TIME, 57014 = PostgreSQL query_canceled,
    // 1013 + 72000 = Oracle ORA-01013 (SQLSTATE guards MSSQL/MySQL 1013 collisions), -952 = Db2.
    if (
        chain.any { error ->
            error is SQLException &&
                (error.errorCode == 3024 ||
                    error.sqlState == "57014" ||
                    (error.errorCode == 1013 && error.sqlState == "72000") ||
                    error.errorCode == -952)
        }
    ) {
        return true
    }
    val lower = texts.lowercase()
    return "maximum statement execution time exceeded" in lower ||
        "canceling statement due to statement timeout" in lower ||
        "ora-01013" in lower
}

fun isQueryExecutionTimeout(error: Throwable): Boolean {
    val chain = collectThrowableChain(error)
    if (
        chain.any { cause ->
            cause is QueryTimedOutException || cause is java.sql.SQLTimeoutException
        }
    ) {
        return true
    }
    val texts = chain.mapNotNull { it.message }.joinToString("\n")
    if (isServerPlanTimeout(chain, texts)) return true
    val lower = texts.lowercase()
    return "query timed out" in lower || "statement timeout" in lower
}

fun formatQueryExecutionError(error: Throwable, timeoutMs: Int): String =
    if (isQueryExecutionTimeout(error)) {
        val seconds = maxOf(1, timeoutMs / 1000)
        "Query timed out after ${seconds}s — add filters, lower the row limit, or adjust Query timeout in Settings."
    } else {
        error.message ?: error.toString()
    }

fun conciseErrorMessage(message: String, fallback: String = "Query failed"): String {
    val firstLine =
        message.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
    if (firstLine.isEmpty()) return fallback
    val sentenceEnd = firstLine.indexOf(". ")
    val candidate =
        if (sentenceEnd in 12 until CONCISE_ERROR_MAX_CHARS) {
            firstLine.take(sentenceEnd + 1)
        } else {
            firstLine
        }
    if (candidate.length <= CONCISE_ERROR_MAX_CHARS) return candidate
    val cut = candidate.take(CONCISE_ERROR_MAX_CHARS)
    val space = cut.lastIndexOf(' ')
    val prefix = if (space >= 40) cut.take(space) else cut
    return "${prefix.trimEnd()}…"
}

private const val CONCISE_ERROR_MAX_CHARS = 220

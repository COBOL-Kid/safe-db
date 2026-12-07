package com.safedb.mcp

import com.safedb.adapter.ConnectionFailedException
import com.safedb.adapter.ConnectionFailureKind
import com.safedb.connection.defaultPortFor
import com.safedb.connection.inferLocation
import com.safedb.connection.normalizedTransportMode
import com.safedb.connection.transportPresetForLocation
import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.DriverProperty
import com.safedb.model.TransportSecurity
import com.safedb.model.TransportSecurityMode
import com.safedb.model.validateConnectionDatabase
import com.safedb.model.validateConnectionHost
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathBuilderException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.sql.SQLException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import javax.net.ssl.SSLException

internal fun requiresOracleWallet(dialect: Dialect, mode: TransportSecurityMode): Boolean =
    dialect == Dialect.Oracle && mode != TransportSecurityMode.Disabled

internal fun databaseFieldName(dialect: Dialect): String =
    if (dialect == Dialect.Oracle) "Service" else "Database"

internal enum class PasswordSource {
    Entered,
    ConnectionString,
    PasswordFile,
    Empty,
}

internal enum class SetupField(val flag: String) {
    DIALECT("--dialect"),
    DATABASE("--database"),
    USERNAME("--username"),
    WALLET("--oracle-wallet"),
    PASSWORD("--password-file"),
}

internal enum class EditField(
    val key: String,
    val aliases: Set<String> = emptySet(),
) {
    Done("0", setOf("done")),
    Dialect("1", setOf("dialect")),
    Host("2", setOf("host")),
    Port("3", setOf("port")),
    Database("4", setOf("database", "service", "service name")),
    Username("5", setOf("username", "user")),
    Name("6", setOf("name")),
    Transport("7", setOf("transport", "tls", "ssl")),
    Password("8", setOf("password")),
    OracleWallet("9", setOf("wallet", "oracle wallet", "oracle-wallet")),
    ClearParams("c", setOf("clear", "params", "parameters"));

    fun matches(raw: String): Boolean =
        raw.equals(key, ignoreCase = true) || aliases.any { it.equals(raw, ignoreCase = true) }
}

internal data class ResolvedAddFlags(
    val name: String?,
    val dialect: Dialect?,
    val host: String?,
    val port: Int?,
    val database: String?,
    val username: String?,
    val rawTransport: TransportSecurityMode?,
    val oracleWallet: String?,
    val passwordFile: String?,
) {
    val hasConnectionFields: Boolean
        get() =
            dialect != null ||
                host != null ||
                port != null ||
                database != null ||
                username != null ||
                rawTransport != null ||
                oracleWallet != null

    fun effectiveHost(): String = host ?: "localhost"

    fun effectivePort(resolvedDialect: Dialect): Int = port ?: defaultPortFor(resolvedDialect)

    fun effectiveTransport(
        resolvedDialect: Dialect,
        resolvedHost: String = effectiveHost(),
    ): TransportSecurityMode =
        normalizedTransportMode(
            resolvedDialect,
            rawTransport ?: transportPresetForLocation(inferLocation(resolvedHost)).mode,
        )

    fun missingRequired(): Set<SetupField> = buildSet {
        if (dialect == null) add(SetupField.DIALECT)
        if (database == null) add(SetupField.DATABASE)
        if (username == null) add(SetupField.USERNAME)
        if (
            dialect != null &&
                requiresOracleWallet(dialect, effectiveTransport(dialect)) &&
                oracleWallet == null
        ) {
            add(SetupField.WALLET)
        }
        if (passwordFile == null) add(SetupField.PASSWORD)
    }

    fun toNonInteractiveDraft(password: String): SetupDraft {
        val resolvedDialect = checkNotNull(dialect)
        val resolvedHost = effectiveHost()
        val resolvedDatabase = checkNotNull(database)
        val resolvedUsername = checkNotNull(username)
        return SetupDraft(
            dialect = resolvedDialect,
            host = resolvedHost,
            port = effectivePort(resolvedDialect),
            database = resolvedDatabase,
            username = resolvedUsername,
            name = name ?: resolvedDatabase,
            transport = effectiveTransport(resolvedDialect, resolvedHost),
            oracleWallet = oracleWallet,
            password = password,
            passwordSource = PasswordSource.PasswordFile,
        )
    }
}

// Plain class (not a data class) with redacted toString() so secrets cannot leak in logs.
internal class SetupDraft(
    var dialect: Dialect,
    var host: String,
    var port: Int,
    var database: String,
    var username: String,
    var name: String,
    var transport: TransportSecurityMode,
    var oracleWallet: String?,
    var password: String,
    var passwordSource: PasswordSource,
    var driverProperties: List<DriverProperty> = emptyList(),
) {
    val requiresOracleWallet: Boolean
        get() = requiresOracleWallet(dialect, transport)

    fun toConnectionDef(): ConnectionDef {
        val normalizedMode = normalizedTransportMode(dialect, transport)
        val wallet =
            if (requiresOracleWallet(dialect, normalizedMode)) {
                oracleWallet?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        return ConnectionDef(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            dialect = dialect,
            host = host.trim(),
            port = port,
            database = database.trim(),
            username = username.trim(),
            transportSecurity =
                TransportSecurity(mode = normalizedMode, oracleWalletLocation = wallet),
            driverProperties = driverProperties,
        )
    }

    override fun toString(): String =
        "SetupDraft(name=$name, dialect=$dialect, host=$host, port=$port, " +
            "database=$database, username=$username, transport=$transport, " +
            "oracleWallet=$oracleWallet, password=<redacted>, passwordSource=$passwordSource, " +
            "driverProperties=${driverProperties.size})"
}

internal fun parseDialectName(raw: String): Dialect? =
    when (raw.trim().lowercase()) {
        "postgres",
        "postgresql",
        "postgre",
        "pg" -> Dialect.Postgres
        "mysql" -> Dialect.MySql
        "mssql",
        "sqlserver",
        "sql server",
        "sql-server",
        "ms sql" -> Dialect.Mssql
        "oracle",
        "oracledb",
        "oracle db" -> Dialect.Oracle
        "db2",
        "ibm db2",
        "ibmdb2" -> Dialect.Db2
        else -> null
    }

internal fun parseTransportName(raw: String): TransportSecurityMode? =
    when (raw.trim().lowercase().replace('_', '-')) {
        "disabled",
        "disable",
        "off",
        "none",
        "false" -> TransportSecurityMode.Disabled
        "encrypt-only",
        "required",
        "require" -> TransportSecurityMode.EncryptOnly
        "verify-ca" -> TransportSecurityMode.VerifyCa
        "verify-identity",
        "verify-full" -> TransportSecurityMode.VerifyIdentity
        else -> null
    }

internal fun dialectFlag(dialect: Dialect): String =
    when (dialect) {
        Dialect.Postgres -> "postgres"
        Dialect.MySql -> "mysql"
        Dialect.Mssql -> "mssql"
        Dialect.Oracle -> "oracle"
        Dialect.Db2 -> "db2"
    }

internal fun transportFlag(mode: TransportSecurityMode): String =
    when (mode) {
        TransportSecurityMode.Disabled -> "disabled"
        TransportSecurityMode.EncryptOnly -> "encrypt-only"
        TransportSecurityMode.VerifyCa -> "verify-ca"
        TransportSecurityMode.VerifyIdentity -> "verify-identity"
    }

internal fun requireValidHostFlag(dialect: Dialect?, host: String): String {
    validateConnectionHost(dialect, host).exceptionOrNull()?.let {
        throw McpCliUsageException("Invalid --host: ${it.message}")
    }
    return host
}

internal fun requireValidDatabaseFlag(dialect: Dialect?, database: String): String {
    validateConnectionDatabase(
            dialect,
            database,
            fieldLabel = dialect?.let(::databaseFieldName) ?: "Database",
        )
        .exceptionOrNull()
        ?.let { throw McpCliUsageException("Invalid --database: ${it.message}") }
    return database
}

internal fun resolveAddFlags(flags: ConnectionAddFlags): ResolvedAddFlags {
    val name =
        flags.name?.let {
            it.trim().ifEmpty { throw McpCliUsageException("Invalid --name: cannot be blank") }
        }
    val dialect =
        flags.dialect?.let { raw ->
            parseDialectName(raw)
                ?: throw McpCliUsageException(
                    "Unknown dialect '$raw'; expected postgres, mysql, mssql, oracle, or db2",
                )
        }
    val rawTransport =
        flags.transport?.let { raw ->
            parseTransportName(raw)
                ?: throw McpCliUsageException(
                    "Unknown transport '$raw'; expected disabled, encrypt-only, verify-ca, or verify-identity",
                )
        }
    val host = flags.host?.let { requireValidHostFlag(dialect, it.trim()) }
    val database = flags.database?.let { requireValidDatabaseFlag(dialect, it.trim()) }
    val username =
        flags.username?.let {
            it.trim().ifEmpty { throw McpCliUsageException("Invalid --username: cannot be blank") }
        }
    val oracleWallet =
        flags.oracleWallet?.let {
            it.trim().ifEmpty {
                throw McpCliUsageException("Invalid --oracle-wallet: cannot be blank")
            }
        }
    return ResolvedAddFlags(
        name = name,
        dialect = dialect,
        host = host,
        port = flags.port,
        database = database,
        username = username,
        rawTransport = rawTransport,
        oracleWallet = oracleWallet,
        passwordFile = flags.passwordFile,
    )
}

internal fun List<ConnectionDef>.isNameTaken(name: String): Boolean {
    val normalized = name.trim()
    return any { it.name.trim().equals(normalized, ignoreCase = true) }
}

internal fun ensureUniqueConnectionName(name: String, existingConnections: List<ConnectionDef>) {
    val normalizedName = name.trim()
    if (existingConnections.isNameTaken(normalizedName)) {
        throw IllegalArgumentException("A connection named '$normalizedName' already exists")
    }
}

internal fun suggestUniqueName(
    database: String,
    host: String,
    existingConnections: List<ConnectionDef>,
): String {
    val base = database.trim()
    if (!existingConnections.isNameTaken(base)) return base
    val withHost = "$base (${host.trim()})"
    if (!existingConnections.isNameTaken(withHost)) return withHost
    var suffix = 2
    while (true) {
        val numbered = "$base-$suffix"
        if (!existingConnections.isNameTaken(numbered)) return numbered
        suffix += 1
    }
}

internal fun formatPreservedParamsSummary(properties: List<DriverProperty>): String {
    val names = properties.map { it.name }
    val preview =
        if (names.size <= 5) {
            names.joinToString(", ")
        } else {
            names.take(5).joinToString(", ") + ", +${names.size - 5} more"
        }
    return "${properties.size} preserved from URL ($preview)"
}

private val CONNECT_TARGET_PREFIX_REGEX =
    Regex("""^could not connect to \S+:\d+\b""", RegexOption.IGNORE_CASE)
private val AUTH_MESSAGE_REGEX =
    Regex(
        """(?<![a-z0-9_-])(?<![a-z0-9]\.)(?:authentication failed|access denied|login failed|password|ora-01017|ora-01005)(?![a-z0-9_-])(?!\.[a-z0-9])""",
        RegexOption.IGNORE_CASE,
    )
private val TLS_MESSAGE_REGEX =
    Regex(
        """(?<![a-z0-9_-])(?<![a-z0-9]\.)(?:tls|ssl|handshake|handshake_failure|certificates?|wallet|pkix|x509|ora-17957|ora-28759|ora-29024)(?![a-z0-9_-])(?!\.[a-z0-9])""" +
            """|(?<![a-z0-9_-])(?<![a-z0-9]\.)(?:tlsv\d++(?:\.\d++)?+|sslv\d++(?:\.\d++|hello)?+|x\.509)(?![a-z0-9_-])(?!\.[a-z0-9])""" +
            """|(?<![a-z0-9_-])(?:ssl(?:handshake|peerunverified|key|protocol)?exception|certificate(?:expired|notyetvalid|revoked|parsing|encoding)?exception|certpath(?:validator|builder)?exception)(?![a-z0-9_-])(?!\.[a-z0-9])""" +
            """|(?<![a-z0-9_])(?<![a-z0-9][.-])require_secure_transport(?![a-z0-9_-])(?!\.[a-z0-9])""",
        RegexOption.IGNORE_CASE,
    )
private val ORACLE_SERVICE_REGEX =
    Regex(
        """(?<![a-z0-9_-])(?<![a-z0-9]\.)(?:ora-12514|ora-12505)(?![a-z0-9_-])(?!\.[a-z0-9])|service requested in connect descriptor""",
        RegexOption.IGNORE_CASE,
    )
private val AUTH_SQL_ERROR_CODES = setOf(1045, 18456, 1017, 1005)
private val ORACLE_SERVICE_ERROR_CODES = setOf(12514, 12505)

internal fun failureTip(
    error: Throwable,
    dialect: Dialect,
    transport: TransportSecurityMode = TransportSecurityMode.VerifyIdentity,
): String {
    val kind = (error as? ConnectionFailedException)?.kind
    return when (kind) {
        ConnectionFailureKind.Authentication -> authFailureTip()
        ConnectionFailureKind.TlsHandshake -> tlsFailureTip(dialect, transport)
        ConnectionFailureKind.Unreachable ->
            if (dialect == Dialect.Oracle && hasOracleServiceError(collectThrowableChain(error))) {
                oracleServiceFailureTip()
            } else {
                unreachableFailureTip()
            }
        null -> {
            val chain = collectThrowableChain(error)
            when {
                chain.any { it.isTlsThrowable() } -> tlsFailureTip(dialect, transport)
                chain.any { it.isAuthSqlThrowable() } -> authFailureTip()
                dialect == Dialect.Oracle && hasOracleServiceError(chain) ->
                    oracleServiceFailureTip()
                chain.any { it.isUnreachableNetworkThrowable() } -> unreachableFailureTip()
                else -> {
                    val diagnostics = chain.mapNotNull {
                        it.diagnosticMessage().takeIf(String::isNotEmpty)
                    }
                    when {
                        diagnostics.any { AUTH_MESSAGE_REGEX.containsMatchIn(it) } ->
                            authFailureTip()
                        diagnostics.any { TLS_MESSAGE_REGEX.containsMatchIn(it) } ->
                            tlsFailureTip(dialect, transport)
                        else -> unreachableFailureTip()
                    }
                }
            }
        }
    }
}

internal fun failureTip(
    message: String,
    dialect: Dialect,
    transport: TransportSecurityMode = TransportSecurityMode.VerifyIdentity,
): String {
    val diagnostic = CONNECT_TARGET_PREFIX_REGEX.replaceFirst(message.trim(), "").trim()
    if (diagnostic.isEmpty()) return unreachableFailureTip()
    return when {
        AUTH_MESSAGE_REGEX.containsMatchIn(diagnostic) -> authFailureTip()
        TLS_MESSAGE_REGEX.containsMatchIn(diagnostic) -> tlsFailureTip(dialect, transport)
        dialect == Dialect.Oracle && ORACLE_SERVICE_REGEX.containsMatchIn(diagnostic) ->
            oracleServiceFailureTip()
        else -> unreachableFailureTip()
    }
}

private fun collectThrowableChain(error: Throwable): List<Throwable> {
    val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    val queue = ArrayDeque<Throwable>()
    val chain = mutableListOf<Throwable>()
    seen.add(error)
    queue.addLast(error)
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

private fun Throwable.isTlsThrowable(): Boolean =
    this is SSLException ||
        this is CertificateException ||
        this is CertPathValidatorException ||
        this is CertPathBuilderException

private fun Throwable.isAuthSqlThrowable(): Boolean =
    this is SQLException &&
        (sqlState?.uppercase()?.startsWith("28") == true || errorCode in AUTH_SQL_ERROR_CODES)

private fun Throwable.isUnreachableNetworkThrowable(): Boolean =
    this is UnknownHostException ||
        this is ConnectException ||
        this is NoRouteToHostException ||
        this is PortUnreachableException ||
        this is SocketTimeoutException

private fun Throwable.diagnosticMessage(): String {
    val msg = message?.trim().orEmpty()
    if (msg.isEmpty()) return ""
    return CONNECT_TARGET_PREFIX_REGEX.replaceFirst(msg, "").trim()
}

private fun hasOracleServiceError(chain: List<Throwable>): Boolean {
    if (chain.any { it is SQLException && it.errorCode in ORACLE_SERVICE_ERROR_CODES }) {
        return true
    }
    if (chain.any { it is UnknownHostException }) return false
    return chain.any { current ->
        val diagnostic = current.diagnosticMessage()
        diagnostic.isNotEmpty() && ORACLE_SERVICE_REGEX.containsMatchIn(diagnostic)
    }
}

private fun authFailureTip(): String =
    "Tip: Check Username (${EditField.Username.key}) and Password (${EditField.Password.key})."

private fun oracleServiceFailureTip(): String =
    "Tip: Check Service (${EditField.Database.key}), Host (${EditField.Host.key}), and Port (${EditField.Port.key})."

private fun unreachableFailureTip(): String =
    "Tip: Check Host (${EditField.Host.key}), Port (${EditField.Port.key}), and ensure the database server is reachable."

private fun tlsFailureTip(dialect: Dialect, transport: TransportSecurityMode): String =
    when (dialect) {
        Dialect.Oracle ->
            if (transport == TransportSecurityMode.Disabled) {
                "Tip: Check Transport (${EditField.Transport.key}) to enable TCPS and configure an Oracle wallet."
            } else {
                "Tip: Check Transport (${EditField.Transport.key}) and Oracle wallet (${EditField.OracleWallet.key})."
            }
        Dialect.Mssql ->
            "Tip: Check Transport (${EditField.Transport.key}) — e.g. try disabled for local servers or encrypt-only if certificate verification fails."
        Dialect.Db2 ->
            "Tip: Check Transport (${EditField.Transport.key}) — e.g. try disabled for local servers, or ensure the server certificate is trusted by the JVM."
        Dialect.Postgres,
        Dialect.MySql ->
            "Tip: Check Transport (${EditField.Transport.key}) — e.g. try disabled for local servers or verify-ca if hostname verification fails."
    }

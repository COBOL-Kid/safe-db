package com.safedb.mcp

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
import java.util.UUID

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
            dialect == Dialect.Oracle &&
                effectiveTransport(dialect) != TransportSecurityMode.Disabled &&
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
    fun toConnectionDef(): ConnectionDef {
        val normalizedMode = normalizedTransportMode(dialect, transport)
        val wallet =
            if (dialect == Dialect.Oracle && normalizedMode != TransportSecurityMode.Disabled) {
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
    validateConnectionDatabase(dialect, database).exceptionOrNull()?.let {
        throw McpCliUsageException("Invalid --database: ${it.message}")
    }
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

internal fun failureTip(
    message: String,
    dialect: Dialect,
    transport: TransportSecurityMode = TransportSecurityMode.VerifyIdentity,
): String {
    val lower = message.lowercase()
    return when {
        "authentication failed" in lower ||
            "password" in lower ||
            "access denied" in lower ||
            "login failed" in lower ->
            "Tip: Check Username (${EditField.Username.key}) and Password (${EditField.Password.key})."
        "tls" in lower ||
            "ssl" in lower ||
            "handshake" in lower ||
            "certificate" in lower ||
            "wallet" in lower ->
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
        else ->
            "Tip: Check Host (${EditField.Host.key}), Port (${EditField.Port.key}), and ensure the database server is reachable."
    }
}

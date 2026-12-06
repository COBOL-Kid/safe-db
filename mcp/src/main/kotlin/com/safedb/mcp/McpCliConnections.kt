package com.safedb.mcp

import com.safedb.connection.DIALECTS
import com.safedb.connection.inferLocation
import com.safedb.connection.transportPresetForLocation
import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.TransportSecurity
import com.safedb.model.TransportSecurityMode
import com.safedb.secrets.ENV_BACKEND
import com.safedb.secrets.PasswordFile
import com.safedb.secrets.RequestedBackend
import com.safedb.secrets.SecretsManager
import com.safedb.service.SafeDbService
import java.util.UUID
import kotlinx.coroutines.CancellationException

internal fun parseConnectionsCommand(args: Array<String>): McpCommand {
    if (args.size < 2) throw McpCliUsageException()
    return when (args[1]) {
        "add" -> McpCommand.ConnectionsAdd(parseAddFlags(args.drop(2)))
        "list" -> {
            if (args.size != 2) throw McpCliUsageException()
            McpCommand.ConnectionsList
        }
        "delete" -> {
            if (args.size != 3 || args[2].startsWith("-")) throw McpCliUsageException()
            McpCommand.ConnectionsDelete(args[2])
        }
        "test" -> parseConnectionsTest(args)
        else -> throw McpCliUsageException()
    }
}

private val CONNECTION_ADD_KNOWN_FLAGS =
    setOf(
        "--name",
        "--dialect",
        "--host",
        "--port",
        "--database",
        "--username",
        "--password-file",
        "--transport",
        "--oracle-wallet",
        "--password",
        "-p",
    )

internal fun parseAddFlags(args: List<String>): ConnectionAddFlags {
    var name: String? = null
    var dialect: String? = null
    var host: String? = null
    var port: Int? = null
    var database: String? = null
    var username: String? = null
    var passwordFile: String? = null
    var transport: String? = null
    var oracleWallet: String? = null
    var index = 0
    while (index < args.size) {
        val arg = args[index]
        if (
            arg == "--password" ||
                arg.startsWith("--password=") ||
                arg == "-p" ||
                arg.startsWith("-p=")
        ) {
            throw McpCliUsageException(
                "Passwords cannot be passed on the command line; use --password-file or a prompt",
            )
        }
        val (nameAndValue, consumed) = splitFlag(args, index, CONNECTION_ADD_KNOWN_FLAGS)
        val (flag, value) = nameAndValue
        when (flag) {
            "--name" -> name = value
            "--dialect" -> dialect = value
            "--host" -> host = value
            "--port" ->
                port =
                    value.toIntOrNull()?.takeIf { it in 1..65535 }
                        ?: throw McpCliUsageException("Invalid --port")
            "--database" -> database = value
            "--username" -> username = value
            "--password-file" -> passwordFile = value
            "--transport" -> transport = value
            "--oracle-wallet" -> oracleWallet = value
            else -> throw McpCliUsageException()
        }
        index += consumed
    }
    return ConnectionAddFlags(
        name = name,
        dialect = dialect,
        host = host,
        port = port,
        database = database,
        username = username,
        passwordFile = passwordFile,
        transport = transport,
        oracleWallet = oracleWallet,
    )
}

private fun parseConnectionsTest(args: Array<String>): McpCommand =
    when (args.size) {
        2 -> McpCommand.ConnectionsTest(null)
        3 ->
            if (args[2].startsWith("-")) {
                throw McpCliUsageException()
            } else {
                McpCommand.ConnectionsTest(args[2])
            }
        else -> throw McpCliUsageException()
    }

internal suspend fun listConnections(service: SafeDbService, io: CliIo): Int {
    val connections = service.listConnections()
    if (connections.isEmpty()) {
        io.print("No connections.")
    } else {
        connections.forEach { def ->
            io.print("${def.id}  ${def.name}  ${def.dialect}  ${def.database}")
        }
    }
    return 0
}

internal suspend fun deleteConnection(
    id: String,
    service: SafeDbService,
    io: CliIo,
    sharesDesktopStore: Boolean = McpDataDirectory.sharesDesktopStore(),
): Int {
    if (requireConnection(service, id, io) == null) return 1
    service.deleteConnection(id)
    if (sharesDesktopStore) {
        io.print(
            "Deleted $id (and its saved queries and query history from the shared safe-db store used by the desktop app)",
        )
    } else {
        io.print("Deleted $id")
    }
    return 0
}

internal suspend fun testConnections(id: String?, service: SafeDbService, io: CliIo): Int {
    val connections = service.listConnections()
    val targets =
        if (id != null) {
            val def = requireConnection(service, id, io) ?: return 1
            listOf(def)
        } else {
            connections
        }
    if (targets.isEmpty()) {
        io.print("No connections.")
        return 0
    }
    var failed = false
    for (def in targets) {
        try {
            service.testConnection(def, null)
            io.print("OK ${def.id}  ${def.name}  ${def.dialect}  ${def.database}")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            failed = true
            io.printErr("FAIL ${def.id}  ${def.name}: ${error.message}")
        }
    }
    return if (failed) 1 else 0
}

internal fun ephemeralPasswordStoreRequested(
    envValue: String? = System.getenv(ENV_BACKEND),
): Boolean = SecretsManager.parseRequestedBackendFrom(envValue) == RequestedBackend.Disabled

internal fun ConnectionAddFlags.hasNoConnectionFields(): Boolean =
    dialect == null &&
        host == null &&
        port == null &&
        database == null &&
        username == null &&
        transport == null &&
        oracleWallet == null

internal fun ConnectionAddFlags.isCompleteForNonInteractive(
    dialect: Dialect?,
    transport: TransportSecurityMode?,
): Boolean {
    if (passwordFile == null || dialect == null) return false
    if (database.isNullOrBlank() || username.isNullOrBlank()) return false
    val effectiveHost = host?.trim()?.takeIf { it.isNotEmpty() } ?: "localhost"
    val effectiveTransport =
        transport ?: transportPresetForLocation(inferLocation(effectiveHost)).mode
    return dialect != Dialect.Oracle ||
        effectiveTransport == TransportSecurityMode.Disabled ||
        !oracleWallet.isNullOrBlank()
}

internal fun ConnectionAddFlags.hasAllNonPasswordFields(
    dialect: Dialect,
    transport: TransportSecurityMode,
): Boolean =
    this.dialect != null &&
        !host.isNullOrBlank() &&
        port != null &&
        !database.isNullOrBlank() &&
        !username.isNullOrBlank() &&
        !name.isNullOrBlank() &&
        this.transport != null &&
        (dialect != Dialect.Oracle ||
            transport == TransportSecurityMode.Disabled ||
            !oracleWallet.isNullOrBlank())

internal suspend fun addConnection(
    flags: ConnectionAddFlags,
    service: SafeDbService,
    io: CliIo,
    tty: Boolean,
    envBackend: String? = System.getenv(ENV_BACKEND),
    sharesDesktopStore: Boolean = McpDataDirectory.sharesDesktopStore(),
): Int {
    if (ephemeralPasswordStoreRequested(envBackend)) {
        throw IllegalStateException(
            "Refusing to save the connection: $ENV_BACKEND=disabled holds passwords in " +
                "process memory only, so this connection could not authenticate after setup " +
                "exits. Unset $ENV_BACKEND (Linux/macOS then uses the owner-only file store) " +
                "and run setup again.",
        )
    }
    val flagDialect = flags.dialect?.let(::parseDialectFlag)
    val flagTransport = flags.transport?.let(::parseTransportFlag)
    val flagName =
        flags.name?.let {
            it.trim().ifEmpty { throw McpCliUsageException("Invalid --name: cannot be blank") }
        }
    if (!tty || flags.isCompleteForNonInteractive(flagDialect, flagTransport)) {
        return addConnectionNonInteractive(
            flags = flags,
            flagDialect = flagDialect,
            flagTransport = flagTransport,
            flagName = flagName,
            service = service,
            io = io,
        )
    }
    val flagPassword = flags.passwordFile?.let(::readPasswordFromFile)
    return runInteractiveSetup(
        flags = flags,
        flagDialect = flagDialect,
        flagTransport = flagTransport,
        flagName = flagName,
        flagPassword = flagPassword,
        service = service,
        io = io,
        sharesDesktopStore = sharesDesktopStore,
    )
}

private suspend fun addConnectionNonInteractive(
    flags: ConnectionAddFlags,
    flagDialect: Dialect?,
    flagTransport: TransportSecurityMode?,
    flagName: String?,
    service: SafeDbService,
    io: CliIo,
): Int {
    val dialect = flagDialect ?: throw McpCliUsageException("Missing --dialect")
    val host = requiredNonInteractiveFlag(flags.host, "--host", defaultValue = "localhost")
    val defaultPort = DIALECTS.first { it.value == dialect }.defaultPort
    val port = flags.port ?: defaultPort
    val database = requiredNonInteractiveFlag(flags.database, "--database")
    val username = requiredNonInteractiveFlag(flags.username, "--username")
    val name = flagName ?: database
    val transport = flagTransport ?: transportPresetForLocation(inferLocation(host)).mode
    val wallet =
        if (dialect == Dialect.Oracle && transport != TransportSecurityMode.Disabled) {
            requiredNonInteractiveFlag(flags.oracleWallet, "--oracle-wallet")
        } else {
            flags.oracleWallet
        }
    val password =
        flags.passwordFile?.let(::readPasswordFromFile)
            ?: throw McpCliUsageException("Missing --password-file")
    val def =
        ConnectionDef(
            id = UUID.randomUUID().toString(),
            name = name,
            dialect = dialect,
            host = host,
            port = port,
            database = database,
            username = username,
            transportSecurity =
                TransportSecurity(
                    mode = transport,
                    oracleWalletLocation = wallet?.trim()?.takeIf { it.isNotEmpty() },
                ),
        )
    def.validate().getOrThrow()
    ensureUniqueConnectionName(def.name, service.listConnections())
    service.testConnection(def, password)
    val created = service.createConnection(def, password)
    printAddedConnection(created, io)
    return 0
}

internal fun printAddedConnection(created: ConnectionDef, io: CliIo) {
    io.print("Added connection ${created.id}")
    io.print("name: ${created.name}")
    io.print("dialect: ${created.dialect}")
    io.print("database: ${created.database}")
}

internal fun ensureUniqueConnectionName(name: String, existingConnections: List<ConnectionDef>) {
    val normalizedName = name.trim()
    if (existingConnections.any { it.name.trim().equals(normalizedName, ignoreCase = true) }) {
        throw IllegalArgumentException("A connection named '$normalizedName' already exists")
    }
}

internal fun readPasswordFromFile(passwordFile: String): String =
    PasswordFile.read(passwordFile, "Password file", requireOwnerOnly = true)

private fun requiredNonInteractiveFlag(
    value: String?,
    flag: String,
    defaultValue: String? = null,
): String {
    val trimmed = value?.trim()?.takeIf { it.isNotEmpty() }
    if (trimmed != null) return trimmed
    if (defaultValue != null) return defaultValue
    throw McpCliUsageException("Missing $flag")
}

internal fun parseDialectFlag(raw: String): Dialect =
    when (raw.trim().lowercase()) {
        "postgres" -> Dialect.Postgres
        "mysql" -> Dialect.MySql
        "mssql" -> Dialect.Mssql
        "oracle" -> Dialect.Oracle
        "db2" -> Dialect.Db2
        else ->
            throw McpCliUsageException(
                "Unknown dialect '$raw'; expected postgres, mysql, mssql, oracle, or db2",
            )
    }

internal fun dialectFlag(dialect: Dialect): String =
    when (dialect) {
        Dialect.Postgres -> "postgres"
        Dialect.MySql -> "mysql"
        Dialect.Mssql -> "mssql"
        Dialect.Oracle -> "oracle"
        Dialect.Db2 -> "db2"
    }

internal fun parseTransportFlag(raw: String): TransportSecurityMode =
    when (raw.trim().lowercase()) {
        "disabled" -> TransportSecurityMode.Disabled
        "encrypt-only" -> TransportSecurityMode.EncryptOnly
        "verify-ca" -> TransportSecurityMode.VerifyCa
        "verify-identity" -> TransportSecurityMode.VerifyIdentity
        else ->
            throw McpCliUsageException(
                "Unknown transport '$raw'; expected disabled, encrypt-only, verify-ca, or verify-identity",
            )
    }

internal fun transportFlag(mode: TransportSecurityMode): String =
    when (mode) {
        TransportSecurityMode.Disabled -> "disabled"
        TransportSecurityMode.EncryptOnly -> "encrypt-only"
        TransportSecurityMode.VerifyCa -> "verify-ca"
        TransportSecurityMode.VerifyIdentity -> "verify-identity"
    }

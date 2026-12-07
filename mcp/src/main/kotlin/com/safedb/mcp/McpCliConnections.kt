package com.safedb.mcp

import com.safedb.model.ConnectionDef
import com.safedb.secrets.ENV_BACKEND
import com.safedb.secrets.PasswordFile
import com.safedb.secrets.RequestedBackend
import com.safedb.secrets.SecretsManager
import com.safedb.service.SafeDbService
import kotlinx.coroutines.CancellationException

private val CONNECTIONS_SUBCOMMANDS = setOf("list", "delete", "test")

internal fun parseConnectionsCommand(args: Array<String>): McpCommand {
    if (args.size < 2) throw McpCliUsageException()
    if (isHelpFlag(args[1])) return McpCommand.Help
    if (args[1] == "add") return parseAddCommand(args.drop(2))
    if (args[1] in CONNECTIONS_SUBCOMMANDS && hasHelpFlag(args, 2)) return McpCommand.Help
    return when (args[1]) {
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

private val CONNECTION_ADD_VALUE_FLAGS =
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
    )

private val PASSWORD_FLAGS = setOf("--password", "-p")

private val CONNECTION_ADD_KNOWN_FLAGS = CONNECTION_ADD_VALUE_FLAGS + PASSWORD_FLAGS

private const val PASSWORD_FLAG_ERROR =
    "Passwords cannot be passed on the command line; use --password-file or a prompt"

private fun isPasswordFlag(arg: String): Boolean = arg.substringBefore('=') in PASSWORD_FLAGS

internal fun parseAddCommand(args: List<String>): McpCommand {
    var sawHelp = false
    var index = 0
    while (index < args.size) {
        val arg = args[index]
        if (isHelpFlag(arg)) {
            sawHelp = true
            index += 1
        } else if (isPasswordFlag(arg)) {
            throw McpCliUsageException(PASSWORD_FLAG_ERROR)
        } else {
            index +=
                flagTokenStep(
                    args,
                    index,
                    valueFlags = CONNECTION_ADD_VALUE_FLAGS,
                    knownFlags = CONNECTION_ADD_KNOWN_FLAGS,
                )
        }
    }
    return if (sawHelp) McpCommand.Help else McpCommand.ConnectionsAdd(parseAddFlags(args))
}

private fun parseAddFlags(args: List<String>): ConnectionAddFlags {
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
        val (nameAndValue, consumed) = splitFlag(args, index, CONNECTION_ADD_VALUE_FLAGS)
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
            io.printErr("FAIL ${def.id}  ${def.name}: ${error.cliErrorMessage()}")
        }
    }
    return if (failed) 1 else 0
}

internal fun ephemeralPasswordStoreRequested(
    envValue: String? = System.getenv(ENV_BACKEND),
): Boolean = SecretsManager.parseRequestedBackendFrom(envValue) == RequestedBackend.Disabled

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
    val prefill = resolveAddFlags(flags)
    val flagPassword = prefill.passwordFile?.let(::readPasswordFromFile)
    val missing = prefill.missingRequired()
    if (!tty || missing.isEmpty()) {
        missing.firstOrNull()?.let { throw McpCliUsageException("Missing ${it.flag}") }
        val draft = prefill.toNonInteractiveDraft(checkNotNull(flagPassword))
        val def = draft.toConnectionDef().also { it.validate().getOrThrow() }
        ensureUniqueConnectionName(def.name, service.listConnections())
        service.testConnection(def, draft.password)
        val created = service.createConnection(def, draft.password)
        printAddedConnection(created, io)
        return 0
    }
    return runInteractiveSetup(
        prefill = prefill,
        flagPassword = flagPassword,
        service = service,
        io = io,
        sharesDesktopStore = sharesDesktopStore,
    )
}

internal fun printAddedConnection(created: ConnectionDef, io: CliIo) {
    io.print("Added connection ${created.id}")
    io.print("name: ${created.name}")
    io.print("dialect: ${created.dialect}")
    io.print("database: ${created.database}")
}

internal fun readPasswordFromFile(passwordFile: String): String =
    PasswordFile.read(passwordFile, "Password file", requireOwnerOnly = true)

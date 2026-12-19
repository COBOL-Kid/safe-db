package com.safedb.mcp

import com.safedb.explore.ExploreRecipe
import com.safedb.model.ConnectionDef
import com.safedb.model.QueryRiskGate
import com.safedb.secrets.ENV_BACKEND
import com.safedb.secrets.PasswordFileException
import com.safedb.service.SafeDbService
import kotlinx.coroutines.CancellationException

internal const val MCP_USAGE =
    """Usage: safe-db-mcp
       safe-db-mcp setup [options]
       safe-db-mcp connections add [options]
       safe-db-mcp connections list
       safe-db-mcp connections delete <id>
       safe-db-mcp connections test [<id>]
       safe-db-mcp settings [show]
       safe-db-mcp settings risk-gate <cautious|standard|flexible|disabled>
       safe-db-mcp settings timeout <seconds>
       safe-db-mcp settings default-connection <id> [--default-schema <schema>]
       safe-db-mcp settings clear-default-connection
       safe-db-mcp settings block-schema <schema>
       safe-db-mcp settings unblock-schema <schema>
       safe-db-mcp recipes list
       safe-db-mcp recipes import /absolute/path/recipe.json
       safe-db-mcp recipes export <recipe_id>
       safe-db-mcp --version

Add a connection interactively or with flags. Passwords are never flags; use a prompt
or --password-file /absolute/path.

Examples:
  safe-db-mcp setup
  safe-db-mcp setup --dialect mysql --database app --username readonly --password-file /absolute/path

Options:
  --name NAME
  --dialect postgres|mysql|mssql|oracle|db2 (aliases: pg, sqlserver, ...)
  --host HOST
  --port PORT
  --database NAME
  --username NAME
  --password-file /absolute/path
  --transport disabled|encrypt-only|verify-ca|verify-identity (aliases: off, require, verify-full, ...)
  --oracle-wallet /absolute/path"""

internal const val EXIT_CANCELED = 130

private const val SETUP_CANCELED_MESSAGE = "Setup canceled; nothing was saved."

internal class SetupCanceledException : RuntimeException(SETUP_CANCELED_MESSAGE) {
    override val message: String = SETUP_CANCELED_MESSAGE
}

internal class McpCliUsageException(message: String = MCP_USAGE) : Exception(message)

internal sealed interface McpCommand {
    data object Stdio : McpCommand

    data object Help : McpCommand

    data object Version : McpCommand

    data object ConnectionsList : McpCommand

    data class ConnectionsDelete(val id: String) : McpCommand

    data class ConnectionsAdd(val flags: ConnectionAddFlags) : McpCommand

    data class ConnectionsTest(val id: String? = null) : McpCommand

    data object SettingsShow : McpCommand

    data class SettingsRiskGate(val gate: QueryRiskGate) : McpCommand

    data class SettingsQueryTimeout(val seconds: Int) : McpCommand

    data class SettingsDefaultConnection(
        val connectionId: String,
        val defaultSchema: String? = null,
    ) : McpCommand

    data object SettingsClearDefaultConnection : McpCommand

    data class SettingsBlockSchema(val schema: String) : McpCommand

    data class SettingsUnblockSchema(val schema: String) : McpCommand

    data object RecipesList : McpCommand

    data class RecipesImport(val path: String) : McpCommand

    data class RecipesExport(val id: String) : McpCommand
}

internal data class ConnectionAddFlags(
    val name: String? = null,
    val dialect: String? = null,
    val host: String? = null,
    val port: Int? = null,
    val database: String? = null,
    val username: String? = null,
    val passwordFile: String? = null,
    val transport: String? = null,
    val oracleWallet: String? = null,
)

internal interface CliIo {
    val supportsColor: Boolean
        get() = false

    fun print(line: String)

    fun printErr(line: String)

    fun readLine(prompt: String): String?

    fun readPassword(prompt: String): String?
}

internal object SystemCliIo : CliIo {
    fun isTerminal(): Boolean = System.console()?.isTerminal == true

    override val supportsColor: Boolean
        get() = detectAnsiSupport(tty = isTerminal())

    override fun print(line: String) = println(line)

    override fun printErr(line: String) = System.err.println(line)

    override fun readLine(prompt: String): String? {
        val console = System.console()
        if (console != null) {
            return console.readLine("%s", prompt)
        }
        kotlin.io.print(prompt)
        System.out.flush()
        return readlnOrNull()
    }

    override fun readPassword(prompt: String): String? {
        val console = System.console()
        if (console != null) {
            val chars = console.readPassword("%s", prompt) ?: return null
            return try {
                chars.concatToString()
            } finally {
                chars.fill('\u0000')
            }
        }
        kotlin.io.print(prompt)
        System.out.flush()
        return readlnOrNull()
    }
}

private val HELP_FLAGS = setOf("--help", "-h")
private val VERSION_FLAGS = setOf("--version", "-v")

internal fun isHelpFlag(arg: String): Boolean = arg in HELP_FLAGS

internal fun hasHelpFlag(args: Array<String>, fromIndex: Int = 1): Boolean =
    (fromIndex until args.size).any { isHelpFlag(args[it]) }

internal fun flagTokenStep(
    args: List<String>,
    index: Int,
    valueFlags: Set<String>,
    knownFlags: Set<String>,
): Int {
    val arg = args[index]
    return if (
        arg in valueFlags &&
            index + 1 < args.size &&
            args[index + 1].isNotEmpty() &&
            args[index + 1].substringBefore('=') !in knownFlags
    ) {
        2
    } else {
        1
    }
}

internal fun hasFlagPositionHelp(
    args: Array<String>,
    fromIndex: Int,
    valueFlags: Set<String>,
    knownFlags: Set<String>,
): Boolean {
    val list = args.asList()
    var index = fromIndex
    while (index < list.size) {
        if (isHelpFlag(list[index])) return true
        index += flagTokenStep(list, index, valueFlags, knownFlags)
    }
    return false
}

internal fun Throwable.cliErrorMessage(): String =
    message?.takeIf { it.isNotBlank() } ?: javaClass.name

internal fun parseMcpArgs(args: Array<String>): McpCommand {
    if (args.isEmpty()) return McpCommand.Stdio
    if (args[0] == "help" || isHelpFlag(args[0])) return McpCommand.Help
    val firstFlag = args[0].substringBefore('=')
    if (firstFlag in VERSION_FLAGS) {
        if ('=' in args[0]) throw McpCliUsageException("Option $firstFlag does not take a value")
        if (args.size != 1) throw McpCliUsageException()
        return McpCommand.Version
    }
    return when (args[0]) {
        "setup" -> parseAddCommand(args.drop(1))
        "connections" -> parseConnectionsCommand(args)
        "settings" -> parseSettingsCommand(args)
        "recipes" -> parseRecipesCommand(args)
        else -> {
            if (args[0].startsWith("-")) {
                throw McpCliUsageException("Unknown option: $firstFlag")
            }
            throw McpCliUsageException()
        }
    }
}

internal suspend fun executeMcpCommand(
    command: McpCommand,
    service: SafeDbService,
    io: CliIo,
    tty: Boolean,
    envBackend: String? = System.getenv(ENV_BACKEND),
): Int =
    try {
        when (command) {
            McpCommand.Stdio,
            McpCommand.Help,
            McpCommand.Version ->
                error("stdio, help, and version are handled before executeMcpCommand")
            McpCommand.ConnectionsList -> listConnections(service, io)
            is McpCommand.ConnectionsDelete -> deleteConnection(command.id, service, io)
            is McpCommand.ConnectionsAdd ->
                addConnection(command.flags, service, io, tty, envBackend = envBackend)
            is McpCommand.ConnectionsTest -> testConnections(command.id, service, io)
            McpCommand.SettingsShow -> showSettings(service, io)
            is McpCommand.SettingsRiskGate -> setRiskGate(command.gate, service, io)
            is McpCommand.SettingsQueryTimeout -> setQueryTimeout(command.seconds, service, io)
            is McpCommand.SettingsDefaultConnection ->
                setDefaultConnection(command.connectionId, command.defaultSchema, service, io)
            McpCommand.SettingsClearDefaultConnection -> clearDefaultConnection(service, io)
            is McpCommand.SettingsBlockSchema -> blockSchema(command.schema, service, io)
            is McpCommand.SettingsUnblockSchema -> unblockSchema(command.schema, service, io)
            McpCommand.RecipesList -> listRecipes(service, io)
            is McpCommand.RecipesImport -> importRecipe(command.path, service, io)
            is McpCommand.RecipesExport -> exportRecipe(command.id, service, io)
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: SetupCanceledException) {
        io.printErr(error.message)
        EXIT_CANCELED
    } catch (error: McpCliUsageException) {
        io.printErr("safe-db-mcp: ${error.message}")
        2
    } catch (error: PasswordFileException) {
        io.printErr("safe-db-mcp: ${error.message}")
        2
    } catch (error: Exception) {
        io.printErr("safe-db-mcp: ${error.cliErrorMessage()}")
        1
    }

internal fun splitFlag(
    args: List<String>,
    index: Int,
    knownFlags: Set<String> = emptySet(),
): Pair<Pair<String, String>, Int> {
    val arg = args[index]
    val equals = arg.indexOf('=')
    val flag = if (equals > 0) arg.substring(0, equals) else arg
    if (equals > 0 && flag in HELP_FLAGS) {
        throw McpCliUsageException("Option $flag does not take a value")
    }
    if (knownFlags.isNotEmpty() && flag !in knownFlags) {
        throw McpCliUsageException(
            if (flag.startsWith("-")) "Unknown option: $flag" else MCP_USAGE,
        )
    }
    if (equals > 0) {
        val value = arg.substring(equals + 1)
        if (value.isEmpty()) throw McpCliUsageException("Missing value for $flag")
        return (flag to value) to 1
    }
    if (
        index + 1 >= args.size ||
            args[index + 1].isEmpty() ||
            args[index + 1].substringBefore('=') in knownFlags
    ) {
        throw McpCliUsageException("Missing value for $arg")
    }
    return (arg to args[index + 1]) to 2
}

internal suspend fun requireConnection(
    service: SafeDbService,
    id: String,
    io: CliIo,
): ConnectionDef? {
    val def = service.listConnections().firstOrNull { it.id == id }
    if (def == null) {
        io.printErr("safe-db-mcp: connection not found: $id")
        return null
    }
    return def
}

internal suspend fun requireRecipe(
    service: SafeDbService,
    id: String,
    io: CliIo,
): ExploreRecipe? {
    val recipe = service.listExploreRecipes().firstOrNull { it.id == id }
    if (recipe == null) {
        io.printErr("safe-db-mcp: recipe not found: $id")
        return null
    }
    return recipe
}

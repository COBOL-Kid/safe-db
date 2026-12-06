package com.safedb.mcp

import com.safedb.connection.ConnectionStringParseError
import com.safedb.connection.DIALECTS
import com.safedb.connection.displayedTransportMode
import com.safedb.connection.inferLocation
import com.safedb.connection.isLocalHost
import com.safedb.connection.normalizedTransportMode
import com.safedb.connection.parseConnectionString
import com.safedb.connection.transportCompatibilityWarning
import com.safedb.connection.transportOptionsFor
import com.safedb.connection.transportPresetForLocation
import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.DriverProperty
import com.safedb.model.TransportSecurity
import com.safedb.model.TransportSecurityMode
import com.safedb.model.displayName
import com.safedb.service.SafeDbService
import java.util.UUID
import kotlinx.coroutines.CancellationException

internal enum class PasswordSource {
    Entered,
    ConnectionString,
    PasswordFile,
    Empty,
}

internal data class SetupDraft(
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
)

private enum class SetupEntryMode {
    Guided,
    Paste,
}

internal suspend fun runInteractiveSetup(
    flags: ConnectionAddFlags,
    flagDialect: Dialect?,
    flagTransport: TransportSecurityMode?,
    flagName: String?,
    flagPassword: String? = flags.passwordFile?.let(::readPasswordFromFile),
    service: SafeDbService,
    io: CliIo,
    sharesDesktopStore: Boolean,
): Int {
    val style = CliStyle(io.supportsColor)
    val existingConnections = service.listConnections()
    if (flagName != null) {
        ensureUniqueConnectionName(flagName, existingConnections)
    }

    val draft =
        if (flags.hasNoConnectionFields()) {
            printSetupBanner(io, style, sharesDesktopStore)
            when (promptSetupEntryMode(io, style)) {
                SetupEntryMode.Paste ->
                    promptPasteConnectionString(
                        flagName = flagName,
                        flagPassword = flagPassword,
                        existingConnections = existingConnections,
                        io = io,
                        style = style,
                    )
                        ?: promptGuidedSetup(
                            flags = flags,
                            flagDialect = flagDialect,
                            flagTransport = flagTransport,
                            flagName = flagName,
                            flagPassword = flagPassword,
                            existingConnections = existingConnections,
                            io = io,
                            style = style,
                        )
                SetupEntryMode.Guided ->
                    promptGuidedSetup(
                        flags = flags,
                        flagDialect = flagDialect,
                        flagTransport = flagTransport,
                        flagName = flagName,
                        flagPassword = flagPassword,
                        existingConnections = existingConnections,
                        io = io,
                        style = style,
                    )
            }
        } else {
            promptGuidedSetup(
                flags = flags,
                flagDialect = flagDialect,
                flagTransport = flagTransport,
                flagName = flagName,
                flagPassword = flagPassword,
                existingConnections = existingConnections,
                io = io,
                style = style,
            )
        }

    val draftFromFlagsOnly =
        flagDialect != null && flags.hasAllNonPasswordFields(draft.dialect, draft.transport)
    var showReview = !draftFromFlagsOnly

    while (true) {
        if (showReview) {
            printReviewSummary(draft, io, style)
            if (promptReviewAction(draft, service.listConnections(), io, style)) {
                showReview = true
                continue
            }
        }

        val def = buildConnectionDef(draft)
        def.validate().getOrThrow()

        val latestConnections = service.listConnections()
        if (latestConnections.any { it.name.trim().equals(def.name, ignoreCase = true) }) {
            io.print(
                style.error(
                    "A connection named '${def.name}' already exists. Choose a different name.",
                ),
            )
            draft.name =
                promptConnectionName(
                    database = draft.database,
                    host = draft.host,
                    existingConnections = latestConnections,
                    io = io,
                    style = style,
                )
            showReview = true
            continue
        }

        io.print("")
        io.print(style.dim("Testing connection to ${def.host}:${def.port}..."))
        try {
            service.testConnection(def, draft.password)
            io.print(style.success("Connection test succeeded."))
            val created = service.createConnection(def, draft.password)
            io.print("")
            printAddedConnection(created, io)
            return 0
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            io.print(style.error("Connection test failed: $message"))
            io.print(style.dim(failureTip(message, draft.dialect)))
            when (promptFailureAction(io, style)) {
                FailureAction.EditAndRetry -> {
                    promptEditField(draft, service.listConnections(), io, style)
                    showReview = true
                }
                FailureAction.RetrySame -> {
                    showReview = false
                }
                FailureAction.Cancel -> throw IllegalStateException("canceled")
            }
        }
    }
}

private fun printSetupBanner(io: CliIo, style: CliStyle, sharesDesktopStore: Boolean) {
    val storeNote =
        if (sharesDesktopStore) {
            "Windows Credential Manager (shared with the desktop app)"
        } else {
            "owner-only files under your safe-db MCP data directory"
        }
    io.print(style.bold("safe-db MCP Setup"))
    io.print("Add a read-only database connection for MCP clients.")
    io.print(
        style.dim(
            "Connections are tested before saving. Credentials are stored in $storeNote — never in MCP client config.",
        ),
    )
    io.print("")
}

private fun promptSetupEntryMode(io: CliIo, style: CliStyle): SetupEntryMode {
    io.print("How would you like to configure this connection?")
    io.print(
        "  ${style.accent("1)")} Guided setup — enter connection details step by step ${style.dim("(default)")}",
    )
    io.print(
        "  ${style.accent("2)")} Paste a connection string — auto-fill from a PostgreSQL, MySQL, SQL Server, Oracle, or Db2 URL",
    )
    while (true) {
        val raw = readLineOrCancel("Choice [1]: ", io).trim().lowercase()
        when (raw) {
            "",
            "1",
            "guided",
            "step" -> return SetupEntryMode.Guided
            "2",
            "paste",
            "url",
            "string" -> return SetupEntryMode.Paste
            else ->
                io.print(style.warn("Enter 1 for Guided setup or 2 to paste a connection string."))
        }
    }
}

private fun promptPasteConnectionString(
    flagName: String?,
    flagPassword: String?,
    existingConnections: List<ConnectionDef>,
    io: CliIo,
    style: CliStyle,
): SetupDraft? {
    io.print("")
    io.print(style.bold("Paste a connection string"))
    io.print(style.dim("Supported formats:"))
    io.print(style.dim("  PostgreSQL: postgresql://user:secret@host:5432/db?sslmode=verify-full"))
    io.print(style.dim("  MySQL:      mysql://user:secret@host:3306/db?ssl-mode=VERIFY_IDENTITY"))
    io.print(
        style.dim(
            "  SQL Server: jdbc:sqlserver://host:1433;databaseName=db;user=u;password=secret",
        ),
    )
    io.print(style.dim("  Oracle:     jdbc:oracle:thin:user/secret@//host:1521/service"))
    io.print(style.dim("  Db2:        jdbc:db2://host:50000/DB:user=u;password=secret;"))
    io.print(
        style.dim(
            "Input is hidden so an embedded secret never appears in terminal history. Press Enter to switch to guided setup.",
        ),
    )

    while (true) {
        val raw =
            io.readPassword("Connection string (hidden): ")
                ?: throw IllegalStateException("canceled")
        if (raw.trim().isEmpty()) {
            io.print(style.dim("Switching to guided setup."))
            return null
        }
        val parsed =
            try {
                parseConnectionString(raw)
            } catch (error: ConnectionStringParseError) {
                io.print(style.error(error.message ?: "Could not parse connection string."))
                continue
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                io.print(style.error("Could not parse connection string."))
                continue
            }

        val hostError = validateHostField(parsed.dialect, parsed.host)
        if (hostError != null) {
            io.print(style.error(hostError))
            continue
        }
        val databaseError = validateDatabaseField(parsed.dialect, parsed.database)
        if (databaseError != null) {
            io.print(style.error(databaseError))
            continue
        }

        val normalizedMode = normalizedTransportMode(parsed.dialect, parsed.transportSecurity.mode)
        val compatWarning =
            transportCompatibilityWarning(parsed.dialect, parsed.transportSecurity.mode)
        val walletFromUrl =
            parsed.transportSecurity.oracleWalletLocation?.trim()?.takeIf { it.isNotEmpty() }

        io.print("")
        io.print(style.success("Parsed ${parsed.dialect.displayName()} connection string:"))
        io.print("  String:    ${parsed.sanitizedInput}")
        io.print("  Dialect:   ${parsed.dialect.displayName()} (${dialectFlag(parsed.dialect)})")
        io.print("  Host:      ${parsed.host}:${parsed.port}")
        io.print("  ${databaseFieldLabel(parsed.dialect).padEnd(10)} ${parsed.database}")
        io.print("  Username:  ${parsed.username.ifBlank { "(not set — will prompt)" }}")
        io.print("  Transport: ${transportDisplay(parsed.dialect, normalizedMode)}")
        if (parsed.dialect == Dialect.Oracle && normalizedMode != TransportSecurityMode.Disabled) {
            io.print("  Wallet:    ${walletFromUrl ?: "(not set — will prompt)"}")
        }
        if (parsed.driverProperties.isNotEmpty()) {
            io.print("  Params:    ${formatPreservedParamsSummary(parsed.driverProperties)}")
        }
        val passwordStatus =
            when {
                flagPassword != null -> "(will read from --password-file)"
                parsed.password != null -> "(provided in connection string)"
                else -> "(not in connection string — will prompt)"
            }
        io.print("  Password:  $passwordStatus")
        parsed.warnings.forEach { io.print(style.warn("Warning: $it")) }
        compatWarning?.let { io.print(style.warn("Note: $it")) }
        if (normalizedMode == TransportSecurityMode.Disabled && !isLocalHost(parsed.host)) {
            io.print(
                style.warn(
                    "Warning: transport is disabled for a non-local host; traffic will not be encrypted.",
                ),
            )
        }

        val username = parsed.username.ifBlank { promptUsername(io, style) }
        val wallet =
            if (
                parsed.dialect == Dialect.Oracle && normalizedMode != TransportSecurityMode.Disabled
            ) {
                walletFromUrl ?: promptOracleWallet(io, style)
            } else {
                null
            }
        val name =
            flagName
                ?: promptConnectionName(
                    database = parsed.database,
                    host = parsed.host,
                    existingConnections = existingConnections,
                    io = io,
                    style = style,
                )
        val parsedPassword = parsed.password
        val (password, passwordSource) =
            when {
                flagPassword != null -> flagPassword to PasswordSource.PasswordFile
                parsedPassword != null -> parsedPassword to PasswordSource.ConnectionString
                else -> promptPassword(io)
            }

        return SetupDraft(
            dialect = parsed.dialect,
            host = parsed.host,
            port = parsed.port,
            database = parsed.database,
            username = username,
            name = name,
            transport = normalizedMode,
            oracleWallet = wallet,
            password = password,
            passwordSource = passwordSource,
            driverProperties = parsed.driverProperties,
        )
    }
}

private fun promptGuidedSetup(
    flags: ConnectionAddFlags,
    flagDialect: Dialect?,
    flagTransport: TransportSecurityMode?,
    flagName: String?,
    flagPassword: String?,
    existingConnections: List<ConnectionDef>,
    io: CliIo,
    style: CliStyle,
): SetupDraft {
    val dialect = flagDialect ?: promptDialect(io, style)

    val host =
        flags.host
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.also { explicitHost ->
                validateHostField(dialect, explicitHost)?.let { throw IllegalArgumentException(it) }
            } ?: promptHost(dialect, defaultHost = "localhost", io = io, style = style)

    val defaultPort = defaultPortFor(dialect)
    val port = flags.port ?: promptPort(dialect, defaultPort = defaultPort, io = io, style = style)

    val database =
        flags.database
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.also { explicitDb ->
                validateDatabaseField(dialect, explicitDb)?.let {
                    throw IllegalArgumentException(it)
                }
            } ?: promptDatabase(dialect, io, style)

    val username = flags.username?.trim()?.takeIf { it.isNotEmpty() } ?: promptUsername(io, style)

    val name =
        flagName
            ?: promptConnectionName(
                database = database,
                host = host,
                existingConnections = existingConnections,
                io = io,
                style = style,
            )

    val transport =
        if (flagTransport != null) {
            transportCompatibilityWarning(dialect, flagTransport)?.let {
                io.print(style.warn("Note: $it"))
            }
            val normalized = normalizedTransportMode(dialect, flagTransport)
            warnRemoteDisabledIfNeeded(normalized, host, io, style)
            normalized
        } else {
            promptTransport(
                dialect = dialect,
                host = host,
                defaultMode = null,
                io = io,
                style = style,
            )
        }

    val wallet =
        if (dialect == Dialect.Oracle && transport != TransportSecurityMode.Disabled) {
            flags.oracleWallet?.trim()?.takeIf { it.isNotEmpty() } ?: promptOracleWallet(io, style)
        } else {
            flags.oracleWallet?.trim()?.takeIf { it.isNotEmpty() }
        }

    val (password, passwordSource) =
        if (flagPassword != null) {
            flagPassword to PasswordSource.PasswordFile
        } else {
            promptPassword(io)
        }

    return SetupDraft(
        dialect = dialect,
        host = host,
        port = port,
        database = database,
        username = username,
        name = name,
        transport = transport,
        oracleWallet = wallet,
        password = password,
        passwordSource = passwordSource,
    )
}

private fun promptDialect(
    io: CliIo,
    style: CliStyle,
    defaultDialect: Dialect? = null,
): Dialect {
    io.print("")
    io.print(style.bold("Database type:"))
    DIALECTS.forEachIndexed { index, info ->
        val num = "${index + 1})"
        val meta = "(${dialectFlag(info.value)}, default port ${info.defaultPort})"
        io.print("  ${style.accent(num)} ${info.label.padEnd(11)} ${style.dim(meta)}")
    }
    val prompt =
        if (defaultDialect != null) {
            "Dialect [1-${DIALECTS.size} or name, default ${dialectFlag(defaultDialect)}]: "
        } else {
            "Dialect [1-${DIALECTS.size} or name]: "
        }
    while (true) {
        val raw = readLineOrCancel(prompt, io)
        if (defaultDialect != null && raw.trim().isEmpty()) {
            return defaultDialect
        }
        val parsed = parseInteractiveDialect(raw)
        if (parsed != null) {
            io.print(style.dim("  -> ${parsed.displayName()}"))
            return parsed
        }
        io.print(
            style.warn(
                "Choose 1–${DIALECTS.size} or a dialect name (postgres, mysql, mssql, oracle, db2).",
            ),
        )
    }
}

private fun promptHost(
    dialect: Dialect,
    defaultHost: String,
    io: CliIo,
    style: CliStyle,
): String {
    io.print("")
    io.print(
        style.bold("Host") +
            style.dim(" (hostname or IP address, e.g. localhost or db.example.com)"),
    )
    while (true) {
        val raw = readLineOrCancel("Host [$defaultHost]: ", io)
        val candidate = raw.trim().ifEmpty { defaultHost }
        val error = validateHostField(dialect, candidate)
        if (error == null) return candidate
        io.print(style.error(error))
    }
}

private fun promptPort(
    dialect: Dialect,
    defaultPort: Int,
    io: CliIo,
    style: CliStyle,
): Int {
    io.print("")
    io.print(style.bold("Port") + style.dim(" (${dialect.displayName()} default: $defaultPort)"))
    while (true) {
        val raw = readLineOrCancel("Port [$defaultPort]: ", io).trim()
        if (raw.isEmpty()) return defaultPort
        val parsed = raw.toIntOrNull()?.takeIf { it in 1..65535 }
        if (parsed != null) return parsed
        io.print(style.error("Port must be a whole number from 1 to 65535."))
    }
}

private fun promptDatabase(
    dialect: Dialect,
    io: CliIo,
    style: CliStyle,
    defaultDatabase: String? = null,
): String {
    io.print("")
    val (label, hint) =
        when (dialect) {
            Dialect.Postgres -> "Database" to "database name, e.g. app"
            Dialect.MySql -> "Database" to "database/schema name, e.g. app"
            Dialect.Mssql -> "Database" to "database name, e.g. app"
            Dialect.Oracle ->
                "Service name" to "Oracle Easy Connect service name, e.g. FREEPDB1 or ORCL"
            Dialect.Db2 -> "Database" to "Db2 database or z/OS location name, e.g. SAFEDB"
        }
    io.print(style.bold(label) + style.dim(" ($hint)"))
    val prompt = if (defaultDatabase != null) "$label [$defaultDatabase]: " else "$label: "
    while (true) {
        val raw = readLineOrCancel(prompt, io).trim()
        val candidate = raw.ifEmpty { defaultDatabase.orEmpty() }
        if (candidate.isEmpty()) {
            io.print(style.error("$label is required."))
            continue
        }
        val error = validateDatabaseField(dialect, candidate)
        if (error == null) return candidate
        io.print(style.error(error))
    }
}

private fun promptUsername(
    io: CliIo,
    style: CliStyle,
    defaultUsername: String? = null,
): String {
    io.print("")
    io.print(style.bold("Username") + style.dim(" (prefer a read-only database user)"))
    val prompt = if (defaultUsername != null) "Username [$defaultUsername]: " else "Username: "
    while (true) {
        val raw = readLineOrCancel(prompt, io).trim()
        val candidate = raw.ifEmpty { defaultUsername.orEmpty() }
        if (candidate.isNotEmpty()) return candidate
        io.print(style.error("Username is required."))
    }
}

private fun promptConnectionName(
    database: String,
    host: String,
    existingConnections: List<ConnectionDef>,
    io: CliIo,
    style: CliStyle,
    currentName: String? = null,
): String {
    val suggested =
        currentName?.trim()?.takeIf { it.isNotEmpty() }
            ?: suggestUniqueName(database, host, existingConnections)
    val takenNote =
        if (currentName == null && !suggested.equals(database.trim(), ignoreCase = true)) {
            "; '${database.trim()}' is already in use"
        } else {
            ""
        }
    io.print("")
    io.print(
        style.bold("Connection name") +
            style.dim(" (display name used by CLI and MCP tools; must be unique$takenNote)"),
    )
    while (true) {
        val raw = readLineOrCancel("Name [$suggested]: ", io).trim()
        val candidate = raw.ifEmpty { suggested }
        if (existingConnections.any { it.name.trim().equals(candidate, ignoreCase = true) }) {
            io.print(
                style.error(
                    "A connection named '$candidate' already exists. Choose a different name.",
                ),
            )
            continue
        }
        return candidate
    }
}

private fun promptTransport(
    dialect: Dialect,
    host: String,
    defaultMode: TransportSecurityMode?,
    io: CliIo,
    style: CliStyle,
): TransportSecurityMode {
    val local = isLocalHost(host)
    val hostRecommended = transportPresetForLocation(inferLocation(host)).mode
    val preferredMode = defaultMode?.let { normalizedTransportMode(dialect, it) } ?: hostRecommended
    val options = transportOptionsFor(dialect)
    val defaultIndex =
        options.indexOfFirst { it.value == preferredMode }.let { if (it >= 0) it + 1 else 1 }
    val defaultOption = options[defaultIndex - 1]
    val hostNote =
        if (local) "local host: disabled default" else "remote host: verify-identity recommended"

    io.print("")
    io.print(
        style.bold("Transport security (TLS) for ${dialect.displayName()}") +
            style.dim(" ($hostNote):"),
    )
    options.forEachIndexed { index, option ->
        val num = "${index + 1})"
        val flag = transportFlag(option.value).padEnd(16)
        val tags = buildList {
            if (option.value == defaultOption.value) add("default")
            if (option.recommended && !local) add("recommended")
        }
        val tagText = if (tags.isEmpty()) "" else " ${style.dim("(${tags.joinToString(", ")})")}"
        io.print("  ${style.accent(num)} $flag ${option.label}$tagText")
        io.print("     ${style.dim(option.description)}")
    }

    while (true) {
        val raw =
            readLineOrCancel(
                    "Transport [1-${options.size} or name, default $defaultIndex (${transportFlag(defaultOption.value)})]: ",
                    io,
                )
                .trim()
        if (raw.isEmpty()) {
            warnRemoteDisabledIfNeeded(defaultOption.value, host, io, style)
            return defaultOption.value
        }
        val number = raw.toIntOrNull()
        if (number != null && number in 1..options.size) {
            val selected = options[number - 1].value
            warnRemoteDisabledIfNeeded(selected, host, io, style)
            return selected
        }
        val parsed = parseInteractiveTransport(raw)
        if (parsed != null) {
            transportCompatibilityWarning(dialect, parsed)?.let {
                io.print(style.warn("Note: $it"))
            }
            val normalized = normalizedTransportMode(dialect, parsed)
            warnRemoteDisabledIfNeeded(normalized, host, io, style)
            return normalized
        }
        val validFlags = options.joinToString(", ") { transportFlag(it.value) }
        io.print(style.warn("Choose 1–${options.size} or one of: $validFlags."))
    }
}

private fun warnRemoteDisabledIfNeeded(
    mode: TransportSecurityMode,
    host: String,
    io: CliIo,
    style: CliStyle,
) {
    if (mode == TransportSecurityMode.Disabled && !isLocalHost(host)) {
        io.print(
            style.warn(
                "Warning: transport is disabled for a non-local host; traffic will not be encrypted.",
            ),
        )
    }
}

private fun promptOracleWallet(
    io: CliIo,
    style: CliStyle,
    defaultWallet: String? = null,
): String {
    io.print("")
    io.print(
        style.bold("Oracle wallet") +
            style.dim(" (absolute path to wallet directory, e.g. /path/to/wallet)"),
    )
    val trimmedDefault = defaultWallet?.trim()?.takeIf { it.isNotEmpty() }
    val prompt =
        if (trimmedDefault != null) "Oracle wallet [$trimmedDefault]: " else "Oracle wallet: "
    while (true) {
        val raw = readLineOrCancel(prompt, io).trim()
        val candidate = raw.ifEmpty { trimmedDefault.orEmpty() }
        if (candidate.isNotEmpty()) return candidate
        io.print(style.error("Oracle wallet location is required when TCPS is enabled."))
    }
}

private fun promptPassword(io: CliIo): Pair<String, PasswordSource> {
    io.print("")
    val password =
        io.readPassword("Password (input hidden): ") ?: throw IllegalStateException("canceled")
    val source = if (password.isEmpty()) PasswordSource.Empty else PasswordSource.Entered
    return password to source
}

private fun printReviewSummary(draft: SetupDraft, io: CliIo, style: CliStyle) {
    io.print("")
    io.print(style.bold("Review connection:"))
    io.print("  Name:      ${draft.name}")
    io.print("  Dialect:   ${draft.dialect.displayName()}")
    io.print("  Host:      ${draft.host}:${draft.port}")
    io.print("  ${databaseFieldLabel(draft.dialect).padEnd(10)} ${draft.database}")
    io.print("  Username:  ${draft.username}")
    io.print("  Transport: ${transportDisplay(draft.dialect, draft.transport)}")
    if (draft.dialect == Dialect.Oracle && draft.transport != TransportSecurityMode.Disabled) {
        io.print("  Wallet:    ${draft.oracleWallet.orEmpty()}")
    }
    if (draft.driverProperties.isNotEmpty()) {
        io.print("  Params:    ${formatPreservedParamsSummary(draft.driverProperties)}")
    }
    io.print("  Password:  ${passwordSourceLabel(draft.passwordSource)}")
}

private fun promptReviewAction(
    draft: SetupDraft,
    existingConnections: List<ConnectionDef>,
    io: CliIo,
    style: CliStyle,
): Boolean {
    while (true) {
        val raw = readLineOrCancel("Test and save? [Y/n/e(dit)]: ", io).trim().lowercase()
        when (raw) {
            "",
            "y",
            "yes" -> return false
            "e",
            "edit" -> {
                promptEditField(draft, existingConnections, io, style)
                return true
            }
            "n",
            "no",
            "c",
            "cancel" -> throw IllegalStateException("canceled")
            else ->
                io.print(style.warn("Enter y to test and save, e to edit a field, or n to cancel."))
        }
    }
}

private enum class FailureAction {
    EditAndRetry,
    RetrySame,
    Cancel,
}

private fun promptFailureAction(io: CliIo, style: CliStyle): FailureAction {
    io.print("")
    io.print("What would you like to do?")
    io.print("  ${style.accent("1)")} Edit a field and retry ${style.dim("(default)")}")
    io.print("  ${style.accent("2)")} Retry with the same settings")
    io.print("  ${style.accent("3)")} Cancel without saving")
    while (true) {
        val raw = readLineOrCancel("Choice [1]: ", io).trim().lowercase()
        when (raw) {
            "",
            "1",
            "edit",
            "e" -> return FailureAction.EditAndRetry
            "2",
            "retry",
            "r" -> return FailureAction.RetrySame
            "3",
            "cancel",
            "c",
            "q",
            "quit" -> return FailureAction.Cancel
            else -> io.print(style.warn("Enter 1 to edit, 2 to retry, or 3 to cancel."))
        }
    }
}

private fun promptEditField(
    draft: SetupDraft,
    existingConnections: List<ConnectionDef>,
    io: CliIo,
    style: CliStyle,
) {
    val showWallet =
        draft.dialect == Dialect.Oracle && draft.transport != TransportSecurityMode.Disabled
    val showClearParams = draft.driverProperties.isNotEmpty()
    io.print("")
    io.print(style.bold("Edit which field?"))
    io.print("  ${style.accent("1)")} Dialect   ${style.dim("(${draft.dialect.displayName()})")}")
    io.print("  ${style.accent("2)")} Host      ${style.dim("(${draft.host})")}")
    io.print("  ${style.accent("3)")} Port      ${style.dim("(${draft.port})")}")
    io.print(
        "  ${style.accent("4)")} ${databaseFieldName(draft.dialect).padEnd(9)} ${style.dim("(${draft.database})")}",
    )
    io.print("  ${style.accent("5)")} Username  ${style.dim("(${draft.username})")}")
    io.print("  ${style.accent("6)")} Name      ${style.dim("(${draft.name})")}")
    io.print(
        "  ${style.accent("7)")} Transport ${style.dim("(${transportFlag(draft.transport)})")}",
    )
    io.print(
        "  ${style.accent("8)")} Password  ${style.dim(passwordSourceLabel(draft.passwordSource))}",
    )
    if (showWallet) {
        io.print(
            "  ${style.accent("9)")} Oracle wallet ${style.dim("(${draft.oracleWallet.orEmpty()})")}",
        )
    }
    if (showClearParams) {
        io.print(
            "  ${style.accent("c)")} Clear URL parameters ${style.dim("(${draft.driverProperties.size})")}",
        )
    }
    io.print("  ${style.accent("0)")} Done")

    while (true) {
        when (readLineOrCancel("Field [0]: ", io).trim().lowercase()) {
            "",
            "0",
            "done" -> return
            "1",
            "dialect" -> {
                editDialect(draft, io, style)
                return
            }
            "2",
            "host" -> {
                draft.host =
                    promptHost(draft.dialect, defaultHost = draft.host, io = io, style = style)
                if (draft.transport == TransportSecurityMode.Disabled && !isLocalHost(draft.host)) {
                    io.print(
                        style.warn(
                            "Note: transport is currently disabled for a non-local host; consider updating Transport (7).",
                        ),
                    )
                }
                return
            }
            "3",
            "port" -> {
                draft.port =
                    promptPort(draft.dialect, defaultPort = draft.port, io = io, style = style)
                return
            }
            "4",
            "database",
            "service",
            "service name" -> {
                draft.database =
                    promptDatabase(draft.dialect, io, style, defaultDatabase = draft.database)
                return
            }
            "5",
            "username",
            "user" -> {
                draft.username = promptUsername(io, style, defaultUsername = draft.username)
                return
            }
            "6",
            "name" -> {
                draft.name =
                    promptConnectionName(
                        database = draft.database,
                        host = draft.host,
                        existingConnections = existingConnections,
                        io = io,
                        style = style,
                        currentName = draft.name,
                    )
                return
            }
            "7",
            "transport",
            "tls",
            "ssl" -> {
                draft.transport =
                    promptTransport(
                        dialect = draft.dialect,
                        host = draft.host,
                        defaultMode = draft.transport,
                        io = io,
                        style = style,
                    )
                if (
                    draft.dialect == Dialect.Oracle &&
                        draft.transport != TransportSecurityMode.Disabled
                ) {
                    if (draft.oracleWallet.isNullOrBlank()) {
                        draft.oracleWallet = promptOracleWallet(io, style)
                    }
                } else {
                    draft.oracleWallet = null
                }
                return
            }
            "8",
            "password" -> {
                val (password, source) = promptPassword(io)
                draft.password = password
                draft.passwordSource = source
                return
            }
            "9",
            "wallet",
            "oracle wallet",
            "oracle-wallet" -> {
                if (!showWallet) {
                    io.print(style.warn("Choose a field number or 0 to return."))
                } else {
                    draft.oracleWallet =
                        promptOracleWallet(io, style, defaultWallet = draft.oracleWallet)
                    return
                }
            }
            "c",
            "clear",
            "params",
            "parameters" -> {
                if (!showClearParams) {
                    io.print(style.warn("Choose a field number or 0 to return."))
                } else {
                    draft.driverProperties = emptyList()
                    io.print(style.dim("Cleared URL driver parameters."))
                    return
                }
            }
            else -> io.print(style.warn("Choose a field number or 0 to return."))
        }
    }
}

private fun editDialect(draft: SetupDraft, io: CliIo, style: CliStyle) {
    val previousDialect = draft.dialect
    val nextDialect = promptDialect(io, style, defaultDialect = previousDialect)
    if (nextDialect == previousDialect) return

    val previousDefaultPort = defaultPortFor(previousDialect)
    val nextDefaultPort = defaultPortFor(nextDialect)
    draft.dialect = nextDialect
    if (draft.port == previousDefaultPort) {
        draft.port = nextDefaultPort
        io.print(
            style.dim("Updated port to $nextDefaultPort (${nextDialect.displayName()} default)."),
        )
    }

    val compatWarning = transportCompatibilityWarning(nextDialect, draft.transport)
    val normalized = normalizedTransportMode(nextDialect, draft.transport)
    if (normalized != draft.transport) {
        draft.transport = normalized
        compatWarning?.let { io.print(style.warn("Note: $it")) }
    }

    if (draft.driverProperties.isNotEmpty()) {
        draft.driverProperties = emptyList()
        io.print(style.dim("Cleared URL driver parameters after dialect change."))
    }

    if (nextDialect != Dialect.Oracle) {
        draft.oracleWallet = null
    }

    validateHostField(nextDialect, draft.host)?.let { err ->
        io.print(style.warn("Host needs updating for ${nextDialect.displayName()}: $err"))
        draft.host = promptHost(nextDialect, defaultHost = "localhost", io = io, style = style)
    }
    validateDatabaseField(nextDialect, draft.database)?.let { err ->
        io.print(
            style.warn(
                "${databaseFieldName(nextDialect)} needs updating for ${nextDialect.displayName()}: $err",
            ),
        )
        draft.database = promptDatabase(nextDialect, io, style)
    }

    if (
        nextDialect == Dialect.Oracle &&
            draft.transport != TransportSecurityMode.Disabled &&
            draft.oracleWallet.isNullOrBlank()
    ) {
        draft.oracleWallet = promptOracleWallet(io, style)
    }
}

private fun buildConnectionDef(draft: SetupDraft): ConnectionDef {
    val wallet =
        if (draft.dialect == Dialect.Oracle && draft.transport != TransportSecurityMode.Disabled) {
            draft.oracleWallet?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
    return ConnectionDef(
        id = UUID.randomUUID().toString(),
        name = draft.name.trim(),
        dialect = draft.dialect,
        host = draft.host.trim(),
        port = draft.port,
        database = draft.database.trim(),
        username = draft.username.trim(),
        transportSecurity =
            TransportSecurity(mode = draft.transport, oracleWalletLocation = wallet),
        driverProperties = draft.driverProperties,
    )
}

internal fun parseInteractiveDialect(raw: String): Dialect? {
    val normalized = raw.trim().lowercase()
    normalized.toIntOrNull()?.let { index ->
        if (index in 1..DIALECTS.size) return DIALECTS[index - 1].value
    }
    return when (normalized) {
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
}

internal fun parseInteractiveTransport(raw: String): TransportSecurityMode? =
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

internal fun suggestUniqueName(
    database: String,
    host: String,
    existingConnections: List<ConnectionDef>,
): String {
    fun isTaken(candidate: String): Boolean = existingConnections.any {
        it.name.trim().equals(candidate.trim(), ignoreCase = true)
    }

    val base = database.trim()
    if (!isTaken(base)) return base
    val withHost = "$base (${host.trim()})"
    if (!isTaken(withHost)) return withHost
    var suffix = 2
    while (true) {
        val numbered = "$base-$suffix"
        if (!isTaken(numbered)) return numbered
        suffix += 1
    }
}

internal fun failureTip(message: String, dialect: Dialect): String {
    val lower = message.lowercase()
    return when {
        "authentication failed" in lower ||
            "password" in lower ||
            "access denied" in lower ||
            "login failed" in lower -> "Tip: Check Username (5) and Password (8)."
        "tls" in lower ||
            "ssl" in lower ||
            "handshake" in lower ||
            "certificate" in lower ||
            "wallet" in lower ->
            if (dialect == Dialect.Oracle) {
                "Tip: Check Transport (7) and Oracle wallet (9)."
            } else {
                "Tip: Check Transport (7) — e.g. try disabled for local servers or verify-ca if hostname verification fails."
            }
        else -> "Tip: Check Host (2), Port (3), and ensure the database server is reachable."
    }
}

internal fun validateHostField(dialect: Dialect, host: String): String? =
    ConnectionDef(
            id = "validation",
            name = "validation",
            dialect = dialect,
            host = host,
            port = 5432,
            database = "app",
            username = "user",
            transportSecurity = TransportSecurity(TransportSecurityMode.Disabled),
        )
        .validate()
        .exceptionOrNull()
        ?.message

internal fun validateDatabaseField(dialect: Dialect, database: String): String? =
    ConnectionDef(
            id = "validation",
            name = "validation",
            dialect = dialect,
            host = "localhost",
            port = 5432,
            database = database,
            username = "user",
            transportSecurity = TransportSecurity(TransportSecurityMode.Disabled),
        )
        .validate()
        .exceptionOrNull()
        ?.message

private fun defaultPortFor(dialect: Dialect): Int =
    DIALECTS.first { it.value == dialect }.defaultPort

private fun databaseFieldName(dialect: Dialect): String =
    if (dialect == Dialect.Oracle) "Service" else "Database"

private fun databaseFieldLabel(dialect: Dialect): String =
    if (dialect == Dialect.Oracle) "Service:" else "Database:"

private fun transportDisplay(dialect: Dialect, mode: TransportSecurityMode): String {
    val displayed = displayedTransportMode(dialect, mode)
    val label = transportOptionsFor(dialect).firstOrNull { it.value == displayed }?.label
    val flag = transportFlag(mode)
    return if (label != null) "$flag ($label)" else flag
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

private fun passwordSourceLabel(source: PasswordSource): String =
    when (source) {
        PasswordSource.Entered -> "(entered)"
        PasswordSource.ConnectionString -> "(from connection string)"
        PasswordSource.PasswordFile -> "(from --password-file)"
        PasswordSource.Empty -> "(empty)"
    }

private fun readLineOrCancel(prompt: String, io: CliIo): String =
    io.readLine(prompt) ?: throw IllegalStateException("canceled")

package com.safedb.mcp

import com.safedb.connection.ConnectionStringParseError
import com.safedb.connection.ConnectionUiSurface
import com.safedb.connection.DIALECTS
import com.safedb.connection.defaultPortFor
import com.safedb.connection.displayedTransportMode
import com.safedb.connection.formatHostPort
import com.safedb.connection.inferLocation
import com.safedb.connection.isLocalHost
import com.safedb.connection.normalizedTransportMode
import com.safedb.connection.parseConnectionString
import com.safedb.connection.transportCompatibilityWarning
import com.safedb.connection.transportOptionsFor
import com.safedb.connection.transportPresetForLocation
import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.TransportSecurityMode
import com.safedb.model.displayName
import com.safedb.model.validateConnectionDatabase
import com.safedb.model.validateConnectionHost
import com.safedb.service.SafeDbService
import kotlinx.coroutines.CancellationException

private enum class SetupEntryMode {
    Guided,
    Paste,
}

private enum class ReviewAction {
    TestAndSave,
    Edit,
    Cancel,
}

private enum class FailureAction {
    EditAndRetry,
    RetrySame,
    Cancel,
}

internal suspend fun runInteractiveSetup(
    prefill: ResolvedAddFlags,
    flagPassword: String?,
    service: SafeDbService,
    io: CliIo,
    sharesDesktopStore: Boolean,
): Int {
    val p = Prompter(io)
    val existingConnections = service.listConnections()
    prefill.name?.let { ensureUniqueConnectionName(it, existingConnections) }

    val draft =
        if (!prefill.hasConnectionFields) {
            printSetupBanner(p, sharesDesktopStore)
            val guided = {
                promptGuidedDraft(
                    prefill = prefill,
                    flagPassword = flagPassword,
                    existingConnections = existingConnections,
                    p = p,
                    askOptional = true,
                )
            }
            when (promptSetupEntryMode(p)) {
                SetupEntryMode.Paste ->
                    promptPasteDraft(
                        flagName = prefill.name,
                        flagPassword = flagPassword,
                        existingConnections = existingConnections,
                        p = p,
                    ) ?: guided()
                SetupEntryMode.Guided -> guided()
            }
        } else {
            promptGuidedDraft(
                prefill = prefill,
                flagPassword = flagPassword,
                existingConnections = existingConnections,
                p = p,
                askOptional = false,
            )
        }

    return reviewTestAndSave(draft, service, p)
}

private suspend fun reviewTestAndSave(
    draft: SetupDraft,
    service: SafeDbService,
    p: Prompter,
): Int {
    val fetchConnections: suspend () -> List<ConnectionDef> = { service.listConnections() }
    var showReview = true
    while (true) {
        if (showReview) {
            printReviewSummary(draft, p)
            when (promptReviewAction(p)) {
                ReviewAction.TestAndSave -> Unit
                ReviewAction.Edit -> {
                    promptEditField(draft, fetchConnections, p)
                    showReview = true
                    continue
                }
                ReviewAction.Cancel -> throw SetupCanceledException()
            }
        }

        val def = draft.toConnectionDef().also { it.validate().getOrThrow() }
        val latestConnections = service.listConnections()
        if (latestConnections.isNameTaken(def.name)) {
            p.error("A connection named '${def.name}' already exists. Choose a different name.")
            draft.name =
                promptConnectionName(
                    database = draft.database,
                    host = draft.host,
                    existingConnections = latestConnections,
                    p = p,
                )
            showReview = true
            continue
        }

        p.say("")
        p.say(p.style.dim("Testing connection to ${formatHostPort(def.host, def.port)}..."))
        val testError =
            try {
                service.testConnection(def, draft.password)
                null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                error
            }
        if (testError != null) {
            val message = testError.cliErrorMessage()
            p.error("Connection test failed: $message")
            p.say(p.style.dim(failureTip(testError, draft.dialect, draft.transport)))
            when (promptFailureAction(p)) {
                FailureAction.EditAndRetry -> {
                    promptEditField(draft, fetchConnections, p)
                    showReview = true
                }
                FailureAction.RetrySame -> showReview = false
                FailureAction.Cancel -> throw SetupCanceledException()
            }
            continue
        }

        p.say(p.style.success("Connection test succeeded."))
        val created = service.createConnection(def, draft.password)
        p.say("")
        printAddedConnection(created, p.io)
        return 0
    }
}

private fun printSetupBanner(p: Prompter, sharesDesktopStore: Boolean) {
    val storeNote =
        if (sharesDesktopStore) {
            "Windows Credential Manager (shared with the desktop app)"
        } else {
            "owner-only files under your safe-db MCP data directory"
        }
    p.say(p.style.bold("safe-db MCP Setup"))
    p.say("Add a read-only database connection for MCP clients.")
    p.say(
        p.style.dim(
            "Connections are tested before saving. Credentials are stored in $storeNote — never in MCP client config.",
        ),
    )
    p.say("")
}

private fun promptSetupEntryMode(p: Prompter): SetupEntryMode {
    p.say("How would you like to configure this connection?")
    p.say(
        "  ${p.style.accent("1)")} Guided setup — enter connection details step by step ${p.style.dim("(default)")}",
    )
    p.say(
        "  ${p.style.accent("2)")} Paste a connection string — auto-fill from a PostgreSQL, MySQL, SQL Server, Oracle, or Db2 URL",
    )
    return p.menu(
        prompt = "Choice [1]: ",
        options =
            listOf(
                MenuOption(SetupEntryMode.Guided, setOf("guided", "step")),
                MenuOption(SetupEntryMode.Paste, setOf("paste", "url", "string")),
            ),
        default = SetupEntryMode.Guided,
        invalidMessage = "Enter 1 for Guided setup or 2 to paste a connection string.",
    )
}

private fun promptPasteDraft(
    flagName: String?,
    flagPassword: String?,
    existingConnections: List<ConnectionDef>,
    p: Prompter,
): SetupDraft? {
    p.say("")
    p.say(p.style.bold("Paste a connection string"))
    p.say(p.style.dim("Supported formats:"))
    p.say(p.style.dim("  PostgreSQL: postgresql://user:secret@host:5432/db?sslmode=verify-full"))
    p.say(p.style.dim("  MySQL:      mysql://user:secret@host:3306/db?ssl-mode=VERIFY_IDENTITY"))
    p.say(
        p.style.dim(
            "  SQL Server: jdbc:sqlserver://host:1433;databaseName=db;user=u;password=secret",
        ),
    )
    p.say(p.style.dim("  Oracle:     jdbc:oracle:thin:user/secret@//host:1521/service"))
    p.say(p.style.dim("  Db2:        jdbc:db2://host:50000/DB:user=u;password=secret;"))
    p.say(
        p.style.dim(
            "Input is hidden so an embedded secret never appears in terminal history. Press Enter to switch to guided setup.",
        ),
    )

    while (true) {
        val raw = p.readSecret("Connection string (hidden): ")
        if (raw.trim().isEmpty()) {
            p.say(p.style.dim("Switching to guided setup."))
            return null
        }
        val parsed =
            try {
                parseConnectionString(raw, ConnectionUiSurface.McpCli)
            } catch (error: ConnectionStringParseError) {
                p.error(error.message ?: "Could not parse connection string.")
                continue
            } catch (_: Exception) {
                p.error("Could not parse connection string.")
                continue
            }

        val hostError =
            validateConnectionHost(parsed.dialect, parsed.host).exceptionOrNull()?.message
        if (hostError != null) {
            p.error(hostError)
            continue
        }
        val dbError =
            validateConnectionDatabase(
                    parsed.dialect,
                    parsed.database,
                    fieldLabel = databaseFieldName(parsed.dialect),
                )
                .exceptionOrNull()
                ?.message
        if (dbError != null) {
            p.error(dbError)
            continue
        }

        val normalizedMode = normalizedTransportMode(parsed.dialect, parsed.transportSecurity.mode)
        val compatWarning =
            transportCompatibilityWarning(
                parsed.dialect,
                parsed.transportSecurity.mode,
                ConnectionUiSurface.McpCli,
            )
        val walletFromUrl =
            parsed.transportSecurity.oracleWalletLocation?.trim()?.takeIf { it.isNotEmpty() }

        p.say("")
        p.say(
            p.style.success(
                "Parsed ${parsed.dialect.displayName()} connection string: ${parsed.sanitizedInput}",
            ),
        )
        parsed.warnings.forEach { p.warn("Warning: $it") }
        compatWarning?.let { p.warn("Note: $it") }
        warnRemoteDisabledIfNeeded(normalizedMode, parsed.host, p)

        val username = parsed.username.ifBlank { promptUsername(p) }
        val wallet =
            if (requiresOracleWallet(parsed.dialect, normalizedMode)) {
                walletFromUrl ?: promptOracleWallet(p)
            } else {
                null
            }
        val name =
            flagName
                ?: promptConnectionName(
                    database = parsed.database,
                    host = parsed.host,
                    existingConnections = existingConnections,
                    p = p,
                )
        val parsedPassword = parsed.password
        val (password, passwordSource) =
            when {
                flagPassword != null -> flagPassword to PasswordSource.PasswordFile
                parsedPassword != null ->
                    parsedPassword to
                        if (parsedPassword.isEmpty()) PasswordSource.Empty
                        else PasswordSource.ConnectionString
                else -> promptPassword(p)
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

private fun promptGuidedDraft(
    prefill: ResolvedAddFlags,
    flagPassword: String?,
    existingConnections: List<ConnectionDef>,
    p: Prompter,
    askOptional: Boolean,
): SetupDraft {
    val dialect = prefill.dialect ?: promptDialect(p)
    if (prefill.dialect == null) {
        prefill.host?.let { requireValidHostFlag(dialect, it) }
        prefill.database?.let { requireValidDatabaseFlag(dialect, it) }
    }

    val host = prefill.host ?: if (askOptional) promptHost(dialect, "localhost", p) else "localhost"
    val port = prefill.port ?: if (askOptional) promptPort(dialect, p) else defaultPortFor(dialect)
    val database = prefill.database ?: promptDatabase(dialect, p)
    val username = prefill.username ?: promptUsername(p)
    val name =
        prefill.name
            ?: if (askOptional) {
                promptConnectionName(database, host, existingConnections, p)
            } else {
                suggestUniqueName(database, host, existingConnections)
            }

    val transport =
        when {
            prefill.rawTransport != null -> {
                transportCompatibilityWarning(
                        dialect,
                        prefill.rawTransport,
                        ConnectionUiSurface.McpCli,
                    )
                    ?.let { p.warn("Note: $it") }
                val normalized = normalizedTransportMode(dialect, prefill.rawTransport)
                warnRemoteDisabledIfNeeded(normalized, host, p)
                normalized
            }
            askOptional -> promptTransport(dialect, host, defaultMode = null, p)
            else -> prefill.effectiveTransport(dialect, host)
        }

    val wallet =
        if (requiresOracleWallet(dialect, transport)) {
            prefill.oracleWallet ?: promptOracleWallet(p)
        } else {
            if (prefill.oracleWallet != null) {
                p.warn("Note: --oracle-wallet is ignored unless Oracle TCPS transport is enabled.")
            }
            null
        }

    val (password, passwordSource) =
        if (flagPassword != null) {
            flagPassword to PasswordSource.PasswordFile
        } else {
            promptPassword(p)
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

private fun promptDialect(p: Prompter, defaultDialect: Dialect? = null): Dialect {
    p.say("")
    p.say(p.style.bold("Database type:"))
    DIALECTS.forEachIndexed { index, info ->
        val num = "${index + 1})"
        val meta = "(${dialectFlag(info.value)}, default port ${info.defaultPort})"
        p.say("  ${p.style.accent(num)} ${info.label.padEnd(11)} ${p.style.dim(meta)}")
    }
    val prompt =
        if (defaultDialect != null) {
            "Dialect [1-${DIALECTS.size} or name, default ${dialectFlag(defaultDialect)}]: "
        } else {
            "Dialect [1-${DIALECTS.size} or name]: "
        }
    val selected =
        p.menu(
            prompt = prompt,
            options = DIALECTS.map { MenuOption(it.value) },
            default = defaultDialect,
            invalidMessage =
                "Choose 1–${DIALECTS.size} or a dialect name (postgres, mysql, mssql, oracle, db2).",
            parseExtra = ::parseDialectName,
        )
    if (defaultDialect == null || selected != defaultDialect) {
        p.say(p.style.dim("  -> ${selected.displayName()}"))
    }
    return selected
}

private fun promptHost(dialect: Dialect, defaultHost: String, p: Prompter): String {
    p.section("Host", "hostname or IP address, e.g. localhost or db.example.com")
    return p.askString("Host", default = defaultHost) { candidate ->
        validateConnectionHost(dialect, candidate).exceptionOrNull()?.message
    }
}

private fun promptPort(
    dialect: Dialect,
    p: Prompter,
    currentPort: Int = defaultPortFor(dialect),
): Int {
    p.section("Port", "${dialect.displayName()} default: ${defaultPortFor(dialect)}")
    return p.ask("Port [$currentPort]: ") { raw ->
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            Result.success(currentPort)
        } else {
            val parsed = trimmed.toIntOrNull()?.takeIf { it in 1..65535 }
            if (parsed != null) {
                Result.success(parsed)
            } else {
                Result.failure(
                    IllegalArgumentException("Port must be a whole number from 1 to 65535."),
                )
            }
        }
    }
}

private fun promptDatabase(
    dialect: Dialect,
    p: Prompter,
    defaultDatabase: String? = null,
): String {
    val (label, hint) =
        when (dialect) {
            Dialect.Postgres -> "Database" to "database name, e.g. app"
            Dialect.MySql -> "Database" to "database/schema name, e.g. app"
            Dialect.Mssql -> "Database" to "database name, e.g. app"
            Dialect.Oracle ->
                "Service name" to "Oracle Easy Connect service name, e.g. FREEPDB1 or ORCL"
            Dialect.Db2 -> "Database" to "Db2 database or z/OS location name, e.g. SAFEDB"
        }
    p.section(label, hint)
    return p.askString(label, default = defaultDatabase, requiredMessage = "$label is required.") {
        validateConnectionDatabase(dialect, it, fieldLabel = label).exceptionOrNull()?.message
    }
}

private fun promptUsername(p: Prompter, defaultUsername: String? = null): String {
    p.section("Username", "prefer a read-only database user")
    return p.askString(
        "Username",
        default = defaultUsername,
        requiredMessage = "Username is required.",
    )
}

private fun promptConnectionName(
    database: String,
    host: String,
    existingConnections: List<ConnectionDef>,
    p: Prompter,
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
    p.section("Connection name", "display name used by CLI and MCP tools; must be unique$takenNote")
    return p.askString("Name", default = suggested) { candidate ->
        if (existingConnections.isNameTaken(candidate)) {
            "A connection named '$candidate' already exists. Choose a different name."
        } else {
            null
        }
    }
}

private fun promptTransport(
    dialect: Dialect,
    host: String,
    defaultMode: TransportSecurityMode?,
    p: Prompter,
): TransportSecurityMode {
    val local = isLocalHost(host)
    val hostRecommended = transportPresetForLocation(inferLocation(host)).mode
    val preferredMode = defaultMode?.let { normalizedTransportMode(dialect, it) } ?: hostRecommended
    val options = transportOptionsFor(dialect)
    val defaultIndex = options.indexOfFirst { it.value == preferredMode }
    val defaultOption = options[defaultIndex]
    val hostNote =
        if (local) {
            if (defaultMode == null) "local host: disabled default"
            else "local host; keeping current selection on Enter"
        } else {
            "remote host: verify-identity recommended"
        }

    p.section("Transport security (TLS) for ${dialect.displayName()}", hostNote)
    options.forEachIndexed { index, option ->
        val num = "${index + 1})"
        val flag = transportFlag(option.value).padEnd(16)
        val tags = buildList {
            if (option.value == defaultOption.value) add("default")
            if (option.recommended && !local) add("recommended")
        }
        val tagText = if (tags.isEmpty()) "" else " ${p.style.dim("(${tags.joinToString(", ")})")}"
        p.say("  ${p.style.accent(num)} $flag ${option.label}$tagText")
        p.say("     ${p.style.dim(option.description)}")
    }

    val validFlags = options.joinToString(", ") { transportFlag(it.value) }
    val selected =
        p.menu(
            prompt =
                "Transport [1-${options.size} or name, default ${defaultIndex + 1} (${transportFlag(defaultOption.value)})]: ",
            options = options.map { MenuOption(it.value) },
            default = defaultOption.value,
            invalidMessage = "Choose 1–${options.size} or one of: $validFlags.",
            parseExtra = { raw ->
                parseTransportName(raw)?.let { parsed ->
                    transportCompatibilityWarning(dialect, parsed, ConnectionUiSurface.McpCli)
                        ?.let { p.warn("Note: $it") }
                    normalizedTransportMode(dialect, parsed)
                }
            },
        )
    warnRemoteDisabledIfNeeded(selected, host, p)
    return selected
}

private fun warnRemoteDisabledIfNeeded(
    mode: TransportSecurityMode,
    host: String,
    p: Prompter,
) {
    if (mode == TransportSecurityMode.Disabled && !isLocalHost(host)) {
        p.warn(
            "Warning: transport is disabled for a non-local host; traffic will not be encrypted.",
        )
    }
}

private fun promptOracleWallet(p: Prompter, defaultWallet: String? = null): String {
    p.section("Oracle wallet", "absolute path to wallet directory, e.g. /path/to/wallet")
    val trimmedDefault = defaultWallet?.trim()?.takeIf { it.isNotEmpty() }
    return p.askString(
        label = "Oracle wallet",
        default = trimmedDefault,
        requiredMessage = "Oracle wallet location is required when TCPS is enabled.",
    )
}

private fun promptPassword(p: Prompter): Pair<String, PasswordSource> {
    p.say("")
    val password = p.readSecret("Password (input hidden): ")
    val source = if (password.isEmpty()) PasswordSource.Empty else PasswordSource.Entered
    return password to source
}

private fun printReviewSummary(draft: SetupDraft, p: Prompter) {
    p.say("")
    p.say(p.style.bold("Review connection:"))
    p.say("  Name:      ${draft.name}")
    p.say("  Dialect:   ${draft.dialect.displayName()}")
    p.say("  Host:      ${formatHostPort(draft.host, draft.port)}")
    p.say("  ${"${databaseFieldName(draft.dialect)}:".padEnd(10)} ${draft.database}")
    p.say("  Username:  ${draft.username}")
    p.say("  Transport: ${transportDisplay(draft.dialect, draft.transport)}")
    if (draft.requiresOracleWallet) {
        p.say("  Wallet:    ${draft.oracleWallet.orEmpty()}")
    }
    if (draft.driverProperties.isNotEmpty()) {
        p.say("  Params:    ${formatPreservedParamsSummary(draft.driverProperties)}")
    }
    p.say("  Password:  ${passwordSourceLabel(draft.passwordSource)}")
}

private fun promptReviewAction(p: Prompter): ReviewAction {
    while (true) {
        when (p.readLine("Test and save? [Y/n/e(dit)]: ").trim().lowercase()) {
            "",
            "y",
            "yes" -> return ReviewAction.TestAndSave
            "e",
            "edit" -> return ReviewAction.Edit
            "n",
            "no",
            "c",
            "cancel" -> return ReviewAction.Cancel
            else -> p.warn("Enter y to test and save, e to edit a field, or n to cancel.")
        }
    }
}

private fun promptFailureAction(p: Prompter): FailureAction {
    p.say("")
    p.say("What would you like to do?")
    p.say("  ${p.style.accent("1)")} Edit a field and retry ${p.style.dim("(default)")}")
    p.say("  ${p.style.accent("2)")} Retry with the same settings")
    p.say("  ${p.style.accent("3)")} Cancel without saving")
    return p.menu(
        prompt = "Choice [1]: ",
        options =
            listOf(
                MenuOption(FailureAction.EditAndRetry, setOf("edit", "e")),
                MenuOption(FailureAction.RetrySame, setOf("retry", "r")),
                MenuOption(FailureAction.Cancel, setOf("cancel", "c", "q", "quit")),
            ),
        default = FailureAction.EditAndRetry,
        invalidMessage = "Enter 1 to edit, 2 to retry, or 3 to cancel.",
    )
}

private suspend fun promptEditField(
    draft: SetupDraft,
    fetchConnections: suspend () -> List<ConnectionDef>,
    p: Prompter,
) {
    val showWallet = draft.requiresOracleWallet
    val showClearParams = draft.driverProperties.isNotEmpty()
    val availableFields = buildList {
        add(EditField.Done)
        add(EditField.Dialect)
        add(EditField.Host)
        add(EditField.Port)
        add(EditField.Database)
        add(EditField.Username)
        add(EditField.Name)
        add(EditField.Transport)
        add(EditField.Password)
        if (showWallet) add(EditField.OracleWallet)
        if (showClearParams) add(EditField.ClearParams)
    }

    p.say("")
    p.say(p.style.bold("Edit which field?"))
    p.say(
        "  ${p.style.accent("${EditField.Dialect.key})")} Dialect   ${p.style.dim("(${draft.dialect.displayName()})")}",
    )
    p.say(
        "  ${p.style.accent("${EditField.Host.key})")} Host      ${p.style.dim("(${draft.host})")}",
    )
    p.say(
        "  ${p.style.accent("${EditField.Port.key})")} Port      ${p.style.dim("(${draft.port})")}",
    )
    p.say(
        "  ${p.style.accent("${EditField.Database.key})")} ${databaseFieldName(draft.dialect).padEnd(9)} ${p.style.dim("(${draft.database})")}",
    )
    p.say(
        "  ${p.style.accent("${EditField.Username.key})")} Username  ${p.style.dim("(${draft.username})")}",
    )
    p.say(
        "  ${p.style.accent("${EditField.Name.key})")} Name      ${p.style.dim("(${draft.name})")}",
    )
    p.say(
        "  ${p.style.accent("${EditField.Transport.key})")} Transport ${p.style.dim("(${transportFlag(draft.transport)})")}",
    )
    p.say(
        "  ${p.style.accent("${EditField.Password.key})")} Password  ${p.style.dim(passwordSourceLabel(draft.passwordSource))}",
    )
    if (showWallet) {
        p.say(
            "  ${p.style.accent("${EditField.OracleWallet.key})")} Oracle wallet ${p.style.dim("(${draft.oracleWallet.orEmpty()})")}",
        )
    }
    if (showClearParams) {
        p.say(
            "  ${p.style.accent("${EditField.ClearParams.key})")} Clear URL parameters ${p.style.dim("(${draft.driverProperties.size})")}",
        )
    }
    p.say("  ${p.style.accent("${EditField.Done.key})")} Done")

    while (true) {
        val raw = p.readLine("Field [${EditField.Done.key}]: ").trim()
        val field =
            if (raw.isEmpty()) EditField.Done else availableFields.firstOrNull { it.matches(raw) }
        if (field == null) {
            val hint =
                if (showClearParams) {
                    "Choose a field number, ${EditField.ClearParams.key} to clear URL parameters, or ${EditField.Done.key} to return."
                } else {
                    "Choose a field number or ${EditField.Done.key} to return."
                }
            p.warn(hint)
            continue
        }
        when (field) {
            EditField.Done -> return
            EditField.Dialect -> {
                editDialect(draft, p)
                return
            }
            EditField.Host -> {
                draft.host = promptHost(draft.dialect, defaultHost = draft.host, p = p)
                if (draft.transport == TransportSecurityMode.Disabled && !isLocalHost(draft.host)) {
                    p.warn(
                        "Note: transport is currently disabled for a non-local host; consider updating Transport (${EditField.Transport.key}).",
                    )
                }
                return
            }
            EditField.Port -> {
                draft.port = promptPort(draft.dialect, p, currentPort = draft.port)
                return
            }
            EditField.Database -> {
                draft.database = promptDatabase(draft.dialect, p, defaultDatabase = draft.database)
                return
            }
            EditField.Username -> {
                draft.username = promptUsername(p, defaultUsername = draft.username)
                return
            }
            EditField.Name -> {
                draft.name =
                    promptConnectionName(
                        database = draft.database,
                        host = draft.host,
                        existingConnections = fetchConnections(),
                        p = p,
                        currentName = draft.name,
                    )
                return
            }
            EditField.Transport -> {
                draft.transport =
                    promptTransport(
                        dialect = draft.dialect,
                        host = draft.host,
                        defaultMode = draft.transport,
                        p = p,
                    )
                if (draft.requiresOracleWallet) {
                    if (draft.oracleWallet.isNullOrBlank()) {
                        draft.oracleWallet = promptOracleWallet(p)
                    }
                } else {
                    draft.oracleWallet = null
                }
                return
            }
            EditField.Password -> {
                val (password, source) = promptPassword(p)
                draft.password = password
                draft.passwordSource = source
                return
            }
            EditField.OracleWallet -> {
                draft.oracleWallet = promptOracleWallet(p, defaultWallet = draft.oracleWallet)
                return
            }
            EditField.ClearParams -> {
                draft.driverProperties = emptyList()
                p.say(p.style.dim("Cleared URL driver parameters."))
                return
            }
        }
    }
}

private fun editDialect(draft: SetupDraft, p: Prompter) {
    val previousDialect = draft.dialect
    val nextDialect = promptDialect(p, defaultDialect = previousDialect)
    if (nextDialect == previousDialect) return

    val previousDefaultPort = defaultPortFor(previousDialect)
    val nextDefaultPort = defaultPortFor(nextDialect)
    draft.dialect = nextDialect
    if (draft.port == previousDefaultPort) {
        draft.port = nextDefaultPort
        p.say(
            p.style.dim("Updated port to $nextDefaultPort (${nextDialect.displayName()} default)."),
        )
    }

    val compatWarning =
        transportCompatibilityWarning(nextDialect, draft.transport, ConnectionUiSurface.McpCli)
    val normalized = normalizedTransportMode(nextDialect, draft.transport)
    if (normalized != draft.transport) {
        draft.transport = normalized
        compatWarning?.let { p.warn("Note: $it") }
    }

    if (draft.driverProperties.isNotEmpty()) {
        draft.driverProperties = emptyList()
        p.say(p.style.dim("Cleared URL driver parameters after dialect change."))
    }

    if (!draft.requiresOracleWallet) {
        draft.oracleWallet = null
    }

    validateConnectionHost(nextDialect, draft.host).exceptionOrNull()?.message?.let { err ->
        p.warn("Host needs updating for ${nextDialect.displayName()}: $err")
        draft.host = promptHost(nextDialect, defaultHost = "localhost", p = p)
    }
    validateConnectionDatabase(
            nextDialect,
            draft.database,
            fieldLabel = databaseFieldName(nextDialect),
        )
        .exceptionOrNull()
        ?.message
        ?.let { err ->
            p.warn(
                "${databaseFieldName(nextDialect)} needs updating for ${nextDialect.displayName()}: $err",
            )
            draft.database = promptDatabase(nextDialect, p)
        }

    if (draft.requiresOracleWallet && draft.oracleWallet.isNullOrBlank()) {
        draft.oracleWallet = promptOracleWallet(p)
    }
}

private fun transportDisplay(dialect: Dialect, mode: TransportSecurityMode): String {
    val displayed = displayedTransportMode(dialect, mode)
    val label = transportOptionsFor(dialect).first { it.value == displayed }.label
    return "${transportFlag(displayed)} — $label"
}

private fun passwordSourceLabel(source: PasswordSource): String =
    when (source) {
        PasswordSource.Entered -> "(entered)"
        PasswordSource.ConnectionString -> "(from connection string)"
        PasswordSource.PasswordFile -> "(from --password-file)"
        PasswordSource.Empty -> "(empty)"
    }

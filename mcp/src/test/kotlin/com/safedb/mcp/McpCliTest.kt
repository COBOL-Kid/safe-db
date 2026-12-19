package com.safedb.mcp

import com.safedb.model.Dialect
import com.safedb.model.TransportSecurityMode
import com.safedb.secrets.SecretsManager
import com.safedb.service.SafeDbServiceImpl
import com.safedb.store.ConfigStore
import com.safedb.store.QueryStore
import com.safedb.store.SettingsStore
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class McpCliTest {
    @Test
    fun allHelpAliasesSelectHelp() {
        listOf(
                arrayOf("--help"),
                arrayOf("-h"),
                arrayOf("help"),
                arrayOf("--help", "setup"),
                arrayOf("-h", "connections"),
                arrayOf("help", "setup"),
                arrayOf("setup", "--help"),
                arrayOf("setup", "-h"),
                arrayOf("setup", "--dialect", "mysql", "--help"),
                arrayOf("connections", "--help"),
                arrayOf("connections", "-h"),
                arrayOf("connections", "add", "--help"),
                arrayOf("connections", "add", "-h"),
                arrayOf("connections", "list", "--help"),
                arrayOf("connections", "delete", "--help"),
                arrayOf("connections", "delete", "c1", "--help"),
                arrayOf("connections", "test", "--help"),
                arrayOf("connections", "test", "c1", "--help"),
                arrayOf("settings", "--help"),
                arrayOf("settings", "-h"),
                arrayOf("settings", "show", "--help"),
                arrayOf("settings", "risk-gate", "--help"),
                arrayOf("settings", "timeout", "--help"),
                arrayOf("settings", "default-connection", "--help"),
                arrayOf("settings", "default-connection", "c1", "--help"),
                arrayOf("settings", "clear-default-connection", "--help"),
                arrayOf("settings", "block-schema", "--help"),
                arrayOf("settings", "unblock-schema", "--help"),
                arrayOf("recipes", "--help"),
                arrayOf("recipes", "-h"),
                arrayOf("recipes", "list", "--help"),
                arrayOf("recipes", "import", "--help"),
                arrayOf("recipes", "export", "--help"),
            )
            .forEach { args ->
                assertEquals(
                    McpCommand.Help,
                    parseMcpArgs(args),
                    "Expected Help for ${args.toList()}",
                )
            }

        listOf(
                arrayOf("unknown", "--help"),
                arrayOf("connections", "unknown", "--help"),
                arrayOf("settings", "unknown", "--help"),
                arrayOf("recipes", "unknown", "--help"),
            )
            .forEach { args ->
                assertFailsWith<McpCliUsageException>("Expected rejection for ${args.toList()}") {
                    parseMcpArgs(args)
                }
            }
    }

    @Test
    fun versionFlagsSelectVersion() {
        assertEquals(McpCommand.Version, parseMcpArgs(arrayOf("--version")))
        assertEquals(McpCommand.Version, parseMcpArgs(arrayOf("-v")))
    }

    @Test
    fun emptyArgsAreStdioAndSetupIsAdd() {
        assertEquals(McpCommand.Stdio, parseMcpArgs(emptyArray()))
        val setup = parseMcpArgs(arrayOf("setup", "--dialect", "mysql"))
        val add = parseMcpArgs(arrayOf("connections", "add", "--dialect", "mysql"))
        assertTrue(setup is McpCommand.ConnectionsAdd)
        assertTrue(add is McpCommand.ConnectionsAdd)
        assertEquals("mysql", setup.flags.dialect)
        assertEquals("mysql", add.flags.dialect)
    }

    @Test
    fun rejectsPasswordFlag(): Unit {
        val cases =
            listOf(
                arrayOf("setup", "--password", "secret"),
                arrayOf("setup", "--password=secret"),
                arrayOf("setup", "-p", "secret"),
                arrayOf("setup", "-p=secret"),
                arrayOf("connections", "add", "-p=secret"),
                arrayOf("setup", "-p="),
                arrayOf("setup", "--password", "secret", "--help"),
                arrayOf("setup", "--password=secret", "--help"),
                arrayOf("setup", "-p", "secret", "--help"),
                arrayOf("setup", "-p=secret", "-h"),
                arrayOf("setup", "--help", "--password", "secret"),
                arrayOf("connections", "add", "--password", "secret", "--help"),
                arrayOf("setup", "--name", "--password", "--help"),
            )
        cases.forEach { args ->
            val error =
                assertFailsWith<McpCliUsageException>("Expected rejection for ${args.toList()}") {
                    parseMcpArgs(args)
                }
            assertTrue(error.message!!.contains("password-file"))
            assertFalse(error.message!!.contains("secret"))
        }
    }

    @Test
    fun malformedCommandsAndUnknownFlagsAreRejected(): Unit {
        val invalid =
            listOf(
                arrayOf("unknown"),
                arrayOf("connections"),
                arrayOf("connections", "unknown"),
                arrayOf("connections", "list", "extra"),
                arrayOf("connections", "delete"),
                arrayOf("connections", "delete", "--force"),
                arrayOf("setup", "--unknown", "value"),
                arrayOf("setup", "--name"),
                arrayOf("setup", "--name="),
                arrayOf("setup", "--name", ""),
                arrayOf("setup", "--name", "--host", "localhost"),
                arrayOf("setup", "--name", "--host=localhost"),
                arrayOf("setup", "--name", "-p=secret"),
                arrayOf("connections", "add", "--name", "--dialect", "postgres"),
            )

        invalid.forEach { args ->
            assertFailsWith<McpCliUsageException>("Expected rejection for ${args.toList()}") {
                parseMcpArgs(args)
            }
        }

        listOf(
                arrayOf("setup", "--foo") to "Unknown option: --foo",
                arrayOf("setup", "--foo=") to "Unknown option: --foo",
                arrayOf("setup", "--foo=bar") to "Unknown option: --foo",
                arrayOf("setup", "--foo", "bar") to "Unknown option: --foo",
                arrayOf("setup", "--help=1") to "Option --help does not take a value",
                arrayOf("setup", "-h=1") to "Option -h does not take a value",
                arrayOf("setup", "--help=") to "Option --help does not take a value",
                arrayOf("setup", "extra") to MCP_USAGE,
                arrayOf("settings", "default-connection", "c1", "--foo") to "Unknown option: --foo",
                arrayOf("settings", "default-connection", "c1", "--help=1") to
                    "Option --help does not take a value",
                arrayOf("settings", "default-connection", "c1", "-h=1") to
                    "Option -h does not take a value",
                arrayOf("settings", "default-connection", "c1", "extra") to MCP_USAGE,
                arrayOf("--unknown-flag") to "Unknown option: --unknown-flag",
                arrayOf("--version=1") to "Option --version does not take a value",
                arrayOf("-v=1") to "Option -v does not take a value",
                arrayOf("--version", "extra") to MCP_USAGE,
            )
            .forEach { (args, expectedMessage) ->
                val error =
                    assertFailsWith<McpCliUsageException>(
                        "Expected rejection for ${args.toList()}",
                    ) {
                        parseMcpArgs(args)
                    }
                assertEquals(
                    expectedMessage,
                    error.message,
                    "Unexpected message for ${args.toList()}",
                )
            }
    }

    @Test
    fun allowsDashPrefixedNameValuesWhileRejectingMissingFlagValues(): Unit {
        val setup =
            parseMcpArgs(arrayOf("setup", "--name", "-test", "--dialect", "postgres"))
                as McpCommand.ConnectionsAdd
        assertEquals("-test", setup.flags.name)

        val add =
            parseMcpArgs(arrayOf("connections", "add", "--name=-test", "--dialect", "postgres"))
                as McpCommand.ConnectionsAdd
        assertEquals("-test", add.flags.name)

        val helpValueEquals =
            parseMcpArgs(arrayOf("setup", "--name=-h", "--dialect", "postgres"))
                as McpCommand.ConnectionsAdd
        assertEquals("-h", helpValueEquals.flags.name)

        val helpValueSpace =
            parseMcpArgs(arrayOf("setup", "--name", "-h")) as McpCommand.ConnectionsAdd
        assertEquals("-h", helpValueSpace.flags.name)

        val helpValueWithDialect =
            parseMcpArgs(arrayOf("setup", "--name", "-h", "--dialect", "postgres"))
                as McpCommand.ConnectionsAdd
        assertEquals("-h", helpValueWithDialect.flags.name)
        assertEquals("postgres", helpValueWithDialect.flags.dialect)

        val longHelpValueSpace =
            parseMcpArgs(arrayOf("setup", "--name", "--help")) as McpCommand.ConnectionsAdd
        assertEquals("--help", longHelpValueSpace.flags.name)

        val addHelpValueSpace =
            parseMcpArgs(arrayOf("connections", "add", "--name", "-h")) as McpCommand.ConnectionsAdd
        assertEquals("-h", addHelpValueSpace.flags.name)

        assertEquals(
            McpCommand.Help,
            parseMcpArgs(arrayOf("setup", "--name", "-h", "--help")),
        )
        assertEquals(
            McpCommand.Help,
            parseMcpArgs(arrayOf("setup", "--dialect=mysql", "--help")),
        )
        assertEquals(
            McpCommand.Help,
            parseMcpArgs(arrayOf("setup", "--name", "", "--help")),
        )

        listOf(
                arrayOf("setup", "--name", "--host", "localhost"),
                arrayOf("setup", "--name", "--host=localhost"),
            )
            .forEach { args ->
                val error = assertFailsWith<McpCliUsageException> { parseMcpArgs(args) }
                assertEquals("Missing value for --name", error.message)
            }
    }

    @Test
    fun invalidPortFlagsAreRejected() {
        listOf("0", "65536", "not-a-port").forEach { port ->
            val error =
                assertFailsWith<McpCliUsageException> {
                    parseMcpArgs(arrayOf("setup", "--port", port))
                }
            assertEquals("Invalid --port", error.message)
        }
    }

    @Test
    fun executeMcpCommandFallsBackToExceptionClassNameWhenMessageIsNullOrBlank() = runBlocking {
        for (error in
            listOf(
                IllegalStateException(),
                IllegalStateException(""),
                IllegalStateException("   "),
                RuntimeException("\t\n"),
            )) {
            val io = BufferCliIo()
            val service =
                object : RecordingSafeDbService() {
                    override suspend fun listConnections(): List<com.safedb.model.ConnectionDef> =
                        throw error
                }
            assertEquals(
                1,
                executeMcpCommand(McpCommand.ConnectionsList, service, io, tty = false),
            )
            assertEquals("safe-db-mcp: ${error.javaClass.name}\n", io.stderr.toString())
        }
    }

    @Test
    fun invalidTransportExits2WithoutSaving() = runBlocking {
        withTempDir { directory ->
            val passwordFile = writeOwnerOnlyPasswordFile(directory, "secret")
            val command =
                parseMcpArgs(
                    validNonInteractiveAddArgs(passwordFile) +
                        arrayOf("--transport", "opportunistic"),
                )
            val service = RecordingSafeDbService()
            val io = BufferCliIo()

            assertEquals(2, executeMcpCommand(command, service, io, tty = false, envBackend = null))
            assertTrue(service.connections.isEmpty())
            assertTrue(io.stderr.toString().contains("Unknown transport 'opportunistic'"))
            assertFalse(io.stderr.toString().contains("secret"))
        }
    }

    @Test
    fun addWithFlagsTestsThenSaves() = runBlocking {
        withTempDir { directory ->
            val passwordFile = writeOwnerOnlyPasswordFile(directory, "hunter2\n")
            val service = RecordingSafeDbService()
            val io = BufferCliIo()
            val command =
                parseMcpArgs(
                    arrayOf(
                        "connections",
                        "add",
                        "--name",
                        "Tailscale mysql",
                        "--dialect",
                        "mysql",
                        "--host",
                        "db.example",
                        "--port",
                        "3306",
                        "--database",
                        "app",
                        "--username",
                        "readonly",
                        "--transport",
                        "disabled",
                        "--password-file",
                        passwordFile.toString(),
                    ),
                )

            assertEquals(0, executeMcpCommand(command, service, io, tty = false, envBackend = null))
            assertEquals(1, service.connections.size)
            val def = service.connections.single()
            assertEquals("Tailscale mysql", def.name)
            assertEquals(Dialect.MySql, def.dialect)
            assertEquals("db.example", def.host)
            assertEquals(3306, def.port)
            assertEquals("app", def.database)
            assertEquals("readonly", def.username)
            assertEquals(TransportSecurityMode.Disabled, def.transportSecurity.mode)
            assertEquals("hunter2", service.passwords[def.id])
            assertEquals(def to "hunter2", service.tested)
            assertTrue(io.stdout.toString().contains("Added connection ${def.id}"))
            assertFalse(io.stdout.toString().contains("hunter2"))
        }
    }

    @Test
    fun addDoesNotSaveWhenTestFails() = runBlocking {
        withTempDir { directory ->
            val passwordFile = writeOwnerOnlyPasswordFile(directory, "secret")
            val service = RecordingSafeDbService().apply { testError = "connection refused" }
            val io = BufferCliIo()
            val command =
                parseMcpArgs(
                    arrayOf(
                        "setup",
                        "--dialect",
                        "postgres",
                        "--database",
                        "app",
                        "--username",
                        "readonly",
                        "--transport",
                        "disabled",
                        "--password-file",
                        passwordFile.toString(),
                    ),
                )

            assertEquals(1, executeMcpCommand(command, service, io, tty = false, envBackend = null))
            assertTrue(service.connections.isEmpty())
            assertTrue(io.stderr.toString().contains("connection refused"))
        }
    }

    @Test
    fun nonTtyAddWithoutPasswordFileExits2() = runBlocking {
        val io = BufferCliIo()
        val command =
            parseMcpArgs(
                arrayOf(
                    "setup",
                    "--dialect",
                    "postgres",
                    "--database",
                    "app",
                    "--username",
                    "readonly",
                ),
            )
        assertEquals(
            2,
            executeMcpCommand(
                command,
                RecordingSafeDbService(),
                io,
                tty = false,
                envBackend = null,
            ),
        )
        assertTrue(io.stderr.toString().contains("--password-file"))
    }

    @Test
    fun interactiveEofCancelsWithoutSaving() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo { eofAt("Choice [1]: ") }
        assertEquals(
            130,
            executeMcpCommand(
                parseMcpArgs(arrayOf("setup")),
                service,
                io,
                tty = true,
                envBackend = null,
            ),
        )
        io.assertExhausted()
        assertTrue(service.connections.isEmpty())
        assertEquals(null, service.tested)
        assertTrue(io.stdout.toString().endsWith("\n"))
        assertEquals("Setup canceled; nothing was saved.\n", io.stderr.toString())
        assertFalse(io.stdout.toString().contains("Password", ignoreCase = true))
        assertFalse(io.stderr.toString().contains("Password", ignoreCase = true))

        val passwordIo = ScriptedCliIo { secretEofAt("Password (input hidden): ") }
        val passwordService = RecordingSafeDbService()
        val command =
            parseMcpArgs(
                arrayOf(
                    "setup",
                    "--name",
                    "Demo",
                    "--dialect",
                    "postgres",
                    "--host",
                    "localhost",
                    "--port",
                    "5432",
                    "--database",
                    "app",
                    "--username",
                    "readonly",
                    "--transport",
                    "disabled",
                ),
            )
        assertEquals(
            130,
            executeMcpCommand(command, passwordService, passwordIo, tty = true, envBackend = null),
        )
        passwordIo.assertExhausted()
        assertTrue(passwordService.connections.isEmpty())
        assertEquals(null, passwordService.tested)
        assertTrue(passwordIo.stdout.toString().endsWith("\n"))
        assertEquals("Setup canceled; nothing was saved.\n", passwordIo.stderr.toString())
    }

    @Test
    fun interactiveAddWithFlagsTestsThenSavesWithoutLeakingPassword() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo {
            secret("Password (input hidden): ", "tty-secret")
            "Test and save?" answers ""
        }
        val command =
            parseMcpArgs(
                arrayOf(
                    "setup",
                    "--name",
                    "Interactive mysql",
                    "--dialect",
                    "mysql",
                    "--host",
                    "db.example",
                    "--port",
                    "3306",
                    "--database",
                    "app",
                    "--username",
                    "readonly",
                    "--transport",
                    "disabled",
                ),
            )

        assertEquals(0, executeMcpCommand(command, service, io, tty = true, envBackend = null))
        io.assertExhausted()
        assertEquals(1, service.connections.size)
        val def = service.connections.single()
        assertEquals("Interactive mysql", def.name)
        assertEquals(def to "tty-secret", service.tested)
        assertEquals("tty-secret", service.passwords[def.id])
        assertTrue(io.stdout.toString().contains("Added connection ${def.id}"))
        assertFalse(io.stdout.toString().contains("tty-secret"))
        assertFalse(io.stderr.toString().contains("tty-secret"))
    }

    @Test
    fun invalidDialectExits2() = runBlocking {
        val service = RecordingSafeDbService()
        val io = BufferCliIo()
        val command =
            parseMcpArgs(
                arrayOf(
                    "setup",
                    "--dialect",
                    "sqlite",
                    "--database",
                    "app",
                    "--username",
                    "readonly",
                ),
            )
        assertEquals(2, executeMcpCommand(command, service, io, tty = false, envBackend = null))
        assertTrue(service.connections.isEmpty())
        assertTrue(io.stderr.toString().contains("Unknown dialect 'sqlite'"))
    }

    @Test
    fun oracleSecureTransportRequiresWallet() = runBlocking {
        withTempDir { directory ->
            val passwordFile = writeOwnerOnlyPasswordFile(directory, "oracle-secret")
            val service = RecordingSafeDbService()
            val io = BufferCliIo()
            val secure =
                parseMcpArgs(
                    validNonInteractiveAddArgs(passwordFile, dialect = "oracle") +
                        arrayOf("--transport", "verify-identity"),
                )

            assertEquals(2, executeMcpCommand(secure, service, io, tty = false, envBackend = null))
            assertTrue(service.connections.isEmpty())
            assertTrue(io.stderr.toString().contains("--oracle-wallet"))
            assertFalse(io.stderr.toString().contains("oracle-secret"))

            val disabledIo = BufferCliIo()
            val disabled =
                parseMcpArgs(
                    validNonInteractiveAddArgs(passwordFile, dialect = "oracle") +
                        arrayOf("--transport", "disabled"),
                )
            assertEquals(
                0,
                executeMcpCommand(disabled, service, disabledIo, tty = false, envBackend = null),
            )
            assertEquals(null, service.connections.single().transportSecurity.oracleWalletLocation)
        }
    }

    @Test
    fun oracleSecureTransportSavesWalletLocation() = runBlocking {
        withTempDir { directory ->
            val passwordFile = writeOwnerOnlyPasswordFile(directory, "oracle-secret")
            val service = RecordingSafeDbService()
            val io = BufferCliIo()
            val command =
                parseMcpArgs(
                    validNonInteractiveAddArgs(passwordFile, dialect = "oracle") +
                        arrayOf("--transport", "verify-identity", "--oracle-wallet", "/abs/path"),
                )

            assertEquals(0, executeMcpCommand(command, service, io, tty = false, envBackend = null))
            val saved = service.connections.single()
            assertEquals("/abs/path", saved.transportSecurity.oracleWalletLocation)
            assertEquals(TransportSecurityMode.VerifyIdentity, saved.transportSecurity.mode)
            assertFalse(io.stdout.toString().contains("oracle-secret"))
            assertFalse(io.stderr.toString().contains("oracle-secret"))
        }
    }

    @Test
    fun db2AddDefaultsToPort50000WithoutWallet() = runBlocking {
        withTempDir { directory ->
            val passwordFile = writeOwnerOnlyPasswordFile(directory, "db2-secret")
            val service = RecordingSafeDbService()
            val io = BufferCliIo()
            val command = parseMcpArgs(validNonInteractiveAddArgs(passwordFile, dialect = "db2"))

            assertEquals(0, executeMcpCommand(command, service, io, tty = false, envBackend = null))
            val saved = service.connections.single()
            assertEquals(Dialect.Db2, saved.dialect)
            assertEquals(50000, saved.port)
            assertEquals(null, saved.transportSecurity.oracleWalletLocation)
            assertFalse(io.stdout.toString().contains("db2-secret"))

            val secureIo = BufferCliIo()
            val secure =
                parseMcpArgs(
                    validNonInteractiveAddArgs(passwordFile, dialect = "db2") +
                        arrayOf("--transport", "verify-identity"),
                )
            assertEquals(
                0,
                executeMcpCommand(
                    secure,
                    RecordingSafeDbService(),
                    secureIo,
                    tty = false,
                    envBackend = null,
                ),
            )
        }
    }

    @Test
    fun nonInteractiveAddUsesDocumentedDefaults() = runBlocking {
        withTempDir { directory ->
            val passwordFile = writeOwnerOnlyPasswordFile(directory, "default-secret")
            val service = RecordingSafeDbService()
            val io = BufferCliIo()
            val command =
                parseMcpArgs(
                    arrayOf(
                        "setup",
                        "--dialect",
                        "mysql",
                        "--database",
                        "inventory",
                        "--username",
                        "reader",
                        "--password-file",
                        passwordFile.toString(),
                    ),
                )

            assertEquals(0, executeMcpCommand(command, service, io, tty = false, envBackend = null))
            val saved = service.connections.single()
            assertEquals("inventory", saved.name)
            assertEquals("localhost", saved.host)
            assertEquals(3306, saved.port)
            assertEquals(TransportSecurityMode.Disabled, saved.transportSecurity.mode)
            assertFalse(io.stdout.toString().contains("default-secret"))
        }
    }

    @Test
    fun nonInteractiveRemoteAddDefaultsToVerifyIdentity() = runBlocking {
        withTempDir { directory ->
            val passwordFile = writeOwnerOnlyPasswordFile(directory, "remote-secret")
            val service = RecordingSafeDbService()
            val io = BufferCliIo()
            val command =
                parseMcpArgs(
                    arrayOf(
                        "setup",
                        "--host",
                        "db.example.com",
                        "--dialect",
                        "postgres",
                        "--database",
                        "app",
                        "--username",
                        "readonly",
                        "--password-file",
                        passwordFile.toString(),
                    ),
                )

            assertEquals(0, executeMcpCommand(command, service, io, tty = false, envBackend = null))
            val saved = service.connections.single()
            assertEquals("db.example.com", saved.host)
            assertEquals(TransportSecurityMode.VerifyIdentity, saved.transportSecurity.mode)
            assertFalse(io.stdout.toString().contains("remote-secret"))
            assertFalse(io.stderr.toString().contains("remote-secret"))
        }
    }

    @Test
    fun unsafePasswordFileErrorsDoNotLeakSecrets() = runBlocking {
        withTempDir { directory ->
            val multiline =
                writeOwnerOnlyPasswordFile(directory, "top-secret-value\nunexpected-second-line")
            val multilineIo = BufferCliIo()
            val multilineCommand = parseMcpArgs(validNonInteractiveAddArgs(multiline))

            assertEquals(
                2,
                executeMcpCommand(
                    multilineCommand,
                    RecordingSafeDbService(),
                    multilineIo,
                    tty = false,
                    envBackend = null,
                ),
            )
            assertTrue(multilineIo.stderr.toString().contains("exactly one line"))
            assertFalse(multilineIo.stderr.toString().contains("top-secret-value"))

            if (Files.getFileStore(directory).supportsFileAttributeView("posix")) {
                val exposed = directory.resolve("exposed-password.txt")
                Files.writeString(exposed, "permission-secret")
                Files.setPosixFilePermissions(exposed, PosixFilePermissions.fromString("rw-r--r--"))
                val permissionsIo = BufferCliIo()
                val permissionsCommand = parseMcpArgs(validNonInteractiveAddArgs(exposed))

                assertEquals(
                    2,
                    executeMcpCommand(
                        permissionsCommand,
                        RecordingSafeDbService(),
                        permissionsIo,
                        tty = false,
                        envBackend = null,
                    ),
                )
                assertTrue(permissionsIo.stderr.toString().contains("owner-only"))
                assertFalse(permissionsIo.stderr.toString().contains("permission-secret"))
            }
        }
    }

    @Test
    fun listAndDeleteServiceFailuresExit1() = runBlocking {
        val listIo = BufferCliIo()
        val listService =
            object : RecordingSafeDbService() {
                override suspend fun listConnections() = error("store read failed")
            }
        assertEquals(
            1,
            executeMcpCommand(McpCommand.ConnectionsList, listService, listIo, tty = false),
        )
        assertTrue(listIo.stderr.toString().contains("safe-db-mcp: store read failed"))

        val deleteIo = BufferCliIo()
        val deleteService =
            object : RecordingSafeDbService() {
                override suspend fun deleteConnection(id: String) {
                    error("store write failed")
                }
            }
        deleteService.connections += sampleMcpConnection()
        assertEquals(
            1,
            executeMcpCommand(
                McpCommand.ConnectionsDelete("c1"),
                deleteService,
                deleteIo,
                tty = false,
            ),
        )
        assertTrue(deleteIo.stderr.toString().contains("safe-db-mcp: store write failed"))
    }

    @Test
    fun listAndDeleteRoundTrip() = runBlocking {
        val service = RecordingSafeDbService()
        service.connections += sampleMcpConnection()
        val io = BufferCliIo()

        assertEquals(0, executeMcpCommand(McpCommand.ConnectionsList, service, io, tty = false))
        assertTrue(io.stdout.toString().contains("c1"))
        assertTrue(io.stdout.toString().contains("Demo"))
        assertFalse(io.stdout.toString().contains("readonly"))

        assertEquals(
            0,
            executeMcpCommand(McpCommand.ConnectionsDelete("c1"), service, io, tty = false),
        )
        assertTrue(service.connections.isEmpty())
        assertEquals(
            1,
            executeMcpCommand(McpCommand.ConnectionsDelete("c1"), service, io, tty = false),
        )
    }

    @Test
    fun addPersistsThroughFileStore() = runBlocking {
        withTempDir { directory ->
            val passwordFile = writeOwnerOnlyPasswordFile(directory, "stored-secret")
            SecretsManager.initFileStore(directory.resolve("credentials"))
            val inner =
                SafeDbServiceImpl(
                    configStore = ConfigStore.new(directory),
                    queryStore = QueryStore.new(directory),
                    settingsStore = SettingsStore.new(directory),
                )
            val service =
                object : RecordingSafeDbService() {
                    override suspend fun createConnection(
                        def: com.safedb.model.ConnectionDef,
                        password: String,
                    ) = inner.createConnection(def, password)

                    override suspend fun listConnections() = inner.listConnections()
                }
            val io = BufferCliIo()
            val command =
                parseMcpArgs(
                    arrayOf(
                        "setup",
                        "--name",
                        "File store",
                        "--dialect",
                        "postgres",
                        "--database",
                        "app",
                        "--username",
                        "readonly",
                        "--transport",
                        "disabled",
                        "--password-file",
                        passwordFile.toString(),
                    ),
                )

            try {
                assertEquals(
                    0,
                    executeMcpCommand(command, service, io, tty = false, envBackend = null),
                )
                val saved = inner.listConnections().single()
                assertEquals("File store", saved.name)
                assertEquals(
                    "stored-secret",
                    SecretsManager.passwordForDefinition(saved).getOrThrow(),
                )
                assertFalse(
                    Files.readString(directory.resolve("connections.json"))
                        .contains("stored-secret"),
                )
            } finally {
                SecretsManager.initStore("disabled")
            }
        }
    }

    @Test
    fun interactiveTtySetupAndConnectionsCliCommandsWorkEndToEnd() = runBlocking {
        assertEquals(
            McpCommand.ConnectionsList,
            parseMcpArgs(arrayOf("connections", "list")),
        )
        assertEquals(
            McpCommand.ConnectionsDelete("c1"),
            parseMcpArgs(arrayOf("connections", "delete", "c1")),
        )

        val emptyIo = BufferCliIo()
        assertEquals(
            0,
            executeMcpCommand(
                McpCommand.ConnectionsList,
                RecordingSafeDbService(),
                emptyIo,
                tty = false,
            ),
        )
        assertEquals("No connections.\n", emptyIo.stdout.toString())

        // Interactive TTY setup: entry mode default, blank retry before valid dialect, default
        // remote transport, empty name -> database, confirm review
        val ttyIo = ScriptedCliIo {
            "Choice [1]: " answers ""
            "Dialect [1-5 or name]: " answers "   "
            "Dialect [1-5 or name]: " answers "mssql"
            "Host [localhost]: " answers "db.example.com"
            "Port [1433]: " answers "1433"
            "Database: " answers "warehouse"
            "Username: " answers "etl"
            "Name [warehouse]: " answers ""
            "Transport [" answers ""
            secret("Password (input hidden): ", "tty-secret")
            "Test and save?" answers ""
        }
        val ttyService = RecordingSafeDbService()
        assertEquals(
            0,
            executeMcpCommand(
                parseMcpArgs(arrayOf("setup")),
                ttyService,
                ttyIo,
                tty = true,
                envBackend = null,
            ),
        )
        ttyIo.assertExhausted()
        val saved = ttyService.connections.single()
        assertEquals(Dialect.Mssql, saved.dialect)
        assertEquals("db.example.com", saved.host)
        assertEquals(1433, saved.port)
        assertEquals("warehouse", saved.database)
        assertEquals("warehouse", saved.name)
        assertEquals("etl", saved.username)
        assertEquals(TransportSecurityMode.VerifyIdentity, saved.transportSecurity.mode)
        assertEquals("tty-secret", ttyService.tested?.second)
        assertFalse(ttyIo.stdout.toString().contains("tty-secret"))

        // Invalid interactive port re-prompts inline instead of aborting
        val badPortIo = ScriptedCliIo {
            "Choice [1]: " answers ""
            "Dialect [1-5 or name]: " answers "postgres"
            "Host [localhost]: " answers "localhost"
            "Port [5432]: " answers "not-a-port"
            "Port [5432]: " answers "5432"
            "Database: " answers "app"
            "Username: " answers "readonly"
            "Name [app]: " answers ""
            "Transport [" answers ""
            secret("Password (input hidden): ", "reprompt-secret")
            "Test and save?" answers ""
        }
        val badPortService = RecordingSafeDbService()
        assertEquals(
            0,
            executeMcpCommand(
                parseMcpArgs(arrayOf("setup")),
                badPortService,
                badPortIo,
                tty = true,
                envBackend = null,
            ),
        )
        badPortIo.assertExhausted()
        assertTrue(
            badPortIo.stdout.toString().contains("Port must be a whole number from 1 to 65535."),
        )
        assertEquals(5432, badPortService.connections.single().port)
    }

    @Test
    fun completeFlagsWithPasswordFileRunNonInteractivelyEvenOnTty() = runBlocking {
        withTempDir { directory ->
            val passwordFile = writeOwnerOnlyPasswordFile(directory, "tty-file-secret")
            val service = RecordingSafeDbService()
            val io = BufferCliIo()
            val command =
                parseMcpArgs(
                    arrayOf(
                        "setup",
                        "--dialect",
                        "mysql",
                        "--database",
                        "app",
                        "--username",
                        "readonly",
                        "--password-file",
                        passwordFile.toString(),
                    ),
                )

            assertEquals(0, executeMcpCommand(command, service, io, tty = true, envBackend = null))
            val saved = service.connections.single()
            assertEquals(Dialect.MySql, saved.dialect)
            assertEquals("localhost", saved.host)
            assertEquals(3306, saved.port)
            assertEquals("app", saved.database)
            assertEquals("readonly", saved.username)
            assertEquals(TransportSecurityMode.Disabled, saved.transportSecurity.mode)
            assertEquals("tty-file-secret", service.passwords[saved.id])
            assertTrue(io.prompts.isEmpty())
            assertTrue(io.passwordPrompts.isEmpty())

            val failingService = RecordingSafeDbService().apply { testError = "connection refused" }
            val failingIo = BufferCliIo()
            assertEquals(
                1,
                executeMcpCommand(
                    command,
                    failingService,
                    failingIo,
                    tty = true,
                    envBackend = null,
                ),
            )
            assertTrue(failingService.connections.isEmpty())
            assertTrue(failingIo.prompts.isEmpty())
            assertTrue(failingIo.stderr.toString().contains("connection refused"))

            // Oracle with secure transport and no --oracle-wallet prompts wallet and reviews
            val oracleService = RecordingSafeDbService()
            val oracleIo = ScriptedCliIo {
                "Oracle wallet: " answers "/wallets/ora"
                "Test and save?" answers "y"
            }
            val oracleCommand =
                parseMcpArgs(
                    arrayOf(
                        "setup",
                        "--dialect",
                        "oracle",
                        "--host",
                        "db.oracle.com",
                        "--database",
                        "FREEPDB1",
                        "--username",
                        "scott",
                        "--transport",
                        "verify-identity",
                        "--password-file",
                        passwordFile.toString(),
                    ),
                )
            assertEquals(
                0,
                executeMcpCommand(
                    oracleCommand,
                    oracleService,
                    oracleIo,
                    tty = true,
                    envBackend = null,
                ),
            )
            oracleIo.assertExhausted()
            assertEquals(
                "/wallets/ora",
                oracleService.connections.single().transportSecurity.oracleWalletLocation,
            )
            assertEquals("tty-file-secret", oracleService.passwords.values.single())
        }
    }

    @Test
    fun invalidPasswordFileOnTtyFailsFastBeforeAnyPrompts() = runBlocking {
        val service = RecordingSafeDbService()
        val io = BufferCliIo()
        val command = parseMcpArgs(arrayOf("setup", "--password-file", "relative/bad.pw"))

        assertEquals(2, executeMcpCommand(command, service, io, tty = true, envBackend = null))
        assertTrue(io.prompts.isEmpty())
        assertTrue(io.passwordPrompts.isEmpty())
        assertEquals("", io.stdout.toString())
        assertTrue(io.stderr.toString().contains("must be absolute"))
        assertTrue(service.connections.isEmpty())
    }

    @Test
    fun flagAliasesAndTransportNormalizationWorkNonInteractively() = runBlocking {
        withTempDir { directory ->
            val passwordFile = writeOwnerOnlyPasswordFile(directory, "alias-secret")

            val pgService = RecordingSafeDbService()
            val pgCmd =
                parseMcpArgs(
                    arrayOf(
                        "setup",
                        "--dialect",
                        "pg",
                        "--host",
                        "db.example.com",
                        "--database",
                        "app",
                        "--username",
                        "readonly",
                        "--transport",
                        "require",
                        "--password-file",
                        passwordFile.toString(),
                    ),
                )
            assertEquals(
                0,
                executeMcpCommand(pgCmd, pgService, BufferCliIo(), tty = false, envBackend = null),
            )
            assertEquals(Dialect.Postgres, pgService.connections.single().dialect)
            assertEquals(
                TransportSecurityMode.EncryptOnly,
                pgService.connections.single().transportSecurity.mode,
            )

            val mssqlService = RecordingSafeDbService()
            val mssqlCmd =
                parseMcpArgs(
                    arrayOf(
                        "setup",
                        "--dialect",
                        "sqlserver",
                        "--database",
                        "app",
                        "--username",
                        "sa",
                        "--transport",
                        "verify_ca",
                        "--password-file",
                        passwordFile.toString(),
                    ),
                )
            assertEquals(
                0,
                executeMcpCommand(
                    mssqlCmd,
                    mssqlService,
                    BufferCliIo(),
                    tty = false,
                    envBackend = null,
                ),
            )
            assertEquals(Dialect.Mssql, mssqlService.connections.single().dialect)
            assertEquals(
                TransportSecurityMode.VerifyIdentity,
                mssqlService.connections.single().transportSecurity.mode,
            )

            val oracleService = RecordingSafeDbService()
            val oracleCmd =
                parseMcpArgs(
                    arrayOf(
                        "setup",
                        "--dialect",
                        "oracledb",
                        "--database",
                        "FREEPDB1",
                        "--username",
                        "scott",
                        "--transport",
                        "encrypt-only",
                        "--oracle-wallet",
                        "/w",
                        "--password-file",
                        passwordFile.toString(),
                    ),
                )
            assertEquals(
                0,
                executeMcpCommand(
                    oracleCmd,
                    oracleService,
                    BufferCliIo(),
                    tty = false,
                    envBackend = null,
                ),
            )
            assertEquals(Dialect.Oracle, oracleService.connections.single().dialect)
            assertEquals(
                TransportSecurityMode.VerifyCa,
                oracleService.connections.single().transportSecurity.mode,
            )

            val badHostIo = BufferCliIo()
            val badHostCmd =
                parseMcpArgs(
                    arrayOf(
                        "setup",
                        "--dialect",
                        "postgres",
                        "--host",
                        "bad host",
                        "--database",
                        "app",
                        "--username",
                        "readonly",
                        "--password-file",
                        passwordFile.toString(),
                    ),
                )
            assertEquals(
                2,
                executeMcpCommand(
                    badHostCmd,
                    RecordingSafeDbService(),
                    badHostIo,
                    tty = false,
                    envBackend = null,
                ),
            )
            assertTrue(badHostIo.stderr.toString().contains("Invalid --host"))
        }
    }
}

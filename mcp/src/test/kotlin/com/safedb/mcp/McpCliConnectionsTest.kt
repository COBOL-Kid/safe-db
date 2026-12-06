package com.safedb.mcp

import com.safedb.model.ConnectionDef
import com.safedb.model.Settings
import com.safedb.secrets.ENV_BACKEND
import com.safedb.secrets.SecretsManager
import com.safedb.store.ConfigStore
import com.safedb.store.SettingsStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class McpCliConnectionsTest {
    @Test
    fun connectionsTestSingleConnectionPassesWithoutPassword() = runBlocking {
        val service = RecordingSafeDbService()
        service.connections += sampleMcpConnection()
        val io = BufferCliIo()

        assertEquals(
            0,
            executeMcpCommand(McpCommand.ConnectionsTest("c1"), service, io, tty = false),
        )
        assertEquals("c1", service.tested?.first?.id)
        assertEquals(null, service.tested?.second)
        assertEquals("OK c1  Demo  Postgres  app\n", io.stdout.toString())
        assertEquals("", io.stderr.toString())
    }

    @Test
    fun connectionsTestSingleConnectionFailureExits1() = runBlocking {
        val service = RecordingSafeDbService().apply { testError = "connection refused" }
        service.connections += sampleMcpConnection()
        val io = BufferCliIo()

        assertEquals(
            1,
            executeMcpCommand(McpCommand.ConnectionsTest("c1"), service, io, tty = false),
        )
        assertEquals("FAIL c1  Demo: connection refused\n", io.stderr.toString())
        assertEquals("", io.stdout.toString())
    }

    @Test
    fun connectionsTestFallsBackToExceptionClassNameWhenMessageIsNullOrBlank() = runBlocking {
        for (error in
            listOf(
                IllegalStateException(),
                IllegalStateException(""),
                IllegalStateException("   "),
            )) {
            val service =
                object : RecordingSafeDbService() {
                    override suspend fun testConnection(
                        def: ConnectionDef,
                        password: String?,
                    ): String = throw error
                }
            service.connections += sampleMcpConnection()
            val io = BufferCliIo()
            assertEquals(
                1,
                executeMcpCommand(McpCommand.ConnectionsTest("c1"), service, io, tty = false),
            )
            assertEquals("FAIL c1  Demo: ${error.javaClass.name}\n", io.stderr.toString())
        }
    }

    @Test
    fun connectionsTestUnknownIdExits1() = runBlocking {
        val service = RecordingSafeDbService()
        service.connections += sampleMcpConnection()
        val io = BufferCliIo()

        assertEquals(
            1,
            executeMcpCommand(McpCommand.ConnectionsTest("missing"), service, io, tty = false),
        )
        assertEquals("safe-db-mcp: connection not found: missing\n", io.stderr.toString())
        assertEquals(null, service.tested)
    }

    @Test
    fun connectionsTestWithoutIdCoversAllConnections() = runBlocking {
        val emptyIo = BufferCliIo()
        assertEquals(
            0,
            executeMcpCommand(
                McpCommand.ConnectionsTest(null),
                RecordingSafeDbService(),
                emptyIo,
                tty = false,
            ),
        )
        assertEquals("No connections.\n", emptyIo.stdout.toString())

        val service = RecordingSafeDbService()
        service.connections += sampleMcpConnection()
        service.connections += sampleMcpConnection(id = "c2", name = "Reporting", database = "dw")
        val okIo = BufferCliIo()
        assertEquals(
            0,
            executeMcpCommand(McpCommand.ConnectionsTest(null), service, okIo, tty = false),
        )
        assertEquals(
            "OK c1  Demo  Postgres  app\nOK c2  Reporting  Postgres  dw\n",
            okIo.stdout.toString(),
        )
        assertEquals("", okIo.stderr.toString())
    }

    @Test
    fun connectionsTestWithoutIdReportsPartialFailure() = runBlocking {
        val service =
            object : RecordingSafeDbService() {
                override suspend fun testConnection(def: ConnectionDef, password: String?): String {
                    if (def.id == "c2") error("timed out")
                    return "ok"
                }
            }
        service.connections += sampleMcpConnection()
        service.connections += sampleMcpConnection(id = "c2", name = "Reporting")
        val io = BufferCliIo()

        assertEquals(
            1,
            executeMcpCommand(McpCommand.ConnectionsTest(null), service, io, tty = false),
        )
        assertEquals("OK c1  Demo  Postgres  app\n", io.stdout.toString())
        assertEquals("FAIL c2  Reporting: timed out\n", io.stderr.toString())
    }

    @Test
    fun addRefusesWhenKeychainBackendIsDisabled() = runBlocking {
        val service = RecordingSafeDbService()
        val io = BufferCliIo()
        val flags =
            ConnectionAddFlags(
                dialect = "postgres",
                database = "app",
                username = "readonly",
                passwordFile = "/tmp/unused",
            )
        val error =
            assertFailsWith<IllegalStateException> {
                addConnection(flags, service, io, tty = false, envBackend = "disabled")
            }
        assertTrue(error.message!!.contains("$ENV_BACKEND=disabled"))
        assertTrue(service.connections.isEmpty())
        assertEquals(null, service.tested)
    }

    @Test
    fun connectionsTestParsesOptionalId() {
        assertEquals(McpCommand.ConnectionsTest(null), parseMcpArgs(arrayOf("connections", "test")))
        assertEquals(
            McpCommand.ConnectionsTest("c1"),
            parseMcpArgs(arrayOf("connections", "test", "c1")),
        )
    }

    @Test
    fun malformedConnectionsTestCommandsAreRejected() {
        val invalid =
            listOf(
                arrayOf("connections", "test", "--force"),
                arrayOf("connections", "test", "c1", "extra"),
            )

        invalid.forEach { args ->
            assertFailsWith<McpCliUsageException>("Expected rejection for ${args.toList()}") {
                parseMcpArgs(args)
            }
        }
    }

    @Test
    fun cliDeleteConnectionWarnsAboutDesktopStoreOnlyWhenShared() = runBlocking {
        val localService = RecordingSafeDbService().apply { connections += sampleMcpConnection() }
        val localIo = BufferCliIo()
        assertEquals(0, deleteConnection("c1", localService, localIo, sharesDesktopStore = false))
        assertEquals("Deleted c1\n", localIo.stdout.toString())

        val sharedService = RecordingSafeDbService().apply { connections += sampleMcpConnection() }
        val sharedIo = BufferCliIo()
        assertEquals(0, deleteConnection("c1", sharedService, sharedIo, sharesDesktopStore = true))
        assertTrue(sharedIo.stdout.toString().contains("desktop app"))
    }

    @Test
    fun blankNameFlagIsRejectedWithoutTestingOrSaving(): Unit = runBlocking {
        withTempDir { directory ->
            val passwordFile = writeOwnerOnlyPasswordFile(directory, "secret")
            val nonTtyService = RecordingSafeDbService()
            val nonTtyIo = BufferCliIo()
            val nonTtyCommand =
                parseMcpArgs(validNonInteractiveAddArgs(passwordFile) + arrayOf("--name", "   "))
            assertEquals(
                2,
                executeMcpCommand(
                    nonTtyCommand,
                    nonTtyService,
                    nonTtyIo,
                    tty = false,
                    envBackend = null,
                ),
            )
            assertTrue(nonTtyIo.stderr.toString().contains("Invalid --name: cannot be blank"))
            assertFalse(nonTtyIo.stderr.toString().contains("secret"))
            assertTrue(nonTtyIo.prompts.isEmpty())
            assertTrue(nonTtyIo.passwordPrompts.isEmpty())
            assertTrue(nonTtyService.connections.isEmpty())
            assertNull(nonTtyService.tested)

            val ttyService = RecordingSafeDbService()
            val ttyIo = BufferCliIo(passwords = ArrayDeque(listOf("secret")))
            val ttyCommand =
                parseMcpArgs(
                    arrayOf(
                        "connections",
                        "add",
                        "--name=   ",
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
                2,
                executeMcpCommand(ttyCommand, ttyService, ttyIo, tty = true, envBackend = null),
            )
            assertTrue(ttyIo.stderr.toString().contains("Invalid --name: cannot be blank"))
            assertFalse(ttyIo.stderr.toString().contains("secret"))
            assertTrue(ttyIo.prompts.isEmpty())
            assertTrue(ttyIo.passwordPrompts.isEmpty())
            assertTrue(ttyService.connections.isEmpty())
            assertNull(ttyService.tested)
        }
    }

    @Test
    fun blankHostDatabaseUsernameAndOracleWalletFlagsAreRejectedWithoutPromptingTestingOrSaving():
        Unit = runBlocking {
        data class BlankFlagCase(
            val flag: String,
            val nonTtyArgs: (java.nio.file.Path) -> Array<String>,
            val ttyArgs: Array<String>,
        )

        val cases =
            listOf(
                BlankFlagCase(
                    flag = "--host",
                    nonTtyArgs = { passwordFile ->
                        validNonInteractiveAddArgs(passwordFile) + arrayOf("--host", "   ")
                    },
                    ttyArgs =
                        arrayOf(
                            "connections",
                            "add",
                            "--dialect",
                            "postgres",
                            "--host",
                            "   ",
                            "--database",
                            "app",
                            "--username",
                            "readonly",
                            "--transport",
                            "disabled",
                        ),
                ),
                BlankFlagCase(
                    flag = "--database",
                    nonTtyArgs = { passwordFile ->
                        validNonInteractiveAddArgs(passwordFile) + arrayOf("--database", "   ")
                    },
                    ttyArgs =
                        arrayOf(
                            "connections",
                            "add",
                            "--dialect",
                            "postgres",
                            "--host",
                            "localhost",
                            "--database",
                            "   ",
                            "--username",
                            "readonly",
                            "--transport",
                            "disabled",
                        ),
                ),
                BlankFlagCase(
                    flag = "--username",
                    nonTtyArgs = { passwordFile ->
                        validNonInteractiveAddArgs(passwordFile) + arrayOf("--username", "   ")
                    },
                    ttyArgs =
                        arrayOf(
                            "connections",
                            "add",
                            "--dialect",
                            "postgres",
                            "--host",
                            "localhost",
                            "--database",
                            "app",
                            "--username",
                            "   ",
                            "--transport",
                            "disabled",
                        ),
                ),
                BlankFlagCase(
                    flag = "--oracle-wallet",
                    nonTtyArgs = { passwordFile ->
                        validNonInteractiveAddArgs(passwordFile, dialect = "oracle") +
                            arrayOf("--transport", "verify-identity", "--oracle-wallet", "   ")
                    },
                    ttyArgs =
                        arrayOf(
                            "connections",
                            "add",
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
                            "--oracle-wallet",
                            "   ",
                        ),
                ),
            )

        withTempDir { directory ->
            val passwordFile = writeOwnerOnlyPasswordFile(directory, "secret")
            cases.forEach { case ->
                val nonTtyService = RecordingSafeDbService()
                val nonTtyIo = BufferCliIo()
                val nonTtyCommand = parseMcpArgs(case.nonTtyArgs(passwordFile))
                assertEquals(
                    2,
                    executeMcpCommand(
                        nonTtyCommand,
                        nonTtyService,
                        nonTtyIo,
                        tty = false,
                        envBackend = null,
                    ),
                    "Expected exit 2 for non-TTY ${case.flag}",
                )
                assertTrue(
                    nonTtyIo.stderr.toString().contains("Invalid ${case.flag}"),
                    "Expected Invalid ${case.flag} in stderr: ${nonTtyIo.stderr}",
                )
                assertFalse(nonTtyIo.stderr.toString().contains("secret"))
                assertTrue(nonTtyIo.prompts.isEmpty())
                assertTrue(nonTtyIo.passwordPrompts.isEmpty())
                assertTrue(nonTtyService.connections.isEmpty())
                assertNull(nonTtyService.tested)

                val ttyService = RecordingSafeDbService()
                val ttyIo = BufferCliIo()
                val ttyCommand = parseMcpArgs(case.ttyArgs)
                assertEquals(
                    2,
                    executeMcpCommand(
                        ttyCommand,
                        ttyService,
                        ttyIo,
                        tty = true,
                        envBackend = null,
                    ),
                    "Expected exit 2 for TTY ${case.flag}",
                )
                assertTrue(
                    ttyIo.stderr.toString().contains("Invalid ${case.flag}"),
                    "Expected Invalid ${case.flag} in stderr: ${ttyIo.stderr}",
                )
                assertTrue(ttyIo.prompts.isEmpty())
                assertTrue(ttyIo.passwordPrompts.isEmpty())
                assertTrue(ttyService.connections.isEmpty())
                assertNull(ttyService.tested)
            }
        }
    }

    @Test
    fun duplicateConnectionNameFailsBeforeNetworkTest(): Unit = runBlocking {
        withTempDir { directory ->
            val passwordFile = writeOwnerOnlyPasswordFile(directory, "secret")
            val service =
                object : RecordingSafeDbService() {
                    override suspend fun testConnection(
                        def: ConnectionDef,
                        password: String?,
                    ): String {
                        tested = def to password
                        throw AssertionError(
                            "testConnection should not be called on duplicate name",
                        )
                    }
                }
            service.connections += sampleMcpConnection(id = "c1", name = "Primary DB")

            val explicitIo = BufferCliIo()
            val explicitCommand =
                parseMcpArgs(
                    arrayOf(
                        "setup",
                        "--name",
                        "  primary db  ",
                        "--dialect",
                        "postgres",
                        "--host",
                        "127.0.0.1",
                        "--port",
                        "1",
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
            assertEquals(
                1,
                executeMcpCommand(
                    explicitCommand,
                    service,
                    explicitIo,
                    tty = false,
                    envBackend = null,
                ),
            )
            assertTrue(
                explicitIo.stderr
                    .toString()
                    .contains("A connection named 'primary db' already exists"),
            )
            assertNull(service.tested)
            assertEquals(1, service.connections.size)

            val defaultNameIo = BufferCliIo()
            val defaultNameCommand =
                parseMcpArgs(
                    arrayOf(
                        "connections",
                        "add",
                        "--dialect",
                        "postgres",
                        "--host",
                        "127.0.0.1",
                        "--port",
                        "1",
                        "--database",
                        "Primary DB",
                        "--username",
                        "readonly",
                        "--transport",
                        "disabled",
                        "--password-file",
                        passwordFile.toString(),
                    ),
                )
            assertEquals(
                1,
                executeMcpCommand(
                    defaultNameCommand,
                    service,
                    defaultNameIo,
                    tty = false,
                    envBackend = null,
                ),
            )
            assertTrue(
                defaultNameIo.stderr
                    .toString()
                    .contains("A connection named 'Primary DB' already exists"),
            )
            assertNull(service.tested)
            assertEquals(1, service.connections.size)
        }
    }

    @Test
    fun cliDeleteConnectionClearsDefaultConnectionAndSchemaHistory(): Unit = runBlocking {
        withTempDir("safedb-mcp-cli-delete-settings") { directory ->
            try {
                SecretsManager.initStore("disabled")
                val configStore = ConfigStore.new(directory)
                configStore.save(sampleMcpConnection(id = "c1", name = "Prod"))
                configStore.save(sampleMcpConnection(id = "c2", name = "Dev"))
                val settingsStore = SettingsStore.new(directory)
                settingsStore.save(
                    Settings.default()
                        .copy(
                            defaultConnectionId = "c1",
                            defaultSchema = "public",
                            lastSelectedSchemas = mapOf("c1" to "public", "c2" to "reporting"),
                        ),
                )
                val service = createMcpService(directory)
                val io = BufferCliIo()

                assertEquals(
                    0,
                    executeMcpCommand(McpCommand.ConnectionsDelete("c1"), service, io, tty = false),
                )
                assertEquals(listOf("c2"), service.listConnections().map { it.id })
                val updated = settingsStore.load()
                assertNull(updated.defaultConnectionId)
                assertNull(updated.defaultSchema)
                assertEquals(mapOf("c2" to "reporting"), updated.lastSelectedSchemas)
            } finally {
                SecretsManager.initStore("disabled")
            }
        }
    }
}

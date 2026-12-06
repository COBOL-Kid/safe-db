package com.safedb.mcp

import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.DriverProperty
import com.safedb.model.TransportSecurityMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class McpCliSetupWizardTest {
    @Test
    fun detectAnsiSupportRespectsEnvironmentAndPlatform() {
        assertFalse(detectAnsiSupport(tty = false, osName = "Linux", env = emptyMap()))
        assertFalse(
            detectAnsiSupport(tty = true, osName = "Linux", env = mapOf("NO_COLOR" to "1")),
        )
        assertFalse(
            detectAnsiSupport(
                tty = true,
                osName = "Linux",
                env = mapOf("NO_COLOR" to "1", "FORCE_COLOR" to "1"),
            ),
        )
        assertFalse(
            detectAnsiSupport(tty = true, osName = "Linux", env = mapOf("CLICOLOR" to "0")),
        )
        assertFalse(
            detectAnsiSupport(tty = true, osName = "Linux", env = mapOf("TERM" to "DUMB")),
        )
        assertTrue(
            detectAnsiSupport(
                tty = true,
                osName = "Windows 11",
                env = mapOf("FORCE_COLOR" to "1"),
            ),
        )
        assertFalse(
            detectAnsiSupport(
                tty = true,
                osName = "Windows 11",
                env = mapOf("FORCE_COLOR" to "0"),
            ),
        )
        assertFalse(detectAnsiSupport(tty = true, osName = "Windows 11", env = emptyMap()))
        assertTrue(
            detectAnsiSupport(
                tty = true,
                osName = "Windows 11",
                env = mapOf("WT_SESSION" to "guid"),
            ),
        )
        assertTrue(
            detectAnsiSupport(
                tty = true,
                osName = "Windows 11",
                env = mapOf("TERM" to "xterm-256color"),
            ),
        )
        assertTrue(
            detectAnsiSupport(
                tty = true,
                osName = "Windows 11",
                env = mapOf("TERM_PROGRAM" to "vscode"),
            ),
        )
        assertTrue(
            detectAnsiSupport(
                tty = true,
                osName = "Windows 11",
                env = mapOf("ANSICON" to "1"),
            ),
        )
        assertTrue(
            detectAnsiSupport(
                tty = true,
                osName = "Windows 11",
                env = mapOf("ConEmuANSI" to "on"),
            ),
        )
        assertTrue(detectAnsiSupport(tty = true, osName = "Mac OS X", env = emptyMap()))
        assertTrue(
            detectAnsiSupport(
                tty = true,
                osName = "Linux",
                env = mapOf("NO_COLOR" to "", "CLICOLOR" to "1"),
            ),
        )
    }

    @Test
    fun cliStyleAppliesAnsiOnlyWhenEnabled() {
        val plain = CliStyle(enabled = false)
        assertEquals("hello", plain.bold("hello"))
        assertEquals("hello", plain.dim("hello"))
        assertEquals("hello", plain.accent("hello"))
        assertEquals("hello", plain.success("hello"))
        assertEquals("hello", plain.warn("hello"))
        assertEquals("hello", plain.error("hello"))

        val styled = CliStyle(enabled = true)
        assertEquals("\u001B[1mhello\u001B[0m", styled.bold("hello"))
        assertEquals("\u001B[2mhello\u001B[0m", styled.dim("hello"))
        assertEquals("\u001B[36mhello\u001B[0m", styled.accent("hello"))
        assertEquals("\u001B[32mhello\u001B[0m", styled.success("hello"))
        assertEquals("\u001B[33mhello\u001B[0m", styled.warn("hello"))
        assertEquals("\u001B[31mhello\u001B[0m", styled.error("hello"))
    }

    @Test
    fun interactiveDialectAndTransportParsersCoverAliases() {
        assertEquals(Dialect.Postgres, parseInteractiveDialect("1"))
        assertEquals(Dialect.Postgres, parseInteractiveDialect("pg"))
        assertEquals(Dialect.Postgres, parseInteractiveDialect("PostgreSQL"))
        assertEquals(Dialect.MySql, parseInteractiveDialect("2"))
        assertEquals(Dialect.Mssql, parseInteractiveDialect("sqlserver"))
        assertEquals(Dialect.Mssql, parseInteractiveDialect("SQL Server"))
        assertEquals(Dialect.Oracle, parseInteractiveDialect("oracledb"))
        assertEquals(Dialect.Db2, parseInteractiveDialect("5"))
        assertEquals(Dialect.Db2, parseInteractiveDialect("ibm db2"))
        assertNull(parseInteractiveDialect("sqlite"))
        assertNull(parseInteractiveDialect("0"))
        assertNull(parseInteractiveDialect("6"))

        assertEquals(TransportSecurityMode.Disabled, parseInteractiveTransport("off"))
        assertEquals(TransportSecurityMode.EncryptOnly, parseInteractiveTransport("require"))
        assertEquals(TransportSecurityMode.VerifyCa, parseInteractiveTransport("verify_ca"))
        assertEquals(TransportSecurityMode.VerifyIdentity, parseInteractiveTransport("verify-full"))
        assertNull(parseInteractiveTransport("opportunistic"))
    }

    @Test
    fun suggestUniqueNameHandlesCollisions() {
        assertEquals("app", suggestUniqueName("app", "db.example.com", emptyList()))
        val takenApp = listOf(sampleMcpConnection(id = "c1", name = "APP"))
        assertEquals("app (db.example.com)", suggestUniqueName("app", "db.example.com", takenApp))
        val takenHost = takenApp + sampleMcpConnection(id = "c2", name = "app (db.example.com)")
        assertEquals("app-2", suggestUniqueName("app", "db.example.com", takenHost))
        val takenNumbered = takenHost + sampleMcpConnection(id = "c3", name = "app-2")
        assertEquals("app-3", suggestUniqueName("app", "db.example.com", takenNumbered))
    }

    @Test
    fun guidedSetupSupportsNumberedMenuColorAndInlineValidation() = runBlocking {
        val service = RecordingSafeDbService()
        service.connections += sampleMcpConnection(id = "c1", name = "analytics")
        val io =
            BufferCliIo(
                lines =
                    ArrayDeque(
                        listOf(
                            "bad-mode",
                            "1",
                            "sqlite",
                            "pg",
                            "bad host",
                            "db.example.com",
                            "70000",
                            "",
                            "",
                            "analytics",
                            "   ",
                            "readonly",
                            "analytics",
                            "",
                            "invalid-transport",
                            "4",
                            "maybe",
                            "y",
                        ),
                    ),
                passwords = ArrayDeque(listOf("")),
                supportsColor = true,
            )

        val exitCode =
            addConnection(
                flags = ConnectionAddFlags(),
                service = service,
                io = io,
                tty = true,
                envBackend = null,
                sharesDesktopStore = true,
            )

        assertEquals(0, exitCode)
        val saved = service.connections.last()
        assertEquals(Dialect.Postgres, saved.dialect)
        assertEquals("db.example.com", saved.host)
        assertEquals(5432, saved.port)
        assertEquals("analytics", saved.database)
        assertEquals("readonly", saved.username)
        assertEquals("analytics (db.example.com)", saved.name)
        assertEquals(TransportSecurityMode.Disabled, saved.transportSecurity.mode)
        assertEquals("", service.passwords[saved.id])

        val out = io.stdout.toString()
        assertTrue(out.contains("\u001B["))
        assertTrue(out.contains("Windows Credential Manager"))
        assertTrue(out.contains("Host cannot contain whitespace"))
        assertTrue(out.contains("Port must be a whole number from 1 to 65535."))
        assertTrue(out.contains("Database is required."))
        assertTrue(out.contains("Username is required."))
        assertTrue(out.contains("A connection named 'analytics' already exists"))
        assertTrue(out.contains("transport is disabled for a non-local host"))
        assertTrue(out.contains("(empty)"))
    }

    @Test
    fun guidedSetupOracleAndDb2ShowDialectSpecificPromptsAndMenus() = runBlocking {
        val oracleService = RecordingSafeDbService()
        val oracleIo =
            BufferCliIo(
                lines =
                    ArrayDeque(
                        listOf(
                            "",
                            "4",
                            "oracle.example.com",
                            "",
                            "FREEPDB1",
                            "scott",
                            "",
                            "encrypt-only",
                            "   ",
                            "/wallets/prod",
                            "",
                        ),
                    ),
                passwords = ArrayDeque(listOf("ora-secret")),
            )

        assertEquals(
            0,
            addConnection(
                flags = ConnectionAddFlags(),
                service = oracleService,
                io = oracleIo,
                tty = true,
                envBackend = null,
                sharesDesktopStore = false,
            ),
        )
        val oracleSaved = oracleService.connections.single()
        assertEquals(Dialect.Oracle, oracleSaved.dialect)
        assertEquals(1521, oracleSaved.port)
        assertEquals("FREEPDB1", oracleSaved.database)
        assertEquals(TransportSecurityMode.VerifyCa, oracleSaved.transportSecurity.mode)
        assertEquals("/wallets/prod", oracleSaved.transportSecurity.oracleWalletLocation)
        assertTrue(oracleIo.stdout.toString().contains("owner-only files"))
        assertTrue(oracleIo.stdout.toString().contains("TCPS with server identity verification"))
        assertTrue(oracleIo.stdout.toString().contains("Oracle wallet location is required"))
        assertTrue(oracleIo.prompts.any { it.contains("Service name:") })
        assertFalse(oracleIo.stdout.toString().contains("ora-secret"))

        val db2Service = RecordingSafeDbService()
        val db2Io =
            BufferCliIo(
                lines =
                    ArrayDeque(
                        listOf(
                            "",
                            "5",
                            "",
                            "",
                            "BAD:DB",
                            "SAFEDB",
                            "db2inst1",
                            "",
                            "1",
                            "",
                        ),
                    ),
                passwords = ArrayDeque(listOf("db2-secret")),
            )

        assertEquals(
            0,
            addConnection(
                flags = ConnectionAddFlags(),
                service = db2Service,
                io = db2Io,
                tty = true,
                envBackend = null,
                sharesDesktopStore = false,
            ),
        )
        val db2Saved = db2Service.connections.single()
        assertEquals(Dialect.Db2, db2Saved.dialect)
        assertEquals(50000, db2Saved.port)
        assertEquals("SAFEDB", db2Saved.database)
        assertEquals(TransportSecurityMode.VerifyIdentity, db2Saved.transportSecurity.mode)
        assertTrue(db2Io.stdout.toString().contains("Encrypts traffic with sslConnection"))
        assertFalse(db2Io.stdout.toString().contains("SSL certificate verification only"))
    }

    @Test
    fun pasteConnectionStringParsesHidesSecretAndPreservesDriverProperties() = runBlocking {
        val service = RecordingSafeDbService()
        val secret = "super-secret-token"
        val io =
            BufferCliIo(
                lines =
                    ArrayDeque(
                        listOf(
                            "2",
                            "analytics-prod",
                            "y",
                        ),
                    ),
                passwords =
                    ArrayDeque(
                        listOf(
                            "not-a-valid-url-with-secret-$secret",
                            "postgresql://readonly:$secret@db.example.com:5433/analytics?sslmode=require&applicationName=safedb",
                        ),
                    ),
            )

        assertEquals(0, executeMcpCommand(parseMcpArgs(arrayOf("setup")), service, io, tty = true))

        val saved = service.connections.single()
        assertEquals(Dialect.Postgres, saved.dialect)
        assertEquals("db.example.com", saved.host)
        assertEquals(5433, saved.port)
        assertEquals("analytics", saved.database)
        assertEquals("readonly", saved.username)
        assertEquals("analytics-prod", saved.name)
        assertEquals(TransportSecurityMode.EncryptOnly, saved.transportSecurity.mode)
        assertEquals(listOf(DriverProperty("applicationName", "safedb")), saved.driverProperties)
        assertEquals(secret, service.passwords[saved.id])

        assertTrue(io.passwordPrompts.any { it.contains("Connection string") })
        assertTrue(io.stdout.toString().contains("1 preserved from URL"))
        assertTrue(io.stdout.toString().contains("(provided in connection string)"))
        assertFalse(io.stdout.toString().contains(secret))
        assertFalse(io.stderr.toString().contains(secret))
    }

    @Test
    fun pasteConnectionStringHandlesMissingFieldsWarningsAndPasswordFile() = runBlocking {
        withTempDir { dir ->
            val pwFile = writeOwnerOnlyPasswordFile(dir, "file-pw")
            val service = RecordingSafeDbService()
            val io =
                BufferCliIo(
                    lines =
                        ArrayDeque(
                            listOf(
                                "paste",
                                "scott",
                                "/wallet/dir",
                                "",
                                "",
                            ),
                        ),
                    passwords =
                        ArrayDeque(
                            listOf(
                                "jdbc:db2://bad host:50000/SAFEDB",
                                "postgresql://u@localhost:5432/bad%3Bdb",
                                "jdbc:oracle:thin:@tcps://db.oracle.com:2484/FREEPDB1",
                            ),
                        ),
                )

            assertEquals(
                0,
                executeMcpCommand(
                    parseMcpArgs(arrayOf("setup", "--password-file", pwFile.toString())),
                    service,
                    io,
                    tty = true,
                ),
            )
            val saved = service.connections.single()
            assertEquals(Dialect.Oracle, saved.dialect)
            assertEquals("db.oracle.com", saved.host)
            assertEquals(2484, saved.port)
            assertEquals("FREEPDB1", saved.database)
            assertEquals("scott", saved.username)
            assertEquals("/wallet/dir", saved.transportSecurity.oracleWalletLocation)
            assertEquals("file-pw", service.passwords[saved.id])
            val out = io.stdout.toString()
            assertTrue(out.contains("Host cannot contain whitespace"))
            assertTrue(out.contains("Database cannot contain"))
            assertTrue(out.contains("Oracle TCPS requires a wallet location"))
            assertTrue(out.contains("(will read from --password-file)"))
            assertFalse(out.contains("file-pw"))
        }
    }

    @Test
    fun blankPasteSwitchesBackToGuidedSetup() = runBlocking {
        val service = RecordingSafeDbService()
        val io =
            BufferCliIo(
                lines =
                    ArrayDeque(
                        listOf(
                            "2",
                            "mysql",
                            "",
                            "",
                            "shop",
                            "reader",
                            "",
                            "",
                            "",
                        ),
                    ),
                passwords = ArrayDeque(listOf("", "guided-secret")),
            )

        assertEquals(0, executeMcpCommand(parseMcpArgs(arrayOf("setup")), service, io, tty = true))
        val saved = service.connections.single()
        assertEquals(Dialect.MySql, saved.dialect)
        assertEquals("shop", saved.database)
        assertTrue(io.stdout.toString().contains("Switching to guided setup."))
    }

    @Test
    fun partialFlagsSkipModeMenuAndProvidedFields() = runBlocking {
        val service = RecordingSafeDbService()
        val io =
            BufferCliIo(
                lines =
                    ArrayDeque(
                        listOf(
                            "",
                            "app",
                            "readonly",
                            "Partial PG",
                            "",
                            "",
                        ),
                    ),
                passwords = ArrayDeque(listOf("partial-secret")),
            )

        assertEquals(
            0,
            executeMcpCommand(
                parseMcpArgs(
                    arrayOf("setup", "--dialect", "postgres", "--host", "db.example.com"),
                ),
                service,
                io,
                tty = true,
            ),
        )
        val saved = service.connections.single()
        assertEquals(Dialect.Postgres, saved.dialect)
        assertEquals("db.example.com", saved.host)
        assertEquals(5432, saved.port)
        assertEquals("Partial PG", saved.name)
        assertFalse(io.stdout.toString().contains("How would you like to configure"))
    }

    @Test
    fun explicitInvalidHostOrDuplicateNameOnTtyFailsFast() = runBlocking {
        val service = RecordingSafeDbService()
        service.connections += sampleMcpConnection(id = "c1", name = "Prod")

        val dupIo = BufferCliIo()
        assertEquals(
            1,
            executeMcpCommand(
                parseMcpArgs(arrayOf("setup", "--name", "prod")),
                service,
                dupIo,
                tty = true,
            ),
        )
        assertTrue(dupIo.stderr.toString().contains("A connection named 'prod' already exists"))

        val badHostIo = BufferCliIo()
        assertEquals(
            1,
            executeMcpCommand(
                parseMcpArgs(arrayOf("setup", "--dialect", "postgres", "--host", "bad host")),
                service,
                badHostIo,
                tty = true,
            ),
        )
        assertTrue(badHostIo.stderr.toString().contains("Host cannot contain whitespace"))
    }

    @Test
    fun reviewCancelAndEditMenuHandleCrossFieldChanges() = runBlocking {
        // Explicit 'n' cancels cleanly at review
        val cancelService = RecordingSafeDbService()
        val cancelIo =
            BufferCliIo(
                lines =
                    ArrayDeque(
                        listOf("", "1", "", "", "app", "readonly", "", "", "n"),
                    ),
                passwords = ArrayDeque(listOf("secret")),
            )
        assertEquals(
            1,
            executeMcpCommand(parseMcpArgs(arrayOf("setup")), cancelService, cancelIo, tty = true),
        )
        assertTrue(cancelService.connections.isEmpty())
        assertEquals("safe-db-mcp: canceled\n", cancelIo.stderr.toString())

        // Edit multiple fields via 'e' including dialect switching side-effects and '0' Done
        val editService = RecordingSafeDbService()
        val editIo =
            BufferCliIo(
                lines =
                    ArrayDeque(
                        listOf(
                            "paste",
                            "",
                            // e -> 0 (Done without editing)
                            "e",
                            "bad-field",
                            "0",
                            // e -> 2 (Host -> remote, warns transport disabled if disabled; here
                            // SSL is on)
                            "e",
                            "2",
                            "db.internal",
                            // e -> 3 (Port)
                            "e",
                            "3",
                            "5432",
                            // e -> 4 (Database)
                            "e",
                            "4",
                            "bad_oracle_db$",
                            // e -> 5 (Username)
                            "e",
                            "5",
                            "ora_user",
                            // e -> 6 (Name)
                            "e",
                            "6",
                            "Oracle Reporting",
                            // e -> 7 (Transport -> disabled)
                            "e",
                            "7",
                            "disabled",
                            // e -> 7 (Transport -> verify-identity)
                            "e",
                            "7",
                            "verify-identity",
                            // e -> 1 (Dialect -> Oracle: updates port 5432->1521, clears params,
                            // prompts bad DB & wallet)
                            "e",
                            "1",
                            "oracle",
                            "FREEPDB1",
                            "/wallets/ora",
                            // e -> 9 (Oracle wallet)
                            "e",
                            "9",
                            "/wallets/ora-v2",
                            // e -> 8 (Password)
                            "e",
                            "8",
                            // Confirm!
                            "y",
                        ),
                    ),
                passwords =
                    ArrayDeque(
                        listOf(
                            "postgresql://olduser:oldpw@localhost:5432/olddb?sslmode=require&applicationName=cli",
                            "new-secret",
                        ),
                    ),
            )

        assertEquals(
            0,
            executeMcpCommand(parseMcpArgs(arrayOf("setup")), editService, editIo, tty = true),
        )
        val saved = editService.connections.single()
        assertEquals(Dialect.Oracle, saved.dialect)
        assertEquals("db.internal", saved.host)
        assertEquals(1521, saved.port)
        assertEquals("FREEPDB1", saved.database)
        assertEquals("ora_user", saved.username)
        assertEquals("Oracle Reporting", saved.name)
        assertEquals(TransportSecurityMode.VerifyIdentity, saved.transportSecurity.mode)
        assertEquals("/wallets/ora-v2", saved.transportSecurity.oracleWalletLocation)
        assertTrue(saved.driverProperties.isEmpty())
        assertEquals("new-secret", editService.passwords[saved.id])

        val out = editIo.stdout.toString()
        assertTrue(out.contains("Updated port to 1521 (Oracle default)."))
        assertTrue(out.contains("Cleared URL driver parameters after dialect change."))
        assertTrue(out.contains("Service needs updating for Oracle"))
        assertFalse(out.contains("oldpw"))
        assertFalse(out.contains("new-secret"))
    }

    @Test
    fun failureRecoverySupportsEditRetrySameAndCancelWithTargetedTips() = runBlocking {
        // 1) Auth error -> Edit password (choice 1 -> field 8) -> succeeds; also tests retry same
        // (2)
        var attempts = 0
        val retryService =
            object : RecordingSafeDbService() {
                override suspend fun testConnection(def: ConnectionDef, password: String?): String {
                    tested = def to password
                    attempts += 1
                    return when (attempts) {
                        1 -> error("Authentication failed for user ${def.username}")
                        2 -> error("Could not connect to ${def.host}:${def.port}")
                        else -> "ok"
                    }
                }
            }
        val retryIo =
            BufferCliIo(
                lines =
                    ArrayDeque(
                        listOf(
                            "",
                            "postgres",
                            "",
                            "",
                            "app",
                            "readonly",
                            "",
                            "",
                            "y",
                            // Attempt 1 fails (auth) -> invalid choice -> 1 (edit) -> 8 (password)
                            // -> confirm
                            "9",
                            "1",
                            "8",
                            "y",
                            // Attempt 2 fails (network) -> 2 (retry same) -> Attempt 3 succeeds!
                            "2",
                        ),
                    ),
                passwords = ArrayDeque(listOf("wrong-pw", "right-pw")),
            )

        assertEquals(
            0,
            executeMcpCommand(parseMcpArgs(arrayOf("setup")), retryService, retryIo, tty = true),
        )
        assertEquals(3, attempts)
        assertEquals("right-pw", retryService.passwords.values.single())
        val out = retryIo.stdout.toString()
        assertTrue(out.contains("Tip: Check Username (5) and Password (8)."))
        assertTrue(
            out.contains(
                "Tip: Check Host (2), Port (3), and ensure the database server is reachable.",
            ),
        )
        assertFalse(out.contains("wrong-pw"))
        assertFalse(out.contains("right-pw"))

        // 2) TLS failure tip + explicit cancel (3)
        val tlsService =
            RecordingSafeDbService().apply {
                testError =
                    "Could not connect to db:5432 (TLS handshake failed; check the transport setting)"
            }
        val tlsIo =
            BufferCliIo(
                lines =
                    ArrayDeque(
                        listOf(
                            "",
                            "postgres",
                            "db.example.com",
                            "",
                            "app",
                            "readonly",
                            "",
                            "",
                            "y",
                            "3",
                        ),
                    ),
                passwords = ArrayDeque(listOf("secret")),
            )
        assertEquals(
            1,
            executeMcpCommand(parseMcpArgs(arrayOf("setup")), tlsService, tlsIo, tty = true),
        )
        assertTrue(tlsService.connections.isEmpty())
        assertTrue(tlsIo.stdout.toString().contains("Tip: Check Transport (7)"))
        assertEquals("safe-db-mcp: canceled\n", tlsIo.stderr.toString())

        // 3) Oracle TLS failure tip names Oracle wallet (9)
        assertEquals(
            "Tip: Check Transport (7) and Oracle wallet (9).",
            failureTip("TLS handshake failed", Dialect.Oracle),
        )
    }

    @Test
    fun pasteRedactsMalformedDb2AndMarkerlessOracleQuerySecrets() = runBlocking {
        val service = RecordingSafeDbService()
        val io =
            BufferCliIo(
                lines =
                    ArrayDeque(
                        listOf(
                            "2",
                            "OraMarkerless",
                            "y",
                        ),
                    ),
                passwords =
                    ArrayDeque(
                        listOf(
                            "jdbc:db2://localhost:50000/SAFEDB:user=u;password:TopSecret;",
                            "jdbc:oracle:thin:scott/p?123@localhost:1521/FREEPDB1",
                        ),
                    ),
            )

        assertEquals(0, executeMcpCommand(parseMcpArgs(arrayOf("setup")), service, io, tty = true))
        val saved = service.connections.single()
        assertEquals(Dialect.Oracle, saved.dialect)
        assertEquals("localhost", saved.host)
        assertEquals(1521, saved.port)
        assertEquals("FREEPDB1", saved.database)
        assertEquals("scott", saved.username)
        assertEquals("p?123", service.passwords[saved.id])

        val out = io.stdout.toString()
        val err = io.stderr.toString()
        assertTrue(out.contains("malformed property"))
        assertFalse(out.contains("TopSecret"))
        assertFalse(err.contains("TopSecret"))
        assertFalse(out.contains("p?123"))
        assertFalse(err.contains("p?123"))
    }

    @Test
    fun nameFlagAllowsPasteModeShowsPreservedParamNamesAndCanClearThem() = runBlocking {
        val sixParams = (1..6).map { DriverProperty("p$it", "v$it") }
        assertEquals(
            "6 preserved from URL (p1, p2, p3, p4, p5, +1 more)",
            formatPreservedParamsSummary(sixParams),
        )

        val service = RecordingSafeDbService()
        val io =
            BufferCliIo(
                lines =
                    ArrayDeque(
                        listOf(
                            "2",
                            "e",
                            "c",
                            "y",
                        ),
                    ),
                passwords =
                    ArrayDeque(
                        listOf(
                            "postgresql://readonly:pw@db.example.com:5432/analytics?sslmode=verify-full&applicationName=cli&currentSchema=reporting",
                        ),
                    ),
            )

        assertEquals(
            0,
            executeMcpCommand(
                parseMcpArgs(arrayOf("setup", "--name", "Named Paste")),
                service,
                io,
                tty = true,
            ),
        )
        val saved = service.connections.single()
        assertEquals("Named Paste", saved.name)
        assertTrue(saved.driverProperties.isEmpty())
        val out = io.stdout.toString()
        assertTrue(out.contains("How would you like to configure"))
        assertTrue(out.contains("2 preserved from URL (applicationName, currentSchema)"))
        assertTrue(out.contains("Cleared URL driver parameters."))
        assertFalse(io.prompts.any { it.startsWith("Name [") })
    }

    @Test
    fun guidedSetupNormalizesExplicitTransportFlagAndWarnsOnRemoteDisabled() = runBlocking {
        val db2Service = RecordingSafeDbService()
        val db2Io =
            BufferCliIo(
                lines =
                    ArrayDeque(
                        listOf(
                            "db.example.com",
                            "",
                            "SAFEDB",
                            "db2inst1",
                            "",
                            "y",
                        ),
                    ),
                passwords = ArrayDeque(listOf("db2-pw")),
            )

        assertEquals(
            0,
            executeMcpCommand(
                parseMcpArgs(
                    arrayOf("setup", "--dialect", "db2", "--transport", "encrypt-only"),
                ),
                db2Service,
                db2Io,
                tty = true,
            ),
        )
        assertEquals(
            TransportSecurityMode.VerifyIdentity,
            db2Service.connections.single().transportSecurity.mode,
        )
        val db2Out = db2Io.stdout.toString()
        assertTrue(db2Out.contains("Db2 SSL is either on with hostname verification or off"))
        assertTrue(db2Out.contains("Transport: verify-identity (SSL with hostname verification)"))

        val remoteDisabledService = RecordingSafeDbService()
        val remoteDisabledIo =
            BufferCliIo(
                lines =
                    ArrayDeque(
                        listOf(
                            "",
                            "app",
                            "readonly",
                            "",
                            "y",
                        ),
                    ),
                passwords = ArrayDeque(listOf("pg-pw")),
            )

        assertEquals(
            0,
            executeMcpCommand(
                parseMcpArgs(
                    arrayOf(
                        "setup",
                        "--dialect",
                        "postgres",
                        "--host",
                        "db.example.com",
                        "--transport",
                        "disabled",
                    ),
                ),
                remoteDisabledService,
                remoteDisabledIo,
                tty = true,
            ),
        )
        assertEquals(
            TransportSecurityMode.Disabled,
            remoteDisabledService.connections.single().transportSecurity.mode,
        )
        assertTrue(
            remoteDisabledIo.stdout
                .toString()
                .contains("transport is disabled for a non-local host"),
        )
    }

    @Test
    fun editMenuPreservesCurrentValuesOnEnterIncludingCustomNameAndWallet() = runBlocking {
        val service = RecordingSafeDbService()
        val io =
            BufferCliIo(
                lines =
                    ArrayDeque(
                        listOf(
                            "1",
                            "oracle",
                            "ora.example.com",
                            "1522",
                            "FREEPDB1",
                            "scott",
                            "Custom Ora",
                            "1",
                            "/wallets/prod",
                            // Edit every non-password field pressing Enter ("") to keep defaults
                            "e",
                            "1",
                            "",
                            "e",
                            "2",
                            "",
                            "e",
                            "3",
                            "",
                            "e",
                            "4",
                            "",
                            "e",
                            "5",
                            "",
                            "e",
                            "6",
                            "",
                            "e",
                            "7",
                            "",
                            "e",
                            "9",
                            "",
                            "y",
                        ),
                    ),
                passwords = ArrayDeque(listOf("ora-pw")),
            )

        assertEquals(0, executeMcpCommand(parseMcpArgs(arrayOf("setup")), service, io, tty = true))
        val saved = service.connections.single()
        assertEquals(Dialect.Oracle, saved.dialect)
        assertEquals("ora.example.com", saved.host)
        assertEquals(1522, saved.port)
        assertEquals("FREEPDB1", saved.database)
        assertEquals("scott", saved.username)
        assertEquals("Custom Ora", saved.name)
        assertEquals(TransportSecurityMode.VerifyIdentity, saved.transportSecurity.mode)
        assertEquals("/wallets/prod", saved.transportSecurity.oracleWalletLocation)
        assertTrue(io.prompts.any { it == "Name [Custom Ora]: " })
        assertTrue(io.prompts.any { it == "Oracle wallet [/wallets/prod]: " })
        assertTrue(io.prompts.any { it == "Service name [FREEPDB1]: " })
        assertTrue(io.prompts.any { it == "Username [scott]: " })
    }

    @Test
    fun interactiveSetupRechecksDuplicateNameBeforeTesting() = runBlocking {
        var listCalls = 0
        val service =
            object : RecordingSafeDbService() {
                override suspend fun listConnections(): List<ConnectionDef> {
                    listCalls += 1
                    // Inject a concurrent connection after review confirmation (3rd call)
                    if (listCalls == 3 && connections.none { it.name == "app" }) {
                        connections += sampleMcpConnection(id = "c-concurrent", name = "app")
                    }
                    return connections.toList()
                }
            }
        val io =
            BufferCliIo(
                lines =
                    ArrayDeque(
                        listOf(
                            "1",
                            "1",
                            "localhost",
                            "",
                            "app",
                            "readonly",
                            "",
                            "",
                            "y",
                            "",
                            "y",
                        ),
                    ),
                passwords = ArrayDeque(listOf("pw")),
            )

        assertEquals(0, executeMcpCommand(parseMcpArgs(arrayOf("setup")), service, io, tty = true))
        assertEquals(listOf("app", "app (localhost)"), service.connections.map { it.name })
        assertTrue(
            io.stdout
                .toString()
                .contains("A connection named 'app' already exists. Choose a different name."),
        )
    }
}

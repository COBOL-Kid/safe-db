package com.safedb.mcp

import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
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
    fun dialectAndTransportParsersCoverCanonicalNamesAndAliases() {
        assertEquals(Dialect.Postgres, parseDialectName("postgres"))
        assertEquals(Dialect.Postgres, parseDialectName("pg"))
        assertEquals(Dialect.Postgres, parseDialectName("PostgreSQL"))
        assertEquals(Dialect.Postgres, parseDialectName("postgre"))
        assertEquals(Dialect.MySql, parseDialectName("mysql"))
        assertEquals(Dialect.Mssql, parseDialectName("mssql"))
        assertEquals(Dialect.Mssql, parseDialectName("sqlserver"))
        assertEquals(Dialect.Mssql, parseDialectName("SQL Server"))
        assertEquals(Dialect.Mssql, parseDialectName("sql-server"))
        assertEquals(Dialect.Mssql, parseDialectName("ms sql"))
        assertEquals(Dialect.Oracle, parseDialectName("oracle"))
        assertEquals(Dialect.Oracle, parseDialectName("oracledb"))
        assertEquals(Dialect.Oracle, parseDialectName("oracle db"))
        assertEquals(Dialect.Db2, parseDialectName("db2"))
        assertEquals(Dialect.Db2, parseDialectName("ibm db2"))
        assertEquals(Dialect.Db2, parseDialectName("ibmdb2"))
        assertNull(parseDialectName("sqlite"))
        assertNull(parseDialectName("1"))

        assertEquals(TransportSecurityMode.Disabled, parseTransportName("disabled"))
        assertEquals(TransportSecurityMode.Disabled, parseTransportName("off"))
        assertEquals(TransportSecurityMode.Disabled, parseTransportName("none"))
        assertEquals(TransportSecurityMode.Disabled, parseTransportName("false"))
        assertEquals(TransportSecurityMode.EncryptOnly, parseTransportName("require"))
        assertEquals(TransportSecurityMode.EncryptOnly, parseTransportName("required"))
        assertEquals(TransportSecurityMode.VerifyCa, parseTransportName("verify_ca"))
        assertEquals(TransportSecurityMode.VerifyIdentity, parseTransportName("verify-full"))
        assertNull(parseTransportName("opportunistic"))
    }

    @Test
    fun suggestUniqueNameAndIsNameTakenHandleCollisionsCaseAndWhitespace() {
        assertEquals("app", suggestUniqueName("app", "db.example.com", emptyList()))
        val takenApp = listOf(sampleMcpConnection(id = "c1", name = "  APP "))
        assertTrue(takenApp.isNameTaken("app"))
        assertFalse(takenApp.isNameTaken("reporting"))
        assertEquals("app (db.example.com)", suggestUniqueName("app", "db.example.com", takenApp))
        val takenHost = takenApp + sampleMcpConnection(id = "c2", name = "app (db.example.com)")
        assertEquals("app-2", suggestUniqueName("app", "db.example.com", takenHost))
        val takenNumbered = takenHost + sampleMcpConnection(id = "c3", name = "app-2")
        assertEquals("app-3", suggestUniqueName("app", "db.example.com", takenNumbered))
    }

    @Test
    fun setupDraftToStringRedactsPassword() {
        val draft =
            SetupDraft(
                dialect = Dialect.Postgres,
                host = "db.example.com",
                port = 5432,
                database = "app",
                username = "readonly",
                name = "Prod",
                transport = TransportSecurityMode.VerifyIdentity,
                oracleWallet = null,
                password = "SuperSecretPassword123!",
                passwordSource = PasswordSource.Entered,
            )
        val text = draft.toString()
        assertFalse(text.contains("SuperSecretPassword123!"))
        assertTrue(text.contains("password=<redacted>"))
        assertTrue(text.contains("Prod"))
    }

    @Test
    fun guidedHappyPathUsesDefaultsAndFormatsTransportWithoutNestedParens() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo {
            "Choice [1]: " answers ""
            "Dialect [1-5 or name]: " answers "2"
            "Host [localhost]: " answers ""
            "Port [3306]: " answers ""
            "Database: " answers "app"
            "Username: " answers "readonly"
            "Name [app]: " answers ""
            "Transport [" answers ""
            secret("Password (input hidden): ", "mysql-secret")
            "Test and save?" answers ""
        }

        val exitCode =
            addConnection(
                flags = ConnectionAddFlags(),
                service = service,
                io = io,
                tty = true,
                envBackend = null,
                sharesDesktopStore = false,
            )
        io.assertExhausted()
        assertEquals(0, exitCode)
        val saved = service.connections.single()
        assertEquals(Dialect.MySql, saved.dialect)
        assertEquals("localhost", saved.host)
        assertEquals(3306, saved.port)
        assertEquals("app", saved.database)
        assertEquals("readonly", saved.username)
        assertEquals("app", saved.name)
        assertEquals(TransportSecurityMode.Disabled, saved.transportSecurity.mode)
        assertEquals("mysql-secret", service.passwords[saved.id])

        val out = io.stdout.toString()
        assertTrue(out.contains("disabled — SSL disabled (unencrypted)"))
        assertFalse(out.contains("disabled (SSL disabled (unencrypted))"))
        assertFalse(out.contains("mysql-secret"))
    }

    @Test
    fun guidedInlineValidationRepromptsInvalidFields() = runBlocking {
        val service = RecordingSafeDbService()
        service.connections += sampleMcpConnection(id = "c1", name = "analytics")
        val io =
            ScriptedCliIo(supportsColor = true) {
                "Choice [1]: " answers "bad-mode"
                "Choice [1]: " answers "1"
                "Dialect [1-5 or name]: " answers "sqlite"
                "Dialect [1-5 or name]: " answers "pg"
                "Host [localhost]: " answers "bad host"
                "Host [localhost]: " answers "db.example.com"
                "Port [5432]: " answers "70000"
                "Port [5432]: " answers "not-a-number"
                "Port [5432]: " answers ""
                "Database: " answers "   "
                "Database: " answers "analytics"
                "Username: " answers "   "
                "Username: " answers "readonly"
                "Name [analytics (db.example.com)]: " answers "analytics"
                "Name [analytics (db.example.com)]: " answers ""
                "Transport [" answers "invalid-transport"
                "Transport [" answers "4"
                secret("Password (input hidden): ", "")
                "Test and save?" answers "maybe"
                "Test and save?" answers "y"
            }

        val exitCode =
            addConnection(
                flags = ConnectionAddFlags(),
                service = service,
                io = io,
                tty = true,
                envBackend = null,
                sharesDesktopStore = true,
            )
        io.assertExhausted()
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
    fun guidedOraclePromptsServiceNameAndTcpsWallet() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo {
            "Choice [1]: " answers ""
            "Dialect [1-5 or name]: " answers "4"
            "Host [localhost]: " answers "oracle.example.com"
            "Port [1521]: " answers ""
            "Service name: " answers "FREEPDB1"
            "Username: " answers "scott"
            "Name [FREEPDB1]: " answers ""
            "Transport [" answers "encrypt-only"
            "Oracle wallet: " answers "   "
            "Oracle wallet: " answers "/wallets/prod"
            secret("Password (input hidden): ", "ora-secret")
            "Test and save?" answers ""
        }

        assertEquals(
            0,
            addConnection(
                flags = ConnectionAddFlags(),
                service = service,
                io = io,
                tty = true,
                envBackend = null,
                sharesDesktopStore = false,
            ),
        )
        io.assertExhausted()
        val saved = service.connections.single()
        assertEquals(Dialect.Oracle, saved.dialect)
        assertEquals(1521, saved.port)
        assertEquals("FREEPDB1", saved.database)
        assertEquals(TransportSecurityMode.VerifyCa, saved.transportSecurity.mode)
        assertEquals("/wallets/prod", saved.transportSecurity.oracleWalletLocation)
        val out = io.stdout.toString()
        assertTrue(out.contains("owner-only files"))
        assertTrue(out.contains("TCPS with server identity verification"))
        assertTrue(out.contains("Oracle wallet location is required"))
        assertFalse(out.contains("ora-secret"))
    }

    @Test
    fun guidedDb2ShowsDb2TransportOptionsAndRejectsColonInDatabase() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo {
            "Choice [1]: " answers ""
            "Dialect [1-5 or name]: " answers "5"
            "Host [localhost]: " answers ""
            "Port [50000]: " answers ""
            "Database: " answers "BAD:DB"
            "Database: " answers "SAFEDB"
            "Username: " answers "db2inst1"
            "Name [SAFEDB]: " answers ""
            "Transport [" answers "1"
            secret("Password (input hidden): ", "db2-secret")
            "Test and save?" answers ""
        }

        assertEquals(
            0,
            addConnection(
                flags = ConnectionAddFlags(),
                service = service,
                io = io,
                tty = true,
                envBackend = null,
                sharesDesktopStore = false,
            ),
        )
        io.assertExhausted()
        val saved = service.connections.single()
        assertEquals(Dialect.Db2, saved.dialect)
        assertEquals(50000, saved.port)
        assertEquals("SAFEDB", saved.database)
        assertEquals(TransportSecurityMode.VerifyIdentity, saved.transportSecurity.mode)
        val out = io.stdout.toString()
        assertTrue(out.contains("Encrypts traffic with sslConnection"))
        assertFalse(out.contains("SSL certificate verification only"))
    }

    @Test
    fun pasteConnectionStringHidesSecretShowsSanitizedUrlAndPreservesParams() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo {
            "Choice [1]: " answers "2"
            secret("Connection string (hidden): ", "not-a-valid-url")
            secret(
                "Connection string (hidden): ",
                "postgresql://u:secret-pw@db.example.com:5433/analytics" +
                    "?sslmode=verify-full&application_name=mcp&connectTimeout=5" +
                    "&extra1=1&extra2=2&extra3=3&extra4=4",
            )
            "Name [analytics]: " answers ""
            "Test and save?" answers "y"
        }

        assertEquals(
            0,
            addConnection(ConnectionAddFlags(), service, io, tty = true, envBackend = null),
        )
        io.assertExhausted()

        val saved = service.connections.single()
        assertEquals(Dialect.Postgres, saved.dialect)
        assertEquals("db.example.com", saved.host)
        assertEquals(5433, saved.port)
        assertEquals("analytics", saved.database)
        assertEquals("u", saved.username)
        assertEquals(TransportSecurityMode.VerifyIdentity, saved.transportSecurity.mode)
        assertEquals("secret-pw", service.passwords[saved.id])
        assertEquals(6, saved.driverProperties.size)
        assertEquals(List(2) { "Connection string (hidden): " }, io.passwordPrompts)

        val out = io.stdout.toString()
        assertFalse(out.contains("secret-pw"))
        assertTrue(
            out.contains(
                "Parsed PostgreSQL connection string: postgresql://u@db.example.com:5433/analytics",
            ),
        )
        assertTrue(out.contains("6 preserved from URL ("))
        assertTrue(out.contains("+1 more"))
        assertTrue(out.contains("(from connection string)"))
    }

    @Test
    fun pasteConnectionStringPromptsMissingFieldsAndHonorsPasswordFile() = runBlocking {
        withTempDir { dir ->
            val pwFile = writeOwnerOnlyPasswordFile(dir, "file-override-secret")
            val service = RecordingSafeDbService()
            val io = ScriptedCliIo {
                "Choice [1]: " answers "2"
                secret("Connection string (hidden): ", "postgresql://u@bad host:5432/app")
                secret(
                    "Connection string (hidden): ",
                    "jdbc:oracle:thin:urluser/urlpw@tcps://db.oracle.com:2484/FREEPDB1" +
                        "?encrypt=ignored&oracle.net.ssl_server_dn_match=false",
                )
                "Oracle wallet: " answers "/wallets/ora"
                "Name [FREEPDB1]: " answers "Oracle Pasted"
                "Test and save?" answers "y"
            }

            val exitCode =
                addConnection(
                    flags = ConnectionAddFlags(passwordFile = pwFile.toString()),
                    service = service,
                    io = io,
                    tty = true,
                    envBackend = null,
                )
            io.assertExhausted()
            assertEquals(0, exitCode)
            val saved = service.connections.single()
            assertEquals("Oracle Pasted", saved.name)
            assertEquals("/wallets/ora", saved.transportSecurity.oracleWalletLocation)
            assertEquals("file-override-secret", service.passwords[saved.id])
            assertFalse(io.stdout.toString().contains("urlpw"))
            assertFalse(io.stdout.toString().contains("file-override-secret"))
            assertTrue(io.stdout.toString().contains("(from --password-file)"))

            // URL without username or password on remote host with disabled TLS
            val noUserService = RecordingSafeDbService()
            val noUserIo = ScriptedCliIo {
                "Choice [1]: " answers "paste"
                secret(
                    "Connection string (hidden): ",
                    "postgresql://db.example.com:5432/app?sslmode=disable",
                )
                "Username: " answers "ro"
                "Name [app]: " answers ""
                secret("Password (input hidden): ", "entered-secret")
                "Test and save?" answers "y"
            }
            assertEquals(
                0,
                addConnection(
                    ConnectionAddFlags(),
                    noUserService,
                    noUserIo,
                    tty = true,
                    envBackend = null,
                ),
            )
            noUserIo.assertExhausted()
            assertEquals("ro", noUserService.connections.single().username)
            assertEquals("entered-secret", noUserService.passwords.values.single())
            assertTrue(
                noUserIo.stdout.toString().contains("transport is disabled for a non-local host"),
            )
        }
    }

    @Test
    fun pasteBlankInputSwitchesToGuidedSetup() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo {
            "Choice [1]: " answers "2"
            secret("Connection string (hidden): ", "   ")
            "Dialect [1-5 or name]: " answers "postgres"
            "Host [localhost]: " answers ""
            "Port [5432]: " answers ""
            "Database: " answers "app"
            "Username: " answers "ro"
            "Name [app]: " answers ""
            "Transport [" answers ""
            secret("Password (input hidden): ", "pw")
            "Test and save?" answers "y"
        }

        assertEquals(
            0,
            addConnection(ConnectionAddFlags(), service, io, tty = true, envBackend = null),
        )
        io.assertExhausted()
        assertTrue(io.stdout.toString().contains("Switching to guided setup."))
        assertEquals(Dialect.Postgres, service.connections.single().dialect)
    }

    @Test
    fun pasteRedactsSecretsOnMalformedDb2AndMarkerlessOracleUrls() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo {
            "Choice [1]: " answers "2"
            secret(
                "Connection string (hidden): ",
                "jdbc:db2://host:50000/DB:user=u;password:Db2Secret;",
            )
            secret(
                "Connection string (hidden): ",
                "jdbc:oracle:thin:scott/Ora?Secret@localhost:1521/FREEPDB1",
            )
            "Name [FREEPDB1]: " answers ""
            "Test and save?" answers "y"
        }

        assertEquals(
            0,
            addConnection(ConnectionAddFlags(), service, io, tty = true, envBackend = null),
        )
        io.assertExhausted()

        val saved = service.connections.single()
        assertEquals("Ora?Secret", service.passwords[saved.id])
        val out = io.stdout.toString()
        assertFalse(out.contains("Db2Secret"))
        assertFalse(out.contains("Ora?Secret"))
        assertTrue(out.contains("jdbc:oracle:thin:@localhost:1521/FREEPDB1"))
    }

    @Test
    fun nameFlagStillShowsEntryMenuAndEditCanClearUrlParams() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo {
            "Choice [1]: " answers "2"
            secret(
                "Connection string (hidden): ",
                "postgresql://u:pw@localhost:5432/app?application_name=mcp&connectTimeout=5",
            )
            "Test and save?" answers "e"
            "Field [0]: " answers "9"
            "Field [0]: " answers "c"
            "Test and save?" answers "y"
        }

        assertEquals(
            0,
            addConnection(
                flags = ConnectionAddFlags(name = "Named Paste"),
                service = service,
                io = io,
                tty = true,
                envBackend = null,
            ),
        )
        io.assertExhausted()
        val saved = service.connections.single()
        assertEquals("Named Paste", saved.name)
        assertTrue(saved.driverProperties.isEmpty())
        assertTrue(io.stdout.toString().contains("Cleared URL driver parameters."))
    }

    @Test
    fun partialFlagsAskOnlyMissingRequiredApplyDefaultsAndShowReview() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo {
            "Database: " answers "app"
            secret("Password (input hidden): ", "partial-secret")
            "Test and save?" answers "e"
            "Field [0]: " answers "2"
            "Host [localhost]: " answers "db.example.com"
            "Test and save?" answers "y"
        }

        val exitCode =
            addConnection(
                flags =
                    ConnectionAddFlags(
                        dialect = "pg",
                        port = 55432,
                        username = "readonly",
                    ),
                service = service,
                io = io,
                tty = true,
                envBackend = null,
            )
        io.assertExhausted()
        assertEquals(0, exitCode)
        val saved = service.connections.single()
        assertEquals(Dialect.Postgres, saved.dialect)
        assertEquals("db.example.com", saved.host)
        assertEquals(55432, saved.port)
        assertEquals("app", saved.database)
        assertEquals("readonly", saved.username)
        assertEquals("app", saved.name)
        assertEquals(TransportSecurityMode.Disabled, saved.transportSecurity.mode)
        assertFalse(io.stdout.toString().contains("partial-secret"))
    }

    @Test
    fun onlyPasswordMissingShowsReviewIncludingAutoDisambiguatedName() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo {
            secret("Password (input hidden): ", "fast-secret")
            "Test and save?" answers ""
        }

        val exitCode =
            addConnection(
                flags =
                    ConnectionAddFlags(
                        dialect = "postgres",
                        database = "app",
                        username = "readonly",
                    ),
                service = service,
                io = io,
                tty = true,
                envBackend = null,
            )
        io.assertExhausted()
        assertEquals(0, exitCode)
        val saved = service.connections.single()
        assertEquals("localhost", saved.host)
        assertEquals(5432, saved.port)
        assertEquals("app", saved.name)
        assertEquals(TransportSecurityMode.Disabled, saved.transportSecurity.mode)
        assertEquals("fast-secret", service.passwords[saved.id])
        assertTrue(io.stdout.toString().contains("Review connection:"))

        val collisionService =
            RecordingSafeDbService().apply {
                connections += sampleMcpConnection(id = "c1", name = "app")
            }
        val collisionIo = ScriptedCliIo {
            secret("Password (input hidden): ", "fast-secret")
            "Test and save?" answers ""
        }

        val collisionExit =
            addConnection(
                flags =
                    ConnectionAddFlags(
                        dialect = "postgres",
                        database = "app",
                        username = "readonly",
                    ),
                service = collisionService,
                io = collisionIo,
                tty = true,
                envBackend = null,
            )
        collisionIo.assertExhausted()
        assertEquals(0, collisionExit)
        val disambiguated = collisionService.connections.last()
        assertEquals("app (localhost)", disambiguated.name)
        assertEquals("fast-secret", collisionService.passwords[disambiguated.id])
        val collisionOut = collisionIo.stdout.toString()
        assertTrue(collisionOut.contains("Review connection:"))
        val reviewSection =
            collisionOut.substringAfter("Review connection:").substringBefore("Testing connection")
        assertTrue(reviewSection.contains("app (localhost)"))
    }

    @Test
    fun explicitTransportFlagNormalizesAndWarnsOnRemoteDisabledInInteractiveMode() = runBlocking {
        val mssqlService = RecordingSafeDbService()
        val mssqlIo = ScriptedCliIo {
            "Username: " answers "sa"
            secret("Password (input hidden): ", "mssql-secret")
            "Test and save?" answers "y"
        }
        assertEquals(
            0,
            addConnection(
                flags =
                    ConnectionAddFlags(
                        dialect = "mssql",
                        host = "db.example.com",
                        database = "app",
                        transport = "verify-ca",
                    ),
                service = mssqlService,
                io = mssqlIo,
                tty = true,
                envBackend = null,
            ),
        )
        mssqlIo.assertExhausted()
        assertEquals(
            TransportSecurityMode.VerifyIdentity,
            mssqlService.connections.single().transportSecurity.mode,
        )
        assertTrue(mssqlIo.stdout.toString().contains("Note: SQL Server"))

        val remoteDisabledService = RecordingSafeDbService()
        val remoteDisabledIo = ScriptedCliIo {
            "Username: " answers "ro"
            secret("Password (input hidden): ", "pg-secret")
            "Test and save?" answers "y"
        }
        assertEquals(
            0,
            addConnection(
                flags =
                    ConnectionAddFlags(
                        dialect = "postgres",
                        host = "db.example.com",
                        database = "app",
                        transport = "off",
                    ),
                service = remoteDisabledService,
                io = remoteDisabledIo,
                tty = true,
                envBackend = null,
            ),
        )
        remoteDisabledIo.assertExhausted()
        assertTrue(
            remoteDisabledIo.stdout
                .toString()
                .contains("transport is disabled for a non-local host"),
        )
    }

    @Test
    fun invalidExplicitHostOrDatabaseFlagExits2BeforePrompts() = runBlocking {
        val hostService = RecordingSafeDbService()
        val hostIo = ScriptedCliIo {}
        val hostCmd = parseMcpArgs(arrayOf("setup", "--dialect", "postgres", "--host", "bad host"))
        assertEquals(
            2,
            executeMcpCommand(hostCmd, hostService, hostIo, tty = true, envBackend = null),
        )
        hostIo.assertExhausted()
        assertTrue(hostIo.stderr.toString().contains("Invalid --host:"))

        val dbService = RecordingSafeDbService()
        val dbIo = ScriptedCliIo {}
        val dbCmd = parseMcpArgs(arrayOf("setup", "--dialect", "db2", "--database", "BAD:DB"))
        assertEquals(2, executeMcpCommand(dbCmd, dbService, dbIo, tty = true, envBackend = null))
        dbIo.assertExhausted()
        assertTrue(dbIo.stderr.toString().contains("Invalid --database:"))

        // Flag valid generically, invalid once dialect is chosen interactively
        val deferredDbService = RecordingSafeDbService()
        val deferredDbIo = ScriptedCliIo { "Dialect [1-5 or name]: " answers "5" }
        val deferredDbCmd = parseMcpArgs(arrayOf("setup", "--database", "BAD:DB"))
        assertEquals(
            2,
            executeMcpCommand(
                deferredDbCmd,
                deferredDbService,
                deferredDbIo,
                tty = true,
                envBackend = null,
            ),
        )
        deferredDbIo.assertExhausted()
        assertTrue(deferredDbIo.stderr.toString().contains("Invalid --database:"))

        val deferredHostService = RecordingSafeDbService()
        val deferredHostIo = ScriptedCliIo { "Dialect [1-5 or name]: " answers "oracle" }
        val deferredHostCmd = parseMcpArgs(arrayOf("setup", "--host", "host\u00e9.example.com"))
        assertEquals(
            2,
            executeMcpCommand(
                deferredHostCmd,
                deferredHostService,
                deferredHostIo,
                tty = true,
                envBackend = null,
            ),
        )
        deferredHostIo.assertExhausted()
        assertTrue(deferredHostIo.stderr.toString().contains("Invalid --host:"))
    }

    @Test
    fun duplicateNameFlagFailsFastBeforePrompts() = runBlocking {
        val service = RecordingSafeDbService()
        service.connections += sampleMcpConnection(id = "c1", name = "Prod")
        val io = ScriptedCliIo {}
        val cmd = parseMcpArgs(arrayOf("setup", "--name", "  PROD  "))

        assertEquals(1, executeMcpCommand(cmd, service, io, tty = true, envBackend = null))
        io.assertExhausted()
        assertTrue(io.stderr.toString().contains("A connection named 'PROD' already exists"))
    }

    @Test
    fun reviewEditDialectUpdatesDefaultPortNormalizesTransportClearsParamsAndValidatesFields() =
        runBlocking {
            val service = RecordingSafeDbService()
            val io = ScriptedCliIo {
                "Choice [1]: " answers "2"
                secret(
                    "Connection string (hidden): ",
                    "postgresql://u:pw@db.example.com:5432/app:1?sslmode=verify-ca&application_name=mcp",
                )
                "Name [app:1]: " answers "Edited"
                // Same dialect keeps everything untouched
                "Test and save?" answers "e"
                "Field [0]: " answers "1"
                "Dialect [1-5 or name, default postgres]: " answers ""
                // Switch Postgres -> Db2: updates port 5432->50000, VerifyCa->VerifyIdentity,
                // clears params, rejects app:1
                "Test and save?" answers "e"
                "Field [0]: " answers "1"
                "Dialect [1-5 or name, default postgres]: " answers "5"
                "Database: " answers "SAFEDB"
                // Switch Db2 -> Oracle (non-ASCII host rejected on Oracle, wallet required)
                "Test and save?" answers "e"
                "Field [0]: " answers "2"
                "Host [db.example.com]: " answers "host\u00e9.example.com"
                "Test and save?" answers "e"
                "Field [0]: " answers "1"
                "Dialect [1-5 or name, default db2]: " answers "4"
                "Host [localhost]: " answers "ora.example.com"
                "Oracle wallet: " answers "/wallets/ora"
                "Test and save?" answers "y"
            }

            assertEquals(
                0,
                addConnection(ConnectionAddFlags(), service, io, tty = true, envBackend = null),
            )
            io.assertExhausted()
            val saved = service.connections.single()
            assertEquals(Dialect.Oracle, saved.dialect)
            assertEquals("ora.example.com", saved.host)
            assertEquals(1521, saved.port)
            assertEquals("SAFEDB", saved.database)
            assertEquals(TransportSecurityMode.VerifyIdentity, saved.transportSecurity.mode)
            assertEquals("/wallets/ora", saved.transportSecurity.oracleWalletLocation)
            assertTrue(saved.driverProperties.isEmpty())
            val out = io.stdout.toString()
            assertTrue(out.contains("Updated port to 50000 (Db2 default)."))
            assertTrue(out.contains("Cleared URL driver parameters after dialect change."))
            assertTrue(out.contains("Host needs updating for Oracle:"))
            assertTrue(out.contains("Database needs updating for Db2:"))
        }

    @Test
    fun editMenuPreservesCurrentValuesOnEnterAndPromptsWalletWhenEnablingOracleTcps() =
        runBlocking {
            val service = RecordingSafeDbService()
            val io = ScriptedCliIo {
                "Choice [1]: " answers "1"
                "Dialect [1-5 or name]: " answers "oracle"
                "Host [localhost]: " answers ""
                "Port [1521]: " answers ""
                "Service name: " answers "FREEPDB1"
                "Username: " answers "scott"
                "Name [FREEPDB1]: " answers ""
                "Transport [" answers ""
                secret("Password (input hidden): ", "pw1")
                // Field 0 (Done immediately)
                "Test and save?" answers "e"
                "Field [0]: " answers "0"
                // Invalid field + empty-params 'c' warning, then preserve
                // host/port/service/user/name on Enter
                "Test and save?" answers "e"
                "Field [0]: " answers "bad"
                "Field [0]: " answers "c"
                "Field [0]: " answers "2"
                "Host [localhost]: " answers ""
                "Test and save?" answers "e"
                "Field [0]: " answers "3"
                "Port [1521]: " answers ""
                "Test and save?" answers "e"
                "Field [0]: " answers "4"
                "Service name [FREEPDB1]: " answers ""
                "Test and save?" answers "e"
                "Field [0]: " answers "5"
                "Username [scott]: " answers ""
                "Test and save?" answers "e"
                "Field [0]: " answers "6"
                "Name [FREEPDB1]: " answers ""
                // Switch transport disabled -> verify-identity (prompts wallet)
                "Test and save?" answers "e"
                "Field [0]: " answers "7"
                "Transport [" answers "1"
                "Oracle wallet: " answers "/wallets/initial"
                // Edit wallet keeping default on Enter
                "Test and save?" answers "e"
                "Field [0]: " answers "9"
                "Oracle wallet [/wallets/initial]: " answers ""
                // Confirm remote host warning when editing host under disabled transport
                "Test and save?" answers "e"
                "Field [0]: " answers "7"
                "Transport [" answers "disabled"
                "Test and save?" answers "e"
                "Field [0]: " answers "2"
                "Host [localhost]: " answers "remote.example.com"
                "Test and save?" answers "y"
            }

            assertEquals(
                0,
                addConnection(ConnectionAddFlags(), service, io, tty = true, envBackend = null),
            )
            io.assertExhausted()
            val saved = service.connections.single()
            assertEquals("remote.example.com", saved.host)
            assertEquals(TransportSecurityMode.Disabled, saved.transportSecurity.mode)
            assertNull(saved.transportSecurity.oracleWalletLocation)
            assertTrue(io.stdout.toString().contains("consider updating Transport (7)"))
        }

    @Test
    fun testFailureSupportsEditRetryAndRetrySameWithTargetedTips() = runBlocking {
        var attempt = 0
        val service =
            object : RecordingSafeDbService() {
                override suspend fun testConnection(def: ConnectionDef, password: String?): String {
                    tested = def to password
                    attempt += 1
                    return when (attempt) {
                        1 -> throw IllegalStateException("authentication failed for user readonly")
                        2 -> throw IllegalStateException("TLS handshake failed: unknown CA")
                        else -> "ok"
                    }
                }
            }
        val io = ScriptedCliIo {
            "Choice [1]: " answers "1"
            "Dialect [1-5 or name]: " answers "postgres"
            "Host [localhost]: " answers "db.example.com"
            "Port [5432]: " answers ""
            "Database: " answers "app"
            "Username: " answers "readonly"
            "Name [app]: " answers ""
            "Transport [" answers "1"
            secret("Password (input hidden): ", "wrong")
            "Test and save?" answers "y"
            "Choice [1]: " answers "1"
            "Field [0]: " answers "8"
            secret("Password (input hidden): ", "fixed")
            "Test and save?" answers "y"
            "Choice [1]: " answers "invalid"
            "Choice [1]: " answers "2"
        }

        assertEquals(
            0,
            addConnection(ConnectionAddFlags(), service, io, tty = true, envBackend = null),
        )
        io.assertExhausted()
        assertEquals(3, attempt)
        assertEquals("fixed", service.passwords.values.single())
        val out = io.stdout.toString()
        assertTrue(out.contains("Tip: Check Username (5) and Password (8)."))
        assertTrue(out.contains("Tip: Check Transport (7) —"))

        assertEquals(
            "Tip: Check Transport (7) and Oracle wallet (9).",
            failureTip("Oracle wallet error", Dialect.Oracle),
        )
        assertEquals(
            "Tip: Check Host (2), Port (3), and ensure the database server is reachable.",
            failureTip("Connection timed out", Dialect.Postgres),
        )
    }

    @Test
    fun saveFailureAfterSuccessfulTestExits1WithoutShowingRetryMenu() = runBlocking {
        val service =
            RecordingSafeDbService().apply {
                createError = IllegalStateException("disk full while writing credentials")
            }
        val io = ScriptedCliIo {
            "Choice [1]: " answers "1"
            "Dialect [1-5 or name]: " answers "postgres"
            "Host [localhost]: " answers ""
            "Port [5432]: " answers ""
            "Database: " answers "app"
            "Username: " answers "ro"
            "Name [app]: " answers ""
            "Transport [" answers ""
            secret("Password (input hidden): ", "s3cret")
            "Test and save?" answers "y"
        }

        val exitCode =
            executeMcpCommand(
                parseMcpArgs(arrayOf("setup")),
                service,
                io,
                tty = true,
                envBackend = null,
            )
        io.assertExhausted()
        assertEquals(1, exitCode)
        assertTrue(service.connections.isEmpty())
        val out = io.stdout.toString()
        assertTrue(out.contains("Connection test succeeded."))
        assertFalse(out.contains("Connection test failed"))
        assertFalse(out.contains("What would you like to do?"))
        assertTrue(io.stderr.toString().contains("disk full while writing credentials"))
    }

    @Test
    fun interactiveSetupRechecksDuplicateNameBeforeTesting() = runBlocking {
        var listCalls = 0
        var callsAtDuplicateReprompt = -1
        val service =
            object : RecordingSafeDbService() {
                override suspend fun listConnections(): List<ConnectionDef> {
                    listCalls += 1
                    return if (listCalls >= 2) {
                        listOf(sampleMcpConnection(id = "c1", name = "app"))
                    } else {
                        emptyList()
                    }
                }
            }
        val baseIo = ScriptedCliIo {
            "Choice [1]: " answers "1"
            "Dialect [1-5 or name]: " answers "postgres"
            "Host [localhost]: " answers ""
            "Port [5432]: " answers ""
            "Database: " answers "app"
            "Username: " answers "ro"
            "Name [app]: " answers ""
            "Transport [" answers ""
            secret("Password (input hidden): ", "s3cret")
            "Test and save?" answers "y"
            "Name [app (localhost)]: " answers ""
            "Test and save?" answers "y"
        }
        val io =
            object : CliIo by baseIo {
                override fun readLine(prompt: String): String? {
                    if (prompt.startsWith("Name [app (localhost)]: ")) {
                        callsAtDuplicateReprompt = listCalls
                    }
                    return baseIo.readLine(prompt)
                }
            }

        assertEquals(
            0,
            addConnection(ConnectionAddFlags(), service, io, tty = true, envBackend = null),
        )
        baseIo.assertExhausted()
        assertEquals("app (localhost)", service.connections.single().name)
        assertTrue(baseIo.stdout.toString().contains("A connection named 'app' already exists"))
        assertEquals(2, callsAtDuplicateReprompt)
        assertEquals(3, listCalls)

        // When Name is not edited and there is no duplicate-name retry, lazy fetchConnections()
        // avoids any pre-review listConnections() call (only initial + pre-test = 2 calls).
        var nonNameEditListCalls = 0
        val nonNameService =
            object : RecordingSafeDbService() {
                override suspend fun listConnections(): List<ConnectionDef> {
                    nonNameEditListCalls += 1
                    return emptyList()
                }
            }
        val nonNameIo = ScriptedCliIo {
            "Choice [1]: " answers "1"
            "Dialect [1-5 or name]: " answers "postgres"
            "Host [localhost]: " answers ""
            "Port [5432]: " answers ""
            "Database: " answers "app"
            "Username: " answers "ro"
            "Name [app]: " answers ""
            "Transport [" answers ""
            secret("Password (input hidden): ", "s3cret")
            "Test and save?" answers "e"
            "Field [0]: " answers "3"
            "Port [5432]: " answers ""
            "Test and save?" answers "y"
        }
        assertEquals(
            0,
            addConnection(
                ConnectionAddFlags(),
                nonNameService,
                nonNameIo,
                tty = true,
                envBackend = null,
            ),
        )
        nonNameIo.assertExhausted()
        assertEquals(2, nonNameEditListCalls)
    }

    @Test
    fun cancelAtReviewFailureMenuAndEofExits130WithCleanMessage() = runBlocking {
        // Cancel with 'n' at review
        val reviewCancelIo = ScriptedCliIo {
            "Choice [1]: " answers ""
            "Dialect [1-5 or name]: " answers "postgres"
            "Host [localhost]: " answers ""
            "Port [5432]: " answers ""
            "Database: " answers "app"
            "Username: " answers "ro"
            "Name [app]: " answers ""
            "Transport [" answers ""
            secret("Password (input hidden): ", "pw")
            "Test and save?" answers "n"
        }
        val reviewCancelSvc = RecordingSafeDbService()
        assertEquals(
            130,
            executeMcpCommand(
                parseMcpArgs(arrayOf("setup")),
                reviewCancelSvc,
                reviewCancelIo,
                tty = true,
                envBackend = null,
            ),
        )
        reviewCancelIo.assertExhausted()
        assertTrue(reviewCancelSvc.connections.isEmpty())
        assertEquals("Setup canceled; nothing was saved.\n", reviewCancelIo.stderr.toString())

        // Cancel with '3' at failure menu
        val failCancelIo = ScriptedCliIo {
            secret("Password (input hidden): ", "pw")
            "Test and save?" answers "y"
            "Choice [1]: " answers "3"
        }
        val failCancelSvc = RecordingSafeDbService().apply { testError = "connection refused" }
        val partialCmd =
            parseMcpArgs(
                arrayOf(
                    "setup",
                    "--dialect",
                    "postgres",
                    "--database",
                    "app",
                    "--username",
                    "ro",
                ),
            )
        assertEquals(
            130,
            executeMcpCommand(
                partialCmd,
                failCancelSvc,
                failCancelIo,
                tty = true,
                envBackend = null,
            ),
        )
        failCancelIo.assertExhausted()
        assertEquals("Setup canceled; nothing was saved.\n", failCancelIo.stderr.toString())

        // EOF on line prompt prints newline before stderr message
        val lineEofIo = ScriptedCliIo { eofAt("Choice [1]: ") }
        assertEquals(
            130,
            executeMcpCommand(
                parseMcpArgs(arrayOf("setup")),
                RecordingSafeDbService(),
                lineEofIo,
                tty = true,
                envBackend = null,
            ),
        )
        lineEofIo.assertExhausted()
        assertTrue(lineEofIo.stdout.toString().endsWith("\n"))
        assertEquals("Setup canceled; nothing was saved.\n", lineEofIo.stderr.toString())

        // EOF on secret prompt prints newline before stderr message
        val secretEofIo = ScriptedCliIo {
            "Choice [1]: " answers "2"
            secretEofAt("Connection string (hidden): ")
        }
        assertEquals(
            130,
            executeMcpCommand(
                parseMcpArgs(arrayOf("setup")),
                RecordingSafeDbService(),
                secretEofIo,
                tty = true,
                envBackend = null,
            ),
        )
        secretEofIo.assertExhausted()
        assertTrue(secretEofIo.stdout.toString().endsWith("\n"))
        assertEquals("Setup canceled; nothing was saved.\n", secretEofIo.stderr.toString())
    }

    @Test
    fun editingTransportOnLocalhostKeepsCurrentSelectionAndDoesNotRepeatDisabledDefault() =
        runBlocking {
            val service = RecordingSafeDbService()
            val io = ScriptedCliIo {
                "Choice [1]: " answers "1"
                "Dialect [1-5 or name]: " answers "postgres"
                "Host [localhost]: " answers ""
                "Port [5432]: " answers ""
                "Database: " answers "app"
                "Username: " answers "ro"
                "Name [app]: " answers ""
                "Transport [" answers "1"
                secret("Password (input hidden): ", "pg-secret")
                "Test and save?" answers "e"
                "Field [0]: " answers "7"
                "Transport [" answers ""
                "Test and save?" answers "y"
            }

            assertEquals(
                0,
                addConnection(ConnectionAddFlags(), service, io, tty = true, envBackend = null),
            )
            io.assertExhausted()
            val saved = service.connections.single()
            assertEquals("localhost", saved.host)
            assertEquals(TransportSecurityMode.VerifyIdentity, saved.transportSecurity.mode)
            val out = io.stdout.toString()
            val editSection = out.substringAfter("Edit which field?")
            assertTrue(editSection.contains("local host; keeping current selection on Enter"))
            assertFalse(editSection.contains("local host: disabled default"))
        }

    @Test
    fun failureTipMatchesDialectAndTransportCapabilities() {
        val tlsError = "TLS handshake failed"
        assertEquals(
            "Tip: Check Transport (7) — e.g. try disabled for local servers or verify-ca if hostname verification fails.",
            failureTip(tlsError, Dialect.Postgres),
        )
        assertEquals(
            "Tip: Check Transport (7) — e.g. try disabled for local servers or verify-ca if hostname verification fails.",
            failureTip(tlsError, Dialect.MySql),
        )
        val mssqlTip = failureTip(tlsError, Dialect.Mssql)
        assertEquals(
            "Tip: Check Transport (7) — e.g. try disabled for local servers or encrypt-only if certificate verification fails.",
            mssqlTip,
        )
        assertTrue(mssqlTip.contains("encrypt-only"))
        assertFalse(mssqlTip.contains("verify-ca"))

        val db2Tip = failureTip(tlsError, Dialect.Db2)
        assertEquals(
            "Tip: Check Transport (7) — e.g. try disabled for local servers, or ensure the server certificate is trusted by the JVM.",
            db2Tip,
        )
        assertFalse(db2Tip.contains("verify-ca"))

        val oracleTcpsTip =
            failureTip(tlsError, Dialect.Oracle, TransportSecurityMode.VerifyIdentity)
        assertEquals("Tip: Check Transport (7) and Oracle wallet (9).", oracleTcpsTip)
        assertTrue(oracleTcpsTip.contains("(7)"))
        assertTrue(oracleTcpsTip.contains("(9)"))

        val oracleDisabledTip = failureTip(tlsError, Dialect.Oracle, TransportSecurityMode.Disabled)
        assertEquals(
            "Tip: Check Transport (7) to enable TCPS and configure an Oracle wallet.",
            oracleDisabledTip,
        )
        assertTrue(oracleDisabledTip.contains("(7)"))
        assertFalse(oracleDisabledTip.contains("(9)"))
    }

    @Test
    fun unusedOracleWalletFlagWarnsAndSavesNullInInteractiveMode() = runBlocking {
        val oracleService = RecordingSafeDbService()
        val oracleIo = ScriptedCliIo {
            secret("Password (input hidden): ", "ora-secret")
            "Test and save?" answers "y"
        }
        assertEquals(
            0,
            addConnection(
                flags =
                    ConnectionAddFlags(
                        dialect = "oracle",
                        host = "localhost",
                        database = "FREEPDB1",
                        username = "scott",
                        transport = "disabled",
                        oracleWallet = "/w",
                    ),
                service = oracleService,
                io = oracleIo,
                tty = true,
                envBackend = null,
            ),
        )
        oracleIo.assertExhausted()
        assertNull(oracleService.connections.single().transportSecurity.oracleWalletLocation)
        assertTrue(
            oracleIo.stdout
                .toString()
                .contains(
                    "Note: --oracle-wallet is ignored unless Oracle TCPS transport is enabled.",
                ),
        )

        val pgService = RecordingSafeDbService()
        val pgIo = ScriptedCliIo {
            secret("Password (input hidden): ", "pg-secret")
            "Test and save?" answers "y"
        }
        assertEquals(
            0,
            addConnection(
                flags =
                    ConnectionAddFlags(
                        dialect = "postgres",
                        host = "db.example.com",
                        database = "app",
                        username = "ro",
                        oracleWallet = "/w",
                    ),
                service = pgService,
                io = pgIo,
                tty = true,
                envBackend = null,
            ),
        )
        pgIo.assertExhausted()
        assertNull(pgService.connections.single().transportSecurity.oracleWalletLocation)
        assertTrue(
            pgIo.stdout
                .toString()
                .contains(
                    "Note: --oracle-wallet is ignored unless Oracle TCPS transport is enabled.",
                ),
        )
    }

    @Test
    fun pasteValidationRepromptsInvalidHostAndDatabaseAndRedactsOraclePasswordWithSpecialChars() =
        runBlocking {
            val service = RecordingSafeDbService()
            val io = ScriptedCliIo {
                "Choice [1]: " answers "2"
                secret(
                    "Connection string (hidden): ",
                    "jdbc:oracle:thin:u/p@//host_\u00e9.example.com:1521/FREEPDB1",
                )
                secret(
                    "Connection string (hidden): ",
                    "postgresql://u:p@localhost:5432/bad%3Bdb",
                )
                secret(
                    "Connection string (hidden): ",
                    "jdbc:oracle:thin:scott/p@1/x?2@localhost:1521/FREEPDB1",
                )
                "Name [FREEPDB1]: " answers ""
                "Test and save?" answers "y"
            }

            assertEquals(
                0,
                addConnection(ConnectionAddFlags(), service, io, tty = true, envBackend = null),
            )
            io.assertExhausted()

            val saved = service.connections.single()
            assertEquals(Dialect.Oracle, saved.dialect)
            assertEquals("localhost", saved.host)
            assertEquals("FREEPDB1", saved.database)
            assertEquals("scott", saved.username)
            assertEquals("p@1/x?2", service.passwords[saved.id])

            val out = io.stdout.toString()
            assertTrue(out.contains("Host contains invalid characters"))
            assertTrue(out.contains("';'"))
            assertFalse(out.contains("1/x?2"))
            assertFalse(out.contains("p@1/x?2"))
        }

    @Test
    fun prompterAskHandlesNullExceptionMessageWithoutNpeAndReprompts() {
        val io = ScriptedCliIo {
            "Port: " answers "bad"
            "Port: " answers "5432"
        }
        val prompter = Prompter(io)
        var attempts = 0
        val parsed =
            prompter.ask("Port: ") { raw ->
                attempts += 1
                if (raw == "bad") {
                    Result.failure(IllegalArgumentException())
                } else {
                    Result.success(raw.toInt())
                }
            }
        io.assertExhausted()
        assertEquals(5432, parsed)
        assertEquals(2, attempts)
        assertTrue(io.stdout.toString().contains("IllegalArgumentException"))
    }
}

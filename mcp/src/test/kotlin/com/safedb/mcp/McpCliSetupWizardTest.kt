package com.safedb.mcp

import com.safedb.adapter.ConnectionFailedException
import com.safedb.adapter.ConnectionFailureKind
import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.TransportSecurityMode
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathBuilderException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateExpiredException
import java.sql.SQLException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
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
            detectAnsiSupport(tty = false, osName = "Linux", env = mapOf("FORCE_COLOR" to "1")),
        )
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
        assertFalse(
            detectAnsiSupport(
                tty = true,
                osName = "Windows 11",
                env = mapOf("FORCE_COLOR" to "0", "WT_SESSION" to "guid"),
            ),
        )
        assertFalse(
            detectAnsiSupport(
                tty = true,
                osName = "Windows 11",
                env = mapOf("FORCE_COLOR" to "false", "WT_SESSION" to "guid"),
            ),
        )
        assertFalse(
            detectAnsiSupport(tty = true, osName = "Linux", env = mapOf("FORCE_COLOR" to "0")),
        )
        assertFalse(
            detectAnsiSupport(tty = true, osName = "Linux", env = mapOf("FORCE_COLOR" to "  0  ")),
        )
        assertFalse(
            detectAnsiSupport(tty = true, osName = "Linux", env = mapOf("FORCE_COLOR" to "false")),
        )
        assertFalse(
            detectAnsiSupport(tty = true, osName = "Linux", env = mapOf("FORCE_COLOR" to "FALSE")),
        )
        assertFalse(
            detectAnsiSupport(tty = true, osName = "Mac OS X", env = mapOf("FORCE_COLOR" to "0")),
        )
        assertTrue(
            detectAnsiSupport(tty = true, osName = "Linux", env = mapOf("FORCE_COLOR" to "")),
        )
        assertFalse(
            detectAnsiSupport(tty = true, osName = "Windows 11", env = mapOf("FORCE_COLOR" to "")),
        )
        assertTrue(
            detectAnsiSupport(tty = true, osName = "Linux", env = mapOf("FORCE_COLOR" to "   ")),
        )
        assertFalse(
            detectAnsiSupport(
                tty = true,
                osName = "Windows 11",
                env = mapOf("FORCE_COLOR" to "   "),
            ),
        )
        assertTrue(
            detectAnsiSupport(
                tty = true,
                osName = "Windows 11",
                env = mapOf("FORCE_COLOR" to "", "WT_SESSION" to "guid"),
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
                    "?sslmode=verify-full&application_name=mcp&currentSchema=reporting" +
                    "&targetServerType=preferSecondary&assumeMinServerVersion=16" +
                    "&defaultRowFetchSize=256&tcpKeepAlive=true&connectTimeout=5",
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
        assertTrue(out.contains("Driver parameter 'connectTimeout' is managed by Safe-DB"))
        assertTrue(out.contains("6 preserved from URL ("))
        assertTrue(out.contains("+1 more"))
        assertTrue(out.contains("(from connection string)"))
    }

    @Test
    fun pasteConnectionStringHonorsPasswordFileOverrideAndPromptsOracleWallet() = runBlocking {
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
        }
    }

    @Test
    fun pasteConnectionStringPromptsMissingCredentialsAndWarnsOnRemoteDisabled() = runBlocking {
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
        val out = io.stdout.toString()
        assertTrue(
            out.contains("Choose a field number, c to clear URL parameters, or 0 to return."),
        )
        assertTrue(out.contains("Cleared URL driver parameters."))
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
    fun onlyPasswordMissingShowsReviewWithDefaultName() = runBlocking {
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
    }

    @Test
    fun onlyPasswordMissingShowsReviewWithAutoDisambiguatedName() = runBlocking {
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
    fun explicitTransportFlagNormalizesUnsupportedModeInInteractiveMode() = runBlocking {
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
        val out = mssqlIo.stdout.toString()
        assertTrue(out.contains("Note: SQL Server"))
        assertTrue(out.contains("normalizing to verify-identity"))
        assertFalse(out.contains("is shown as"))
    }

    @Test
    fun explicitDisabledTransportFlagWarnsOnRemoteHostInInteractiveMode() = runBlocking {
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
    fun editMenuDoneAndInvalidChoicesWithoutUrlParams() = runBlocking {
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
            "Test and save?" answers "e"
            "Field [0]: " answers "0"
            "Test and save?" answers "e"
            "Field [0]: " answers "bad"
            "Field [0]: " answers "c"
            "Field [0]: " answers ""
            "Test and save?" answers "y"
        }

        assertEquals(
            0,
            addConnection(ConnectionAddFlags(), service, io, tty = true, envBackend = null),
        )
        io.assertExhausted()
        val out = io.stdout.toString()
        assertTrue(out.contains("Choose a field number or 0 to return."))
        assertFalse(out.contains("c to clear URL parameters"))
    }

    @Test
    fun editMenuPreservesExistingFieldValuesOnEnter() = runBlocking {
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
            "Test and save?" answers "e"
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
            "Test and save?" answers "y"
        }

        assertEquals(
            0,
            addConnection(ConnectionAddFlags(), service, io, tty = true, envBackend = null),
        )
        io.assertExhausted()
        val saved = service.connections.single()
        assertEquals("localhost", saved.host)
        assertEquals(1521, saved.port)
        assertEquals("FREEPDB1", saved.database)
        assertEquals("scott", saved.username)
        assertEquals("FREEPDB1", saved.name)
    }

    @Test
    fun editMenuEnablingOracleTcpsPromptsAndPreservesWallet() = runBlocking {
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
            "Test and save?" answers "e"
            "Field [0]: " answers "7"
            "Transport [" answers "1"
            "Oracle wallet: " answers "/wallets/initial"
            "Test and save?" answers "e"
            "Field [0]: " answers "9"
            "Oracle wallet [/wallets/initial]: " answers ""
            "Test and save?" answers "y"
        }

        assertEquals(
            0,
            addConnection(ConnectionAddFlags(), service, io, tty = true, envBackend = null),
        )
        io.assertExhausted()
        val saved = service.connections.single()
        assertEquals(TransportSecurityMode.VerifyIdentity, saved.transportSecurity.mode)
        assertEquals("/wallets/initial", saved.transportSecurity.oracleWalletLocation)
    }

    @Test
    fun editMenuDisablingOracleTcpsClearsWalletAndWarnsOnRemoteHost() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo {
            secret("Password (input hidden): ", "pw1")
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
            addConnection(
                flags =
                    ConnectionAddFlags(
                        dialect = "oracle",
                        host = "localhost",
                        database = "FREEPDB1",
                        username = "scott",
                        transport = "verify-identity",
                        oracleWallet = "/wallets/initial",
                    ),
                service = service,
                io = io,
                tty = true,
                envBackend = null,
            ),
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
    }

    @Test
    fun nonNameEditDoesNotFetchConnectionsBeforePreTestCheck() = runBlocking {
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
    fun cancelAtReviewPromptExits130WithoutSaving() = runBlocking {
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
    }

    @Test
    fun cancelAtConnectionFailureMenuExits130WithoutSaving() = runBlocking {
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
    }

    @Test
    fun eofOnLinePromptExits130WithCleanMessage() = runBlocking {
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
    }

    @Test
    fun eofOnSecretPromptExits130WithCleanMessage() = runBlocking {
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
    fun failureTipDoesNotMisclassifyHostnamesContainingSecurityKeywords() {
        val hostTip = "Tip: Check Host (2), Port (3), and ensure the database server is reachable."
        val hosts =
            listOf(
                "ssl-db.internal",
                "tls-db.corp",
                "wallet-db.example.com",
                "password-svc.local",
                "certificate-db.local",
                "handshake.internal",
                "ssl",
                "db.ssl.internal",
                "ssl_lab",
            )
        for (host in hosts) {
            assertEquals(
                hostTip,
                failureTip("Could not connect to $host:5432", Dialect.Postgres),
                "Expected host/port tip for $host",
            )
            assertEquals(
                hostTip,
                failureTip("Could not connect to $host:1521", Dialect.Oracle),
                "Expected host/port tip for Oracle $host",
            )
        }
        assertEquals(hostTip, failureTip("Could not connect to ::1:5432", Dialect.Postgres))
        assertEquals(hostTip, failureTip("Could not connect to [::1]:5432", Dialect.Postgres))
        for (raw in
            listOf(
                "UnknownHostException: ssl-db.internal",
                "UnknownHostException: wallet-db.example.com",
                "UnknownHostException: db.ssl.internal",
                "UnknownHostException: ssl.internal",
                "UnknownHostException: password-svc.local",
                "failed connecting to ssl_lab",
            )) {
            assertEquals(
                hostTip,
                failureTip(raw, Dialect.Postgres),
                "Expected host/port tip for $raw",
            )
        }
    }

    @Test
    fun failureTipPreservesTlsTipWhenHostnameContainsPassword() {
        assertEquals(
            "Tip: Check Transport (7) — e.g. try disabled for local servers or verify-ca if hostname verification fails.",
            failureTip(
                "Could not connect to password-svc.local:5432 (TLS handshake failed; check the transport setting)",
                Dialect.Postgres,
            ),
        )
        assertEquals(
            "Tip: Check Transport (7) — e.g. try disabled for local servers or verify-ca if hostname verification fails.",
            failureTip("Server does not support SSL.", Dialect.Postgres),
        )
        assertEquals(
            "Tip: Check Username (5) and Password (8).",
            failureTip("Authentication failed for user ssl_reader", Dialect.Postgres),
        )
    }

    @Test
    fun failureTipUsesConnectionFailedExceptionKindAndDetectsOracleServiceErrors() {
        val authTip = "Tip: Check Username (5) and Password (8)."
        val hostTip = "Tip: Check Host (2), Port (3), and ensure the database server is reachable."
        val oracleServiceTip = "Tip: Check Service (4), Host (2), and Port (3)."

        assertEquals(
            authTip,
            failureTip(
                ConnectionFailedException("unrelated", kind = ConnectionFailureKind.Authentication),
                Dialect.Postgres,
            ),
        )
        assertEquals(
            "Tip: Check Transport (7) and Oracle wallet (9).",
            failureTip(
                ConnectionFailedException("unrelated", kind = ConnectionFailureKind.TlsHandshake),
                Dialect.Oracle,
                TransportSecurityMode.VerifyIdentity,
            ),
        )
        assertEquals(
            hostTip,
            failureTip(
                ConnectionFailedException(
                    "Could not connect to ssl-db.internal:5432",
                    kind = ConnectionFailureKind.Unreachable,
                ),
                Dialect.Postgres,
            ),
        )
        assertEquals(
            hostTip,
            failureTip(
                ConnectionFailedException(
                    "Could not connect to wallet-db.example.com:1521",
                    cause = RuntimeException("Connection refused"),
                    kind = ConnectionFailureKind.Unreachable,
                ),
                Dialect.Oracle,
            ),
        )

        val ora12514Cause = SQLException("listener rejected", "66000", 12514)
        assertEquals(
            oracleServiceTip,
            failureTip(
                ConnectionFailedException(
                    "Could not connect to db.oracle.com:1521",
                    cause = ora12514Cause,
                    kind = ConnectionFailureKind.Unreachable,
                ),
                Dialect.Oracle,
            ),
        )
        val chainedSql = SQLException("outer", "HY000", 0)
        chainedSql.setNextException(
            SQLException(
                "TNS:listener does not currently know of service requested in connect descriptor",
                "66000",
                12505,
            ),
        )
        assertEquals(oracleServiceTip, failureTip(chainedSql, Dialect.Oracle))
        assertEquals(
            oracleServiceTip,
            failureTip(RuntimeException("ORA-12514: unknown service"), Dialect.Oracle),
        )
        assertEquals(
            oracleServiceTip,
            failureTip(
                "ORA-12514: TNS:listener does not currently know of service requested in connect descriptor",
                Dialect.Oracle,
            ),
        )
        assertEquals(
            hostTip,
            failureTip("ORA-12514: unknown service", Dialect.Postgres),
        )
        assertEquals(hostTip, failureTip(IllegalStateException(), Dialect.Postgres))
    }

    @Test
    fun failureTipMatchesRealTlsStringsAndUnwrappedThrowableChainsWithoutHostnameFalsePositives() {
        val tlsTip =
            "Tip: Check Transport (7) — e.g. try disabled for local servers or verify-ca if hostname verification fails."
        val hostTip = "Tip: Check Host (2), Port (3), and ensure the database server is reachable."
        val oracleServiceTip = "Tip: Check Service (4), Host (2), and Port (3)."

        for (tlsMessage in
            listOf(
                "javax.net.ssl.SSLException: Connection reset",
                "javax.net.ssl.SSLPeerUnverifiedException: Hostname db.example.com not verified",
                "java.security.cert.CertificateExpiredException: NotAfter: 2024",
                "Protocol version TLSv1.2 is not supported",
                "No appropriate protocol for TLSv1.3",
                "SSLv3 is disabled",
                "The server certificates could not be verified",
                "Invalid X.509 cert chain",
                "Server requires require_secure_transport=ON",
                "Connections using insecure transport are prohibited while --require_secure_transport=ON.",
            )) {
            assertEquals(
                tlsTip,
                failureTip(tlsMessage, Dialect.Postgres),
                "Expected TLS tip for: $tlsMessage",
            )
        }

        for (nonTlsHostnameMessage in
            listOf(
                "UnknownHostException: ssl-db.internal",
                "UnknownHostException: tls-db.corp",
                "UnknownHostException: wallet-db.example.com",
                "UnknownHostException: db.ssl.internal",
                "UnknownHostException: ssl_lab",
                "UnknownHostException: tlsv1.internal",
                "UnknownHostException: x.509.internal",
                "UnknownHostException: sslv3-db.internal",
            )) {
            assertEquals(
                hostTip,
                failureTip(nonTlsHostnameMessage, Dialect.Postgres),
                "Expected host/port tip for: $nonTlsHostnameMessage",
            )
        }

        // Unwrapped SSL / Certificate throwables (kind == null) must return the TLS tip.
        for (tlsThrowable in
            listOf(
                SSLException("Connection reset"),
                SSLHandshakeException(null),
                SSLPeerUnverifiedException("Hostname db.example.com not verified"),
                CertificateExpiredException("NotAfter: 2024"),
                CertPathValidatorException("Path does not chain"),
                CertPathBuilderException("unable to find valid certification path"),
                RuntimeException("wrapper", SSLHandshakeException("Remote host closed connection")),
            )) {
            assertEquals(
                tlsTip,
                failureTip(tlsThrowable, Dialect.Postgres),
                "Expected TLS tip for ${tlsThrowable::class.java.simpleName}",
            )
        }

        // Unwrapped network unreachable throwables (kind == null) must return the Unreachable tip,
        // even when the hostname is a bare security keyword like "ssl" or "password".
        for (unreachableThrowable in
            listOf(
                UnknownHostException("ssl"),
                UnknownHostException("ssl: Name or service not known"),
                UnknownHostException("password"),
                UnknownHostException("ssl."),
                ConnectException("Connection refused"),
                NoRouteToHostException("No route to host"),
                PortUnreachableException("ICMP Port Unreachable"),
                SocketTimeoutException("connect timed out"),
            )) {
            assertEquals(
                hostTip,
                failureTip(unreachableThrowable, Dialect.Postgres),
                "Expected host/port tip for ${unreachableThrowable::class.java.simpleName}(${unreachableThrowable.message})",
            )
        }

        // Contrived Oracle hostnames containing ORA-12514 must still receive the Unreachable tip.
        assertEquals(
            hostTip,
            failureTip(
                ConnectionFailedException(
                    "Could not connect to ora-12514.internal:1521",
                    cause = ConnectException("Connection refused"),
                    kind = ConnectionFailureKind.Unreachable,
                ),
                Dialect.Oracle,
            ),
        )
        assertEquals(
            hostTip,
            failureTip(UnknownHostException("ora-12514.internal"), Dialect.Oracle),
        )
        assertEquals(
            hostTip,
            failureTip(UnknownHostException("ora-12514"), Dialect.Oracle),
        )
        assertEquals(
            oracleServiceTip,
            failureTip(
                ConnectionFailedException(
                    "ORA-12514: unknown service",
                    kind = ConnectionFailureKind.Unreachable,
                ),
                Dialect.Oracle,
            ),
        )

        // Cyclic throwable chains must terminate safely in failureTip.
        val cycleA = RuntimeException("cycle a")
        val cycleB = RuntimeException("cycle b", cycleA)
        cycleA.initCause(cycleB)
        assertEquals(hostTip, failureTip(cycleA, Dialect.Oracle))
    }

    @Test
    fun failureTipHardensTlsRegexBoundariesOracleUnknownHostAndWrappedChainsWhenKindIsNull() {
        val authTip = "Tip: Check Username (5) and Password (8)."
        val tlsTip =
            "Tip: Check Transport (7) — e.g. try disabled for local servers or verify-ca if hostname verification fails."
        val hostTip = "Tip: Check Host (2), Port (3), and ensure the database server is reachable."

        // Item 5A: Numeric-label / require_secure_transport hostnames must stay Unreachable while
        // SSLv2Hello and punctuated protocol versions still classify as TLS.
        for (hostnameMsg in
            listOf(
                "DNS lookup failed for require_secure_transport.internal",
                "DNS lookup failed for require_secure_transport-db.internal",
                "DNS lookup failed for db-require_secure_transport",
                "DNS lookup failed for db.require_secure_transport",
                "DNS lookup failed for tlsv1.0.internal",
                "DNS lookup failed for tlsv1.2.internal",
                "DNS lookup failed for tlsv1.3.corp",
                "DNS lookup failed for sslv3.0.internal",
                "DNS lookup failed for sslv2hello.internal",
                "DNS lookup failed for x.509.1.internal",
            )) {
            assertEquals(
                hostTip,
                failureTip(hostnameMsg, Dialect.MySql),
                "Expected Unreachable tip for: $hostnameMsg",
            )
        }
        for (tlsMsg in
            listOf(
                "SSLv2Hello is not supported",
                "Protocol version TLSv1.2.",
                "Invalid X.509.",
                "Connections using insecure transport are prohibited while --require_secure_transport=ON.",
            )) {
            assertEquals(
                tlsTip,
                failureTip(tlsMsg, Dialect.Postgres),
                "Expected TLS tip for: $tlsMsg",
            )
        }

        // Item 5B: Single-label host `ora-12514` echoed inside an Oracle SQLException wrapping
        // UnknownHostException must receive the Unreachable tip (not Oracle Service).
        val oracleEchoUhe =
            SQLException(
                "IO Error: Unknown host ora-12514",
                "08006",
                17002,
                UnknownHostException("ora-12514"),
            )
        assertEquals(
            hostTip,
            failureTip(
                ConnectionFailedException(
                    "Could not connect to ora-12514:1521",
                    cause = oracleEchoUhe,
                    kind = ConnectionFailureKind.Unreachable,
                ),
                Dialect.Oracle,
            ),
        )
        assertEquals(hostTip, failureTip(oracleEchoUhe, Dialect.Oracle))

        // Item 5C: When kind == null, inspect full throwable chain for SQL auth codes/states and
        // nested auth/TLS diagnostic messages.
        val wrappedSqlAuthCause =
            SQLException(
                "Failed to open connection",
                "08001",
                0,
                SQLException("ORA-01017: invalid username/password", "28000", 1017),
            )
        assertEquals(authTip, failureTip(wrappedSqlAuthCause, Dialect.Oracle))

        val wrappedSqlNextAuth = SQLException("Failed to open connection", "08001", 0)
        wrappedSqlNextAuth.setNextException(
            SQLException("Access denied for user 'alice'", "28000", 1045),
        )
        assertEquals(authTip, failureTip(wrappedSqlNextAuth, Dialect.MySql))

        val oracleAuthCodeWithout28 = SQLException("Failed to open connection", "72000", 1017)
        assertEquals(authTip, failureTip(oracleAuthCodeWithout28, Dialect.Oracle))

        val wrappedNonSqlAuth =
            RuntimeException(
                "Failed to open connection",
                RuntimeException("Access denied for user"),
            )
        assertEquals(authTip, failureTip(wrappedNonSqlAuth, Dialect.Postgres))

        val wrappedSqlTlsMsg =
            RuntimeException("Connection error", SQLException("SSL handshake failed", "08001", 0))
        assertEquals(tlsTip, failureTip(wrappedSqlTlsMsg, Dialect.Postgres))

        // Untyped ConnectionFailedException and plain exceptions strip connect-target prefixes.
        assertEquals(
            hostTip,
            failureTip(
                ConnectionFailedException("Could not connect to ssl-db.internal:5432", kind = null),
                Dialect.Postgres,
            ),
        )
        assertEquals(
            hostTip,
            failureTip(RuntimeException("Could not connect to ssl:5432"), Dialect.Postgres),
        )
    }

    @Test
    fun cliErrorMessageAndWizardTestFailureOmitTrailingColonForNullEmptyAndBlankMessages() =
        runBlocking {
            for (error in
                listOf(
                    RuntimeException(),
                    RuntimeException(""),
                    RuntimeException("   "),
                    RuntimeException("\t\n"),
                )) {
                assertEquals("java.lang.RuntimeException", error.cliErrorMessage())
            }

            // Prompter.ask uses cliErrorMessage() without trailing ": " or whitespace.
            val askIo = ScriptedCliIo {
                "Field: " answers "bad"
                "Field: " answers "ok"
            }
            val prompter = Prompter(askIo)
            val parsed =
                prompter.ask("Field: ") { raw ->
                    if (raw == "bad") Result.failure(RuntimeException("   "))
                    else Result.success(raw)
                }
            assertEquals("ok", parsed)
            assertEquals("java.lang.RuntimeException\n", askIo.stdout.toString())

            // reviewTestAndSave prints exact class name without trailing colon/whitespace.
            for (error in
                listOf(RuntimeException(), RuntimeException(""), RuntimeException("   "))) {
                var attempt = 0
                val service =
                    object : RecordingSafeDbService() {
                        override suspend fun testConnection(
                            def: ConnectionDef,
                            password: String?,
                        ): String {
                            attempt += 1
                            if (attempt == 1) throw error
                            return "ok"
                        }
                    }
                val io = ScriptedCliIo {
                    secret("Password (input hidden): ", "pw")
                    "Test and save?" answers "y"
                    "Choice [1]: " answers "2"
                }
                assertEquals(
                    0,
                    addConnection(
                        flags =
                            ConnectionAddFlags(
                                dialect = "postgres",
                                database = "app",
                                username = "ro",
                            ),
                        service = service,
                        io = io,
                        tty = true,
                        envBackend = null,
                        sharesDesktopStore = false,
                    ),
                )
                io.assertExhausted()
                val failureLine =
                    io.stdout.toString().lines().first { it.startsWith("Connection test failed:") }
                assertEquals("Connection test failed: java.lang.RuntimeException", failureLine)
            }
        }

    @Test
    fun interactiveUnreachableHostNamedSslDbShowsHostPortTip() = runBlocking {
        var attempt = 0
        val service =
            object : RecordingSafeDbService() {
                override suspend fun testConnection(def: ConnectionDef, password: String?): String {
                    attempt += 1
                    if (attempt == 1) {
                        throw ConnectionFailedException(
                            "Could not connect to ssl-db.internal:5432",
                            kind = ConnectionFailureKind.Unreachable,
                        )
                    }
                    return "ok"
                }
            }
        val io = ScriptedCliIo {
            secret("Password (input hidden): ", "pw")
            "Test and save?" answers "y"
            "Choice [1]: " answers "2"
        }

        assertEquals(
            0,
            addConnection(
                flags =
                    ConnectionAddFlags(
                        dialect = "postgres",
                        host = "ssl-db.internal",
                        database = "app",
                        username = "ro",
                    ),
                service = service,
                io = io,
                tty = true,
                envBackend = null,
            ),
        )
        io.assertExhausted()
        val out = io.stdout.toString()
        assertTrue(
            out.contains(
                "Tip: Check Host (2), Port (3), and ensure the database server is reachable.",
            ),
        )
        assertFalse(out.contains("Tip: Check Transport (7)"))
    }

    @Test
    fun unusedOracleWalletFlagWarnsWhenOracleTransportDisabled() = runBlocking {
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
    }

    @Test
    fun unusedOracleWalletFlagWarnsForNonOracleDialect() = runBlocking {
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
    fun editingCustomPortShowsDialectDefaultInHeaderAndCurrentPortInPrompt() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo {
            "Choice [1]: " answers "1"
            "Dialect [1-5 or name]: " answers "postgres"
            "Host [localhost]: " answers ""
            "Port [5432]: " answers "1"
            "Database: " answers "app"
            "Username: " answers "ro"
            "Name [app]: " answers ""
            "Transport [" answers ""
            secret("Password (input hidden): ", "pw")
            "Test and save?" answers "e"
            "Field [0]: " answers "3"
            "Port [1]: " answers ""
            "Test and save?" answers "y"
        }

        assertEquals(
            0,
            addConnection(ConnectionAddFlags(), service, io, tty = true, envBackend = null),
        )
        io.assertExhausted()
        assertEquals(1, service.connections.single().port)
        val editSection = io.stdout.toString().substringAfter("Edit which field?")
        assertTrue(editSection.contains("Port (PostgreSQL default: 5432)"))
        assertFalse(editSection.contains("PostgreSQL default: 1"))
    }

    @Test
    fun editingCustomPortAfterPasteAndDialectChangeShowsNewDialectDefault() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo {
            "Choice [1]: " answers "2"
            secret(
                "Connection string (hidden): ",
                "postgresql://u:pw@localhost:5433/app?sslmode=disable",
            )
            "Name [app]: " answers ""
            "Test and save?" answers "e"
            "Field [0]: " answers "1"
            "Dialect [1-5 or name, default postgres]: " answers "mysql"
            "Test and save?" answers "e"
            "Field [0]: " answers "3"
            "Port [5433]: " answers "3307"
            "Test and save?" answers "y"
        }

        assertEquals(
            0,
            addConnection(ConnectionAddFlags(), service, io, tty = true, envBackend = null),
        )
        io.assertExhausted()
        val saved = service.connections.single()
        assertEquals(Dialect.MySql, saved.dialect)
        assertEquals(3307, saved.port)
        val out = io.stdout.toString()
        assertTrue(out.contains("Port (MySQL default: 3306)"))
        assertFalse(out.contains("MySQL default: 5433"))
    }

    @Test
    fun ipv6PasteAndGuidedRenderBracketedHostPortInReviewAndTestStatus() = runBlocking {
        val pasteService = RecordingSafeDbService()
        val pasteIo = ScriptedCliIo {
            "Choice [1]: " answers "2"
            secret(
                "Connection string (hidden): ",
                "postgresql://u:pw@[::1]:5432/app?sslmode=disable",
            )
            "Name [app]: " answers ""
            "Test and save?" answers "y"
        }
        assertEquals(
            0,
            addConnection(
                ConnectionAddFlags(),
                pasteService,
                pasteIo,
                tty = true,
                envBackend = null,
            ),
        )
        pasteIo.assertExhausted()
        val pasteOut = pasteIo.stdout.toString()
        assertTrue(pasteOut.contains("Host:      [::1]:5432"))
        assertTrue(pasteOut.contains("Testing connection to [::1]:5432..."))
        assertFalse(pasteOut.contains("Host:      ::1:5432"))
        assertFalse(pasteOut.contains("Testing connection to ::1:5432..."))

        val guidedService = RecordingSafeDbService()
        val guidedIo = ScriptedCliIo {
            "Choice [1]: " answers "1"
            "Dialect [1-5 or name]: " answers "postgres"
            "Host [localhost]: " answers "[2001:db8::1]"
            "Port [5432]: " answers ""
            "Database: " answers "app"
            "Username: " answers "ro"
            "Name [app]: " answers ""
            "Transport [" answers "1"
            secret("Password (input hidden): ", "pw")
            "Test and save?" answers "y"
        }
        assertEquals(
            0,
            addConnection(
                ConnectionAddFlags(),
                guidedService,
                guidedIo,
                tty = true,
                envBackend = null,
            ),
        )
        guidedIo.assertExhausted()
        val guidedOut = guidedIo.stdout.toString()
        assertTrue(guidedOut.contains("Host:      [2001:db8::1]:5432"))
        assertTrue(guidedOut.contains("Testing connection to [2001:db8::1]:5432..."))
        assertFalse(guidedOut.contains("[[2001:db8::1]]"))
    }

    @Test
    fun pasteMysqlSslCaWarnsWithoutDesktopLaunchProfileGuidance() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo {
            "Choice [1]: " answers "2"
            secret(
                "Connection string (hidden): ",
                "mysql://u:pw@db.example.com:3306/app?ssl-ca=/tmp/ca.pem",
            )
            "Name [app]: " answers ""
            "Test and save?" answers "y"
        }

        assertEquals(
            0,
            addConnection(ConnectionAddFlags(), service, io, tty = true, envBackend = null),
        )
        io.assertExhausted()
        val out = io.stdout.toString()
        assertTrue(out.contains("JVM trust store"))
        assertFalse(out.contains("launch-profile JSON"))
    }

    @Test
    fun pasteUnrecognizedUrlAndOracleTnsReferenceGuidedSetupInsteadOfDesktopForm() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo {
            "Choice [1]: " answers "2"
            secret("Connection string (hidden): ", "//db.example.com:5432/app")
            secret(
                "Connection string (hidden): ",
                "jdbc:oracle:thin:@(DESCRIPTION=(ADDRESS=(HOST=h)))",
            )
            secret("Connection string (hidden): ", "postgresql://u:pw@localhost:5432/app")
            "Name [app]: " answers ""
            "Test and save?" answers "y"
        }

        assertEquals(
            0,
            addConnection(ConnectionAddFlags(), service, io, tty = true, envBackend = null),
        )
        io.assertExhausted()
        val out = io.stdout.toString()
        assertTrue(out.contains("Press Enter for guided setup"))
        assertFalse(out.contains("Enter connection details below"))
    }

    @Test
    fun cliTransportCompatibilityNoteDescribesNormalizationInsteadOfDropdown() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo {
            "Choice [1]: " answers "1"
            "Dialect [1-5 or name]: " answers "oracle"
            "Host [localhost]: " answers "ora.example.com"
            "Port [1521]: " answers ""
            "Service name: " answers "FREEPDB1"
            "Username: " answers "scott"
            "Name [FREEPDB1]: " answers ""
            "Transport [" answers "encrypt-only"
            "Oracle wallet: " answers "/wallets/ora"
            secret("Password (input hidden): ", "pw")
            "Test and save?" answers "e"
            "Field [0]: " answers "1"
            "Dialect [1-5 or name, default oracle]: " answers "db2"
            "Test and save?" answers "y"
        }

        assertEquals(
            0,
            addConnection(ConnectionAddFlags(), service, io, tty = true, envBackend = null),
        )
        io.assertExhausted()
        val out = io.stdout.toString()
        assertTrue(out.contains("normalizing to verify-ca"))
        assertTrue(out.contains("normalizing to verify-identity"))
        assertFalse(out.contains("is shown as"))
    }

    @Test
    fun oracleServiceValidationUsesServiceLabelInPastePromptDialectEditAndFlag() = runBlocking {
        val editService = RecordingSafeDbService()
        val editIo = ScriptedCliIo {
            "Choice [1]: " answers "2"
            secret(
                "Connection string (hidden): ",
                "jdbc:oracle:thin:scott/pw@localhost:1521/app%C3%A9",
            )
            secret(
                "Connection string (hidden): ",
                "postgresql://u:pw@localhost:5432/analytics%20db?sslmode=disable",
            )
            "Name [analytics db]: " answers "MyConn"
            "Test and save?" answers "e"
            "Field [0]: " answers "1"
            "Dialect [1-5 or name, default postgres]: " answers "oracle"
            "Service name: " answers "bad\u00e9"
            "Service name: " answers "FREEPDB1"
            "Test and save?" answers "y"
        }

        assertEquals(
            0,
            addConnection(ConnectionAddFlags(), editService, editIo, tty = true, envBackend = null),
        )
        editIo.assertExhausted()
        val out = editIo.stdout.toString()
        assertTrue(out.contains("Service contains invalid characters"))
        assertTrue(
            out.contains("Service needs updating for Oracle: Service contains invalid characters"),
        )
        assertTrue(out.contains("Service name contains invalid characters"))
        assertFalse(out.contains("Service needs updating for Oracle: Database"))

        val flagIo = ScriptedCliIo {}
        val flagCmd =
            parseMcpArgs(arrayOf("setup", "--dialect", "oracle", "--database", "app\u00e9"))
        assertEquals(
            2,
            executeMcpCommand(
                flagCmd,
                RecordingSafeDbService(),
                flagIo,
                tty = true,
                envBackend = null,
            ),
        )
        assertTrue(
            flagIo.stderr
                .toString()
                .contains("Invalid --database: Service contains invalid characters"),
        )
    }

    @Test
    fun pasteOracleSidWithQueryInPasswordIsRejectedWithoutLeakingSecret() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo {
            "Choice [1]: " answers "2"
            secret(
                "Connection string (hidden): ",
                "jdbc:oracle:thin:scott/MySecret?a=1@host:1521:ORCL",
            )
            secret(
                "Connection string (hidden): ",
                "jdbc:oracle:thin:scott/MySecret?a=1@localhost:1521/FREEPDB1#frag@1",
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
        assertEquals("localhost", saved.host)
        assertEquals("FREEPDB1", saved.database)
        assertEquals("MySecret?a=1", service.passwords[saved.id])
        val out = io.stdout.toString()
        assertFalse(out.contains("MySecret"))
        assertTrue(out.contains("jdbc:oracle:thin:@localhost:1521/FREEPDB1#frag@1"))
    }

    @Test
    fun pasteExplicitEmptyPasswordDisplaysEmptyLabelWithoutPrompting() = runBlocking {
        val service = RecordingSafeDbService()
        val io = ScriptedCliIo {
            "Choice [1]: " answers "2"
            secret("Connection string (hidden): ", "postgresql://u:@localhost:5432/app")
            "Name [app]: " answers ""
            "Test and save?" answers "e"
            "Field [0]: " answers "0"
            "Test and save?" answers "y"
        }

        assertEquals(
            0,
            addConnection(ConnectionAddFlags(), service, io, tty = true, envBackend = null),
        )
        io.assertExhausted()
        val saved = service.connections.single()
        assertEquals("", service.passwords[saved.id])
        assertEquals(listOf("Connection string (hidden): "), io.passwordPrompts)
        val out = io.stdout.toString()
        assertTrue(out.contains("Password:  (empty)"))
        assertTrue(out.contains("Password  (empty)"))
        assertFalse(out.contains("(from connection string)"))
    }

    @Test
    fun requiresOracleWalletMatchesOnlyOracleWithNonDisabledTransport() {
        for (dialect in Dialect.entries) {
            for (mode in TransportSecurityMode.entries) {
                val expected = dialect == Dialect.Oracle && mode != TransportSecurityMode.Disabled
                assertEquals(expected, requiresOracleWallet(dialect, mode), "$dialect / $mode")
                val draft =
                    SetupDraft(
                        dialect = dialect,
                        host = "localhost",
                        port = 1521,
                        database = "app",
                        username = "u",
                        name = "n",
                        transport = mode,
                        oracleWallet = null,
                        password = "",
                        passwordSource = PasswordSource.Empty,
                    )
                assertEquals(expected, draft.requiresOracleWallet, "draft $dialect / $mode")
            }
        }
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

    @Test
    fun pasteDropsRiskyPostgresAndMysqlDriverParametersAndOmitsParamsLine() = runBlocking {
        val pgService = RecordingSafeDbService()
        val pgIo = ScriptedCliIo {
            "Choice [1]: " answers "2"
            secret(
                "Connection string (hidden): ",
                "postgresql://u:pg-secret@db.example.com:5432/app" +
                    "?socketFactory=com.evil.F&options=-c%20default_transaction_read_only%3Doff",
            )
            "Name [app]: " answers ""
            "Test and save?" answers "y"
        }
        assertEquals(
            0,
            addConnection(ConnectionAddFlags(), pgService, pgIo, tty = true, envBackend = null),
        )
        pgIo.assertExhausted()
        val pgSaved = pgService.connections.single()
        assertTrue(pgSaved.driverProperties.isEmpty())
        val pgOut = pgIo.stdout.toString()
        assertTrue(
            pgOut.contains("socketFactory") && pgOut.contains("not supported for PostgreSQL"),
        )
        assertTrue(pgOut.contains("options") && pgOut.contains("not supported for PostgreSQL"))
        assertFalse(pgOut.contains("Params:"))
        assertFalse(pgOut.contains("pg-secret"))

        val mysqlService = RecordingSafeDbService()
        val mysqlIo = ScriptedCliIo {
            "Choice [1]: " answers "2"
            secret(
                "Connection string (hidden): ",
                "mysql://u:my-secret@db.example.com:3306/app" +
                    "?allowMultiQueries=true&allowLoadLocalInfile=true&readOnly=false&loggerFile=/tmp/x",
            )
            "Name [app]: " answers ""
            "Test and save?" answers "y"
        }
        assertEquals(
            0,
            addConnection(
                ConnectionAddFlags(),
                mysqlService,
                mysqlIo,
                tty = true,
                envBackend = null,
            ),
        )
        mysqlIo.assertExhausted()
        val mysqlSaved = mysqlService.connections.single()
        assertTrue(mysqlSaved.driverProperties.isEmpty())
        val mysqlOut = mysqlIo.stdout.toString()
        assertTrue(mysqlOut.contains("readOnly") && mysqlOut.contains("managed by Safe-DB"))
        assertTrue(
            mysqlOut.contains("allowMultiQueries") && mysqlOut.contains("not supported for MySQL"),
        )
        assertTrue(
            mysqlOut.contains("allowLoadLocalInfile") &&
                mysqlOut.contains("not supported for MySQL"),
        )
        assertTrue(mysqlOut.contains("loggerFile") && mysqlOut.contains("not supported for MySQL"))
        assertFalse(mysqlOut.contains("Params:"))
        assertFalse(mysqlOut.contains("my-secret"))
    }
}

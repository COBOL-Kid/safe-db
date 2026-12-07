package com.safedb.connection

import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.DriverProperty
import com.safedb.model.TransportSecurity
import com.safedb.model.TransportSecurityMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ParseConnectionStringTest {
    @Test
    fun parsesPostgreSqlUriWithVerifyFull() {
        val parsed =
            parseConnectionString(
                "postgresql://u:p%40ss@db.example.com:5432/app?sslmode=verify-full",
            )

        assertEquals(Dialect.Postgres, parsed.dialect)
        assertEquals("db.example.com", parsed.host)
        assertEquals(5432, parsed.port)
        assertEquals("app", parsed.database)
        assertEquals("u", parsed.username)
        assertEquals("p@ss", parsed.password)
        assertEquals(DatabaseLocation.Cloud, parsed.inferredLocation)
        assertEquals(TransportSecurityMode.VerifyIdentity, parsed.transportSecurity.mode)
        assertFalse(parsed.sanitizedInput.contains("p%40ss"))
    }

    @Test
    fun importsSafePostgresExtrasAndDropsSensitiveValuesFromSanitizedInput() {
        val parsed =
            parseConnectionString(
                "postgresql://u:p@host/db?sslmode=verify-full&currentSchema=reporting&apiToken=do-not-store",
            )

        assertEquals(listOf(DriverProperty("currentSchema", "reporting")), parsed.driverProperties)
        assertTrue(parsed.warnings.single().contains("apiToken"))
        assertFalse(parsed.sanitizedInput.contains("do-not-store"))
        assertFalse(parsed.sanitizedInput.contains(":p@"))
    }

    @Test
    fun encodedDelimitersCannotSplitSensitiveValuesIntoPersistableProperties() {
        val parsed =
            parseConnectionString("postgresql://u@host/db?apiToken=first%26second%3Dsecret")

        assertEquals(emptyList(), parsed.driverProperties)
        assertTrue(parsed.warnings.single().contains("apiToken"))
        assertFalse(parsed.sanitizedInput.contains("first"))
        assertFalse(parsed.sanitizedInput.contains("second"))
        assertFalse(parsed.sanitizedInput.contains("secret"))
    }

    @Test
    fun encodedDelimitersRemainInsideSafeDriverPropertyValues() {
        val parsed =
            parseConnectionString("postgresql://u@host/db?applicationName=R%26D%3Dreporting")

        assertEquals(
            listOf(DriverProperty("applicationName", "R&D=reporting")),
            parsed.driverProperties,
        )
        assertTrue(parsed.sanitizedInput.contains("applicationName=R%26D%3Dreporting"))
    }

    @Test
    fun duplicateExtrasUseLastValueWithWarning() {
        val parsed =
            parseConnectionString("postgresql://u@host/db?currentSchema=one&CURRENTSCHEMA=two")

        assertEquals(listOf(DriverProperty("CURRENTSCHEMA", "two")), parsed.driverProperties)
        assertTrue(parsed.warnings.single().contains("last value"))
    }

    @Test
    fun parsesPostgreSqlJdbcWithRequire() {
        val parsed = parseConnectionString("jdbc:postgresql://host:5432/db?sslmode=require")

        assertEquals(Dialect.Postgres, parsed.dialect)
        assertEquals(TransportSecurityMode.EncryptOnly, parsed.transportSecurity.mode)
    }

    @Test
    fun mapsPostgreSqlSslmodeDisableToDisabledTransport() {
        val parsed = parseConnectionString("postgres://u@localhost/db?sslmode=disable")

        assertEquals(TransportSecurityMode.Disabled, parsed.transportSecurity.mode)
        assertEquals(DatabaseLocation.Local, parsed.inferredLocation)
    }

    @Test
    fun defaultsPostgreSqlLocalConnectionsWithoutSslParamsToDisabledTransport() {
        val parsed = parseConnectionString("postgres://u@localhost/db")

        assertEquals(TransportSecurityMode.Disabled, parsed.transportSecurity.mode)
        assertEquals(DatabaseLocation.Local, parsed.inferredLocation)
    }

    @Test
    fun defaultsPostgreSqlRemoteConnectionsWithoutSslParamsToVerifyIdentity() {
        val parsed = parseConnectionString("postgres://u@db.example.com/db")

        assertEquals(TransportSecurityMode.VerifyIdentity, parsed.transportSecurity.mode)
        assertEquals(DatabaseLocation.Cloud, parsed.inferredLocation)
    }

    @Test
    fun parsesMySqlUriAndPreservesEmptyPassword() {
        val parsed = parseConnectionString("mysql://u:@localhost:3306/db?ssl-mode=VERIFY_IDENTITY")

        assertEquals(Dialect.MySql, parsed.dialect)
        assertEquals("localhost", parsed.host)
        assertEquals(3306, parsed.port)
        assertEquals("db", parsed.database)
        assertEquals("u", parsed.username)
        assertEquals("", parsed.password)
        assertEquals(DatabaseLocation.Local, parsed.inferredLocation)
        assertEquals(TransportSecurityMode.VerifyIdentity, parsed.transportSecurity.mode)
    }

    @Test
    fun importsSafeMySqlDriverProperties() {
        val parsed =
            parseConnectionString(
                "jdbc:mysql://host:3306/db?sslMode=VERIFY_IDENTITY&serverTimezone=UTC",
            )

        assertEquals(listOf(DriverProperty("serverTimezone", "UTC")), parsed.driverProperties)
    }

    @Test
    fun directsMySqlCaPathsToLaunchProfileJson() {
        val parsed = parseConnectionString("jdbc:mysql://host:3306/db?ssl_ca=/tmp/ca.pem")

        assertEquals(
            listOf(
                "A CA path was included in the URL and was not imported. Configure custom trust through launch-profile JSON.",
            ),
            parsed.warnings,
        )
    }

    @Test
    fun defaultsMySqlLocalConnectionsWithoutSslParamsToDisabledTransport() {
        val parsed = parseConnectionString("mysql://u@localhost/db")

        assertEquals(TransportSecurityMode.Disabled, parsed.transportSecurity.mode)
    }

    @Test
    fun parsesSqlServerAdoNetStrings() {
        val parsed =
            parseConnectionString(
                "Server=host,1433;Database=db;User ID=u;Password={p;semi};Encrypt=True;TrustServerCertificate=False",
            )

        assertEquals(Dialect.Mssql, parsed.dialect)
        assertEquals("host", parsed.host)
        assertEquals(1433, parsed.port)
        assertEquals("db", parsed.database)
        assertEquals("u", parsed.username)
        assertEquals("p;semi", parsed.password)
        assertEquals(TransportSecurityMode.VerifyIdentity, parsed.transportSecurity.mode)
        assertTrue(parsed.sanitizedInput.contains("Password="))
        assertFalse(parsed.sanitizedInput.contains("p;semi"))
    }

    @Test
    fun parsesSqlServerAliasesAndDisabledEncryption() {
        val parsed =
            parseConnectionString(
                "Data Source=tcp:db.example.com,1444;Initial Catalog=warehouse;UID=readonly;PWD=p;Encrypt=no",
            )

        assertEquals(Dialect.Mssql, parsed.dialect)
        assertEquals("db.example.com", parsed.host)
        assertEquals(1444, parsed.port)
        assertEquals("warehouse", parsed.database)
        assertEquals("readonly", parsed.username)
        assertEquals("p", parsed.password)
        assertEquals(TransportSecurityMode.Disabled, parsed.transportSecurity.mode)
    }

    @Test
    fun parsesSqlServerJdbcStrings() {
        val parsed =
            parseConnectionString(
                "jdbc:sqlserver://host:1433;databaseName=db;user=u;password=p;encrypt=true;trustServerCertificate=true",
            )

        assertEquals(Dialect.Mssql, parsed.dialect)
        assertEquals("host", parsed.host)
        assertEquals(1433, parsed.port)
        assertEquals("db", parsed.database)
        assertEquals("u", parsed.username)
        assertEquals("p", parsed.password)
        assertEquals(TransportSecurityMode.EncryptOnly, parsed.transportSecurity.mode)
    }

    @Test
    fun importsSafeSqlServerPropertiesButKeepsSecurityManaged() {
        val parsed =
            parseConnectionString(
                "jdbc:sqlserver://host:1433;databaseName=db;user=u;password=p;encrypt=true;" +
                    "applicationName=Reporting;keyVaultProviderClientKey={do-not;store}",
            )

        assertEquals(
            listOf(DriverProperty("applicationName", "Reporting")),
            parsed.driverProperties,
        )
        assertFalse(parsed.driverProperties.any { it.name.equals("encrypt", ignoreCase = true) })
        assertTrue(parsed.warnings.single().contains("keyVaultProviderClientKey"))
        assertFalse(parsed.sanitizedInput.contains("do-not"))
    }

    @Test
    fun defaultsSqlServerJdbcLocalhostConnectionsWithoutEncryptToDisabledTransport() {
        val parsed =
            parseConnectionString(
                "jdbc:sqlserver://localhost:1433;databaseName=db;user=u;password=p",
            )

        assertEquals(Dialect.Mssql, parsed.dialect)
        assertEquals("localhost", parsed.host)
        assertEquals(DatabaseLocation.Local, parsed.inferredLocation)
        assertEquals(TransportSecurityMode.Disabled, parsed.transportSecurity.mode)
    }

    @Test
    fun defaultsSqlServerAdoNetLoopbackConnectionsWithoutEncryptToDisabledTransport() {
        val parsed = parseConnectionString("Server=127.0.0.1,1433;Database=db;User ID=u;Password=p")

        assertEquals(Dialect.Mssql, parsed.dialect)
        assertEquals("127.0.0.1", parsed.host)
        assertEquals(DatabaseLocation.Local, parsed.inferredLocation)
        assertEquals(TransportSecurityMode.Disabled, parsed.transportSecurity.mode)
    }

    @Test
    fun defaultsSqlServerRemoteConnectionsWithoutEncryptToVerifyIdentity() {
        val parsed =
            parseConnectionString(
                "jdbc:sqlserver://db.example.com:1433;databaseName=db;user=u;password=p",
            )

        assertEquals(Dialect.Mssql, parsed.dialect)
        assertEquals("db.example.com", parsed.host)
        assertEquals(DatabaseLocation.Cloud, parsed.inferredLocation)
        assertEquals(TransportSecurityMode.VerifyIdentity, parsed.transportSecurity.mode)
    }

    @Test
    fun preservesExplicitEncryptTrueOnSqlServerLocalhostAsVerifyIdentity() {
        val parsed =
            parseConnectionString(
                "Server=localhost,1433;Database=db;User ID=u;Password=p;Encrypt=True",
            )

        assertEquals(Dialect.Mssql, parsed.dialect)
        assertEquals("localhost", parsed.host)
        assertEquals(DatabaseLocation.Local, parsed.inferredLocation)
        assertEquals(TransportSecurityMode.VerifyIdentity, parsed.transportSecurity.mode)
    }

    @Test
    fun parsesOracleTcpsWithWalletLocation() {
        val parsed =
            parseConnectionString(
                "jdbc:oracle:thin:@tcps:host:1521/svc?wallet_location=/path/to/wallet",
            )

        assertEquals(Dialect.Oracle, parsed.dialect)
        assertEquals("host", parsed.host)
        assertEquals(1521, parsed.port)
        assertEquals("svc", parsed.database)
        assertEquals(TransportSecurityMode.VerifyIdentity, parsed.transportSecurity.mode)
        assertEquals("/path/to/wallet", parsed.transportSecurity.oracleWalletLocation)
        assertEquals(emptyList(), parsed.warnings)
    }

    @Test
    fun importsSafeOracleQueryProperties() {
        val parsed =
            parseConnectionString(
                "jdbc:oracle:thin:@//host:1521/svc?defaultRowPrefetch=50&apiToken=do-not-store",
            )

        assertEquals(listOf(DriverProperty("defaultRowPrefetch", "50")), parsed.driverProperties)
        assertFalse(parsed.sanitizedInput.contains("do-not-store"))
        assertTrue(parsed.warnings.single().contains("apiToken"))
    }

    @Test
    fun formatsCanonicalPasswordFreeConnectionStringsWithEncodedProperties() {
        val def =
            ConnectionDef(
                id = "c1",
                name = "Test",
                dialect = Dialect.Postgres,
                host = "db.example.com",
                port = 5432,
                database = "analytics db",
                username = "read only",
                transportSecurity = TransportSecurity(TransportSecurityMode.VerifyIdentity),
                driverProperties = listOf(DriverProperty("currentSchema", "team reports")),
            )

        val formatted = formatConnectionString(def)

        assertTrue(formatted.contains("read%20only@"))
        assertTrue(formatted.contains("analytics%20db"))
        assertTrue(formatted.contains("currentSchema=team%20reports"))
        assertFalse(formatted.contains("password"))
    }

    @Test
    fun everyPostgresAndMySqlTlsModeSurvivesFormattingAndReimport() {
        for (mode in TransportSecurityMode.entries) {
            for ((dialect, port) in listOf(Dialect.Postgres to 5432, Dialect.MySql to 3306)) {
                val def =
                    ConnectionDef(
                        id = "c1",
                        name = "Test",
                        dialect = dialect,
                        host = "db.example.com",
                        port = port,
                        database = "app",
                        username = "readonly",
                        transportSecurity = TransportSecurity(mode),
                    )

                val parsed = parseConnectionString(formatConnectionString(def))

                assertEquals(mode, parsed.transportSecurity.mode, "$dialect $mode")
            }
        }
    }

    @Test
    fun sqlServerFormattingRoundTripsEscapedValues() {
        val def =
            ConnectionDef(
                id = "c1",
                name = "Test",
                dialect = Dialect.Mssql,
                host = "db.example.com",
                port = 1433,
                database = "analytics; archive",
                username = "read only",
                transportSecurity = TransportSecurity(TransportSecurityMode.VerifyIdentity),
                driverProperties =
                    listOf(DriverProperty("applicationName", "North; {Ops} ; reporting")),
            )

        val formatted = formatConnectionString(def)
        val parsed = parseConnectionString(formatted)

        assertTrue(formatted.contains("databaseName={analytics; archive}"))
        assertTrue(formatted.contains("applicationName={North; {Ops}} ; reporting}"))
        assertEquals(def.database, parsed.database)
        assertEquals(def.username, parsed.username)
        assertEquals(def.driverProperties, parsed.driverProperties)
        assertEquals(def.transportSecurity.mode, parsed.transportSecurity.mode)
        assertEquals(null, parsed.password)
    }

    @Test
    fun oracleFormattingOmitsTheEntireCredentialPair() {
        val def =
            ConnectionDef(
                id = "c1",
                name = "Test",
                dialect = Dialect.Oracle,
                host = "db.example.com",
                port = 1521,
                database = "service",
                username = "readonly",
                transportSecurity = TransportSecurity(TransportSecurityMode.Disabled),
            )

        val formatted = formatConnectionString(def)
        val parsed = parseConnectionString(formatted)

        assertEquals("jdbc:oracle:thin:@//db.example.com:1521/service", formatted)
        assertEquals("", parsed.username)
        assertEquals(null, parsed.password)
    }

    @Test
    fun parsesOracleUserPasswordEasyConnectAndSanitizesPassword() {
        val parsed = parseConnectionString("jdbc:oracle:thin:user/p%40ss@//host:1521/svc")

        assertEquals(Dialect.Oracle, parsed.dialect)
        assertEquals("host", parsed.host)
        assertEquals(1521, parsed.port)
        assertEquals("svc", parsed.database)
        assertEquals("user", parsed.username)
        assertEquals("p@ss", parsed.password)
        assertEquals(TransportSecurityMode.Disabled, parsed.transportSecurity.mode)
        assertEquals("jdbc:oracle:thin:@//host:1521/svc", parsed.sanitizedInput)
    }

    @Test
    fun parsesOracleEasyConnectPasswordsWithLiteralAtSign() {
        val parsed = parseConnectionString("jdbc:oracle:thin:user/p@ss@//host:1521/svc")

        assertEquals(Dialect.Oracle, parsed.dialect)
        assertEquals("host", parsed.host)
        assertEquals(1521, parsed.port)
        assertEquals("svc", parsed.database)
        assertEquals("user", parsed.username)
        assertEquals("p@ss", parsed.password)
        assertEquals(TransportSecurityMode.Disabled, parsed.transportSecurity.mode)
        assertEquals("jdbc:oracle:thin:@//host:1521/svc", parsed.sanitizedInput)
    }

    @Test
    fun parsesOracleTcpsCredentialsWhenWalletLocationContainsAtSign() {
        val parsed =
            parseConnectionString(
                "jdbc:oracle:thin:user/pass@tcps:host:1521/svc?wallet_location=/wallets/team@example",
            )

        assertEquals(Dialect.Oracle, parsed.dialect)
        assertEquals("host", parsed.host)
        assertEquals(1521, parsed.port)
        assertEquals("svc", parsed.database)
        assertEquals("user", parsed.username)
        assertEquals("pass", parsed.password)
        assertEquals(TransportSecurityMode.VerifyIdentity, parsed.transportSecurity.mode)
        assertEquals("/wallets/team@example", parsed.transportSecurity.oracleWalletLocation)
        assertEquals(
            "jdbc:oracle:thin:@tcps:host:1521/svc?wallet_location=/wallets/team@example",
            parsed.sanitizedInput,
        )
    }

    @Test
    fun parsesOraclePlainEasyConnect() {
        val parsed = parseConnectionString("jdbc:oracle:thin:@//host:1521/svc")

        assertEquals(Dialect.Oracle, parsed.dialect)
        assertEquals("host", parsed.host)
        assertEquals(1521, parsed.port)
        assertEquals("svc", parsed.database)
        assertEquals(TransportSecurityMode.Disabled, parsed.transportSecurity.mode)
    }

    @Test
    fun parsesOracleThinHostServiceFormAsPlainTcpUnlessTcpsIsExplicit() {
        val parsed = parseConnectionString("jdbc:oracle:thin:@host:1521/svc")

        assertEquals(Dialect.Oracle, parsed.dialect)
        assertEquals("host", parsed.host)
        assertEquals(1521, parsed.port)
        assertEquals("svc", parsed.database)
        assertEquals(TransportSecurityMode.Disabled, parsed.transportSecurity.mode)
        assertEquals(emptyList(), parsed.warnings)
    }

    @Test
    fun warnsWhenOracleTcpsHasNoWallet() {
        val parsed = parseConnectionString("jdbc:oracle:thin:@tcps:host:1521/svc")

        assertEquals(
            listOf("Oracle TCPS requires a wallet location before testing or saving."),
            parsed.warnings,
        )
    }

    @Test
    fun parsesDb2JdbcWithSslConnectionEnabled() {
        val parsed =
            parseConnectionString("jdbc:db2://db.example.com:50000/app:sslConnection=true;")

        assertEquals(Dialect.Db2, parsed.dialect)
        assertEquals("db.example.com", parsed.host)
        assertEquals(50000, parsed.port)
        assertEquals("app", parsed.database)
        assertEquals("", parsed.username)
        assertEquals(null, parsed.password)
        assertEquals(TransportSecurityMode.VerifyIdentity, parsed.transportSecurity.mode)
        assertEquals(DatabaseLocation.Cloud, parsed.inferredLocation)
        assertEquals(emptyList(), parsed.driverProperties)
        assertEquals(emptyList(), parsed.warnings)
        assertEquals(
            "jdbc:db2://db.example.com:50000/app:sslConnection=true;",
            parsed.sanitizedInput,
        )
    }

    @Test
    fun parsesDb2JdbcWithSslConnectionDisabled() {
        val parsed =
            parseConnectionString("jdbc:db2://db.example.com:50000/app:sslConnection=false;")

        assertEquals(Dialect.Db2, parsed.dialect)
        assertEquals(TransportSecurityMode.Disabled, parsed.transportSecurity.mode)
    }

    @Test
    fun parsesDb2JdbcWithDefaultPortAndUppercaseZosLocation() {
        val parsed =
            parseConnectionString("jdbc:db2://mainframe.example.com/DSN9:sslConnection=true;")

        assertEquals(Dialect.Db2, parsed.dialect)
        assertEquals("mainframe.example.com", parsed.host)
        assertEquals(50000, parsed.port)
        assertEquals("DSN9", parsed.database)
        assertEquals(TransportSecurityMode.VerifyIdentity, parsed.transportSecurity.mode)
    }

    @Test
    fun db2JdbcImportsSafeExtrasAndDropsSensitiveValues() {
        val parsed =
            parseConnectionString(
                "jdbc:db2://db.example.com:50000/app:sslConnection=true;currentSchema=REPORTING;apiToken=do-not-store;",
            )

        assertEquals(Dialect.Db2, parsed.dialect)
        assertEquals(listOf(DriverProperty("currentSchema", "REPORTING")), parsed.driverProperties)
        assertTrue(parsed.warnings.single().contains("apiToken"))
        assertTrue(parsed.sanitizedInput.contains("sslConnection=true"))
        assertFalse(parsed.sanitizedInput.contains("do-not-store"))
    }

    @Test
    fun db2ImportDropsHostnameValidationProperty() {
        val parsed =
            parseConnectionString(
                "jdbc:db2://db.example.com:50000/app:sslConnection=true;sslClientHostnameValidation=OFF;",
            )

        assertEquals(TransportSecurityMode.VerifyIdentity, parsed.transportSecurity.mode)
        assertTrue(parsed.driverProperties.isEmpty())
        assertTrue(parsed.warnings.single().contains("sslClientHostnameValidation"))
    }

    @Test
    fun db2FormattingRoundTripsIpv6Host() {
        val formatted =
            formatConnectionString(
                ConnectionDef(
                    id = "c1",
                    name = "Test",
                    dialect = Dialect.Db2,
                    host = "::1",
                    port = 50000,
                    database = "app",
                    username = "readonly",
                    transportSecurity = TransportSecurity(TransportSecurityMode.Disabled),
                ),
            )

        assertTrue(formatted.contains("jdbc:db2://[::1]:50000/app:"))
        val parsed = parseConnectionString(formatted)
        assertEquals("::1", parsed.host)
        assertEquals(50000, parsed.port)
        assertEquals(TransportSecurityMode.Disabled, parsed.transportSecurity.mode)
    }

    @Test
    fun db2FormattingRoundTripsTlsFlagAndExtras() {
        for ((mode, flag) in
            listOf(
                TransportSecurityMode.Disabled to "false",
                TransportSecurityMode.VerifyIdentity to "true",
            )) {
            val def =
                ConnectionDef(
                    id = "c1",
                    name = "Test",
                    dialect = Dialect.Db2,
                    host = "db.example.com",
                    port = 50000,
                    database = "app",
                    username = "readonly",
                    transportSecurity = TransportSecurity(mode),
                )

            val formatted = formatConnectionString(def)

            assertEquals("jdbc:db2://db.example.com:50000/app:sslConnection=$flag;", formatted)
            val parsed = parseConnectionString(formatted)
            assertEquals(mode, parsed.transportSecurity.mode, "$mode")
            assertEquals("app", parsed.database)
            assertEquals("", parsed.username)
            assertEquals(null, parsed.password)
        }

        val withExtras =
            ConnectionDef(
                id = "c1",
                name = "Test",
                dialect = Dialect.Db2,
                host = "db.example.com",
                port = 50000,
                database = "app",
                username = "readonly",
                transportSecurity = TransportSecurity(TransportSecurityMode.VerifyIdentity),
                driverProperties = listOf(DriverProperty("currentSchema", "REPORTING")),
            )
        val parsed = parseConnectionString(formatConnectionString(withExtras))

        assertEquals(withExtras.driverProperties, parsed.driverProperties)
        assertEquals(TransportSecurityMode.VerifyIdentity, parsed.transportSecurity.mode)
    }

    @Test
    fun db2JdbcWithoutSslConnectionFollowsTheHost() {
        val remote = parseConnectionString("jdbc:db2://db.example.com/app")
        assertEquals(TransportSecurityMode.VerifyIdentity, remote.transportSecurity.mode)
        assertEquals(50000, remote.port)
        assertEquals("app", remote.database)
        assertEquals(DatabaseLocation.Cloud, remote.inferredLocation)

        val local = parseConnectionString("jdbc:db2://localhost/SAMPLE")
        assertEquals(TransportSecurityMode.Disabled, local.transportSecurity.mode)
        assertEquals("SAMPLE", local.database)
        assertEquals(DatabaseLocation.Local, local.inferredLocation)
    }

    @Test
    fun rejectsMalformedDb2JdbcStrings() {
        assertDb2Rejects("jdbc:db2://db.example.com:50000", "missing a database")
        assertDb2Rejects("jdbc:db2://db.example.com:50000/app:notAProperty;", "malformed property")
        assertDb2Rejects(
            "jdbc:db2://db.example.com:50000/app:sslConnection=maybe;",
            "sslConnection must be",
        )
        assertDb2Rejects("jdbc:db2:///app", "missing a host")
        assertDb2Rejects("jdbc:db2://[::1/app", "not a valid URL")
        assertDb2Rejects("jdbc:db2://[::1]x/app", "not a valid URL")
        assertDb2Rejects("jdbc:db2://[::1]:nope/app", "invalid port")
        assertDb2Rejects("jdbc:db2://host:1:2/app", "not a valid URL")
        assertDb2Rejects("jdbc:db2://host:nope/app", "invalid port")
        assertDb2Rejects("jdbc:db2://host/app?x", "invalid database")
        assertDb2Rejects("jdbc:db2://host/app;sslConnection=true", "malformed property list")
    }

    private fun assertDb2Rejects(raw: String, message: String) {
        val error = assertFailsWith<ConnectionStringParseError> { parseConnectionString(raw) }
        assertTrue(error.message!!.contains(message), error.message)
    }

    @Test
    fun failsOnMalformedInputWithStructuredError() {
        assertFailsWith<ConnectionStringParseError> {
            parseConnectionString("not a connection string")
        }
    }

    @Test
    fun rejectsAmbiguousSchemeLessUrls() {
        val error =
            assertFailsWith<ConnectionStringParseError> {
                parseConnectionString("//db.example.com:5432/app")
            }
        assertEquals(
            "This connection string format is not recognized. Enter connection details below, or paste a PostgreSQL, MySQL, SQL Server, Oracle, or Db2 URL.",
            error.message,
        )
    }

    @Test
    fun parsesSqlServerAndMssqlUriSchemes() {
        val parsed =
            parseConnectionString("sqlserver://sa:secret@db.example.com:14333/app_db?encrypt=true")
        assertEquals(Dialect.Mssql, parsed.dialect)
        assertEquals("db.example.com", parsed.host)
        assertEquals(14333, parsed.port)
        assertEquals("app_db", parsed.database)
        assertEquals("sa", parsed.username)
        assertEquals("secret", parsed.password)
        assertEquals(
            "sqlserver://sa@db.example.com:14333/app_db?encrypt=true",
            parsed.sanitizedInput,
        )

        val mssql = parseConnectionString("mssql://reader:pw@localhost/reports")
        assertEquals(Dialect.Mssql, mssql.dialect)
        assertEquals(1433, mssql.port)
        assertEquals("reports", mssql.database)
    }

    @Test
    fun parsesSqlServerUriQueryDatabaseAndPathPrecedence() {
        val queryDb =
            parseConnectionString(
                "sqlserver://sa:secret@db.example.com:1433?database=app_db&encrypt=true",
            )
        assertEquals("app_db", queryDb.database)
        assertEquals(emptyList(), queryDb.warnings)

        val queryDbName =
            parseConnectionString("sqlserver://sa:secret@db.example.com:1433?databaseName=app_db")
        assertEquals("app_db", queryDbName.database)
        assertEquals(emptyList(), queryDbName.warnings)

        val emptyDatabaseFallback =
            parseConnectionString(
                "sqlserver://sa:secret@db.example.com:1433?database=&databaseName=app_db",
            )
        assertEquals("app_db", emptyDatabaseFallback.database)
        assertTrue(emptyDatabaseFallback.warnings.any { "database" in it })

        val repeatedBlankThenValueDatabase =
            parseConnectionString(
                "sqlserver://sa:secret@db.example.com:1433?database=&database=app_db",
            )
        assertEquals("app_db", repeatedBlankThenValueDatabase.database)
        assertEquals(emptyList(), repeatedBlankThenValueDatabase.warnings)
    }

    @Test
    fun warnsOnDuplicateOrConflictingSqlServerUriDatabaseParameters() {
        val conflicting =
            parseConnectionString(
                "sqlserver://sa:pw@db.example.com/app?password=leak&database=other",
            )
        assertEquals("app", conflicting.database)
        assertTrue(conflicting.warnings.any { "password" in it })
        assertTrue(conflicting.warnings.any { "database" in it })
        assertEquals("sqlserver://sa@db.example.com/app?database=other", conflicting.sanitizedInput)

        val duplicateQueryDatabase =
            parseConnectionString(
                "sqlserver://sa:secret@db.example.com:1433?database=app_db&databaseName=other_db",
            )
        assertEquals("app_db", duplicateQueryDatabase.database)
        assertTrue(duplicateQueryDatabase.warnings.any { "databaseName" in it })

        val repeatedSameDatabaseKey =
            parseConnectionString(
                "sqlserver://sa:secret@db.example.com:1433?database=app_db&database=other_db",
            )
        assertEquals("app_db", repeatedSameDatabaseKey.database)
        assertTrue(
            repeatedSameDatabaseKey.warnings.any {
                "database" in it && "appeared more than once" in it
            },
        )

        val repeatedDatabaseNameKey =
            parseConnectionString(
                "sqlserver://sa:secret@db.example.com:1433?databaseName=app_db&databaseName=other_db",
            )
        assertEquals("app_db", repeatedDatabaseNameKey.database)
        assertEquals(
            listOf(
                "Driver parameter 'databasename' appeared more than once; the first value was imported.",
            ),
            repeatedDatabaseNameKey.warnings,
        )
    }

    @Test
    fun db2JdbcImportsUserAndPasswordWithoutWarningAndSanitizesPassword() {
        val parsed =
            parseConnectionString(
                "jdbc:db2://127.0.0.1:50000/SAFEDB:user=db2inst1;password=secret;",
            )
        assertEquals(Dialect.Db2, parsed.dialect)
        assertEquals("db2inst1", parsed.username)
        assertEquals("secret", parsed.password)
        assertEquals(emptyList(), parsed.warnings)
        assertEquals("jdbc:db2://127.0.0.1:50000/SAFEDB:user=db2inst1;", parsed.sanitizedInput)
    }

    @Test
    fun rejectsUnsupportedOracleTnsDescriptionBlocks() {
        val error =
            assertFailsWith<ConnectionStringParseError> {
                parseConnectionString(
                    "jdbc:oracle:thin:@(DESCRIPTION=(ADDRESS=(PROTOCOL=tcps)(HOST=host)(PORT=1521)))",
                )
            }
        assertTrue(error.message!!.contains("Oracle TNS DESCRIPTION blocks are not supported"))
    }

    @Test
    fun tracksWhetherTransportSecurityWasExplicitOrInferred() {
        val explicitInputs =
            listOf(
                "postgres://u@localhost/db?sslmode=disable",
                "postgresql://u@db.example.com/db?sslmode=verify-full",
                "mysql://u@localhost/db?ssl-mode=REQUIRED",
                "jdbc:mysql://localhost:3306/db?sslMode=DISABLED",
                "Server=localhost,1433;Database=db;User ID=u;Password=p;Encrypt=True",
                "Server=db.example.com,1433;Database=db;User ID=u;Password=p;Encrypt=False",
                "sqlserver://sa:pw@localhost/db?trustServerCertificate=true",
                "jdbc:db2://localhost:50000/app:sslConnection=true;",
                "jdbc:db2://db.example.com:50000/app:sslConnection=false;",
                "jdbc:oracle:thin:@tcps:host:1521/svc?wallet_location=/wallet",
                "jdbc:oracle:thin:@tcp:host:1521/svc",
            )
        for (input in explicitInputs) {
            assertTrue(parseConnectionString(input).transportSecurityExplicit, input)
        }

        val inferredInputs =
            listOf(
                "postgres://u@localhost/db",
                "postgres://u@db.example.com/db",
                "mysql://u@localhost/db",
                "mysql://u@db.example.com/db",
                "Server=localhost,1433;Database=db;User ID=u;Password=p",
                "jdbc:sqlserver://db.example.com:1433;databaseName=db;user=u;password=p",
                "jdbc:db2://db.example.com/app",
                "jdbc:db2://localhost/SAMPLE",
                "jdbc:oracle:thin:@//host:1521/svc",
                "jdbc:oracle:thin:@host:1521/svc",
            )
        for (input in inferredInputs) {
            assertFalse(parseConnectionString(input).transportSecurityExplicit, input)
        }
    }

    @Test
    fun formatsAndRoundTripsIpv6HostsAcrossAllDialects() {
        val cases =
            listOf(
                ConnectionDef(
                    id = "pg",
                    name = "PG",
                    dialect = Dialect.Postgres,
                    host = "::1",
                    port = 5432,
                    database = "app",
                    username = "u",
                    transportSecurity = TransportSecurity(TransportSecurityMode.VerifyIdentity),
                ),
                ConnectionDef(
                    id = "my",
                    name = "MySQL",
                    dialect = Dialect.MySql,
                    host = "::1",
                    port = 3306,
                    database = "app",
                    username = "u",
                    transportSecurity = TransportSecurity(TransportSecurityMode.Disabled),
                ),
                ConnectionDef(
                    id = "ms",
                    name = "MSSQL",
                    dialect = Dialect.Mssql,
                    host = "::1",
                    port = 1433,
                    database = "app",
                    username = "u",
                    transportSecurity = TransportSecurity(TransportSecurityMode.EncryptOnly),
                ),
                ConnectionDef(
                    id = "ora-tcp",
                    name = "Oracle TCP",
                    dialect = Dialect.Oracle,
                    host = "::1",
                    port = 1521,
                    database = "svc",
                    username = "u",
                    transportSecurity = TransportSecurity(TransportSecurityMode.Disabled),
                ),
                ConnectionDef(
                    id = "ora-tcps",
                    name = "Oracle TCPS",
                    dialect = Dialect.Oracle,
                    host = "::1",
                    port = 1522,
                    database = "svc",
                    username = "u",
                    transportSecurity =
                        TransportSecurity(
                            TransportSecurityMode.VerifyIdentity,
                            oracleWalletLocation = "/wallet",
                        ),
                ),
                ConnectionDef(
                    id = "db2",
                    name = "Db2",
                    dialect = Dialect.Db2,
                    host = "::1",
                    port = 50000,
                    database = "SAFEDB",
                    username = "db2inst1",
                    transportSecurity = TransportSecurity(TransportSecurityMode.Disabled),
                ),
            )
        for (def in cases) {
            val formatted = formatConnectionString(def)
            assertTrue("[::1]:${def.port}" in formatted, "${def.dialect}: $formatted")
            val parsed = parseConnectionString(formatted)
            assertEquals("::1", parsed.host, "${def.dialect}")
            assertEquals(def.port, parsed.port, "${def.dialect}")
            assertEquals(
                def.transportSecurity.mode,
                parsed.transportSecurity.mode,
                "${def.dialect}",
            )
        }
    }

    @Test
    fun rejectsMalformedSqlServerBracketedHostsWithParseError() {
        val malformed =
            listOf(
                "Server=[::1;Database=db;User ID=u;Password=p",
                "jdbc:sqlserver://[::1;databaseName=db;user=u;password=p",
                "Server=[::1]foo;Database=db;User ID=u;Password=p",
                "Server=[::1]:nope;Database=db;User ID=u;Password=p",
            )
        for (raw in malformed) {
            assertFailsWith<ConnectionStringParseError>(raw) { parseConnectionString(raw) }
        }
        val valid = parseConnectionString("Server=[::1],14333;Database=db;User ID=u;Password=p")
        assertEquals("::1", valid.host)
        assertEquals(14333, valid.port)
    }

    @Test
    fun decodeComponentPreservesPlusAndLiteralPercentWhileDecodingValidUtf8() {
        assertEquals("a+b", decodeComponent("a+b"))
        assertEquals("100%pw", decodeComponent("100%pw"))
        assertEquals("100%", decodeComponent("100%"))
        assertEquals("100%a", decodeComponent("100%a"))
        assertEquals("100%a b", decodeComponent("100%a%20b"))
        assertEquals("p@ss", decodeComponent("p%40ss"))
        assertEquals("café 😀", decodeComponent("caf%C3%A9%20%F0%9F%98%80"))

        val pgPlus =
            parseConnectionString(
                "postgresql://u:a+b@db.example.com:5432/app?applicationName=c+d",
            )
        assertEquals("a+b", pgPlus.password)
        assertEquals(listOf(DriverProperty("applicationName", "c+d")), pgPlus.driverProperties)

        val oraclePercent = parseConnectionString("jdbc:oracle:thin:user/100%pw@//host:1521/svc")
        assertEquals("100%pw", oraclePercent.password)
        assertEquals("jdbc:oracle:thin:@//host:1521/svc", oraclePercent.sanitizedInput)
    }

    @Test
    fun sqlServerTrustServerCertificateFalseRequiresVerifiedTlsUnlessEncryptIsFalse() {
        val localJdbc =
            parseConnectionString(
                "jdbc:sqlserver://localhost:1433;databaseName=db;trustServerCertificate=false",
            )
        assertEquals(TransportSecurityMode.VerifyIdentity, localJdbc.transportSecurity.mode)
        assertTrue(localJdbc.transportSecurityExplicit)

        val remoteJdbc =
            parseConnectionString(
                "jdbc:sqlserver://db.example.com:1433;databaseName=db;trustServerCertificate=false",
            )
        assertEquals(TransportSecurityMode.VerifyIdentity, remoteJdbc.transportSecurity.mode)
        assertTrue(remoteJdbc.transportSecurityExplicit)

        val disabledJdbc =
            parseConnectionString(
                "jdbc:sqlserver://localhost:1433;databaseName=db;encrypt=false;trustServerCertificate=false",
            )
        assertEquals(TransportSecurityMode.Disabled, disabledJdbc.transportSecurity.mode)
        assertTrue(disabledJdbc.transportSecurityExplicit)

        val localUri =
            parseConnectionString("sqlserver://u@localhost:1433/db?trustServerCertificate=false")
        assertEquals(TransportSecurityMode.VerifyIdentity, localUri.transportSecurity.mode)
        assertTrue(localUri.transportSecurityExplicit)

        val strictKv = parseConnectionString("Server=localhost,1433;Database=db;Encrypt=strict")
        assertEquals(TransportSecurityMode.VerifyIdentity, strictKv.transportSecurity.mode)
        assertTrue(strictKv.transportSecurityExplicit)
    }

    @Test
    fun roundTripsUnderscoreHostnamesAcrossUrlDialects() {
        val cases =
            listOf(
                ConnectionDef(
                    id = "pg",
                    name = "PG",
                    dialect = Dialect.Postgres,
                    host = "db_1.example-prod",
                    port = 5432,
                    database = "app",
                    username = "readonly",
                    transportSecurity = TransportSecurity(TransportSecurityMode.VerifyIdentity),
                ),
                ConnectionDef(
                    id = "my",
                    name = "MySQL",
                    dialect = Dialect.MySql,
                    host = "mysql_primary",
                    port = 3306,
                    database = "app",
                    username = "readonly",
                    transportSecurity = TransportSecurity(TransportSecurityMode.Disabled),
                ),
                ConnectionDef(
                    id = "ora",
                    name = "Oracle",
                    dialect = Dialect.Oracle,
                    host = "db_1.example-prod",
                    port = 1521,
                    database = "ORCL",
                    username = "readonly",
                    transportSecurity = TransportSecurity(TransportSecurityMode.Disabled),
                ),
            )
        for (def in cases) {
            val formatted = formatConnectionString(def)
            val parsed = parseConnectionString(formatted)
            assertEquals(def.host, parsed.host, "${def.dialect}")
            assertEquals(def.port, parsed.port, "${def.dialect}")
            assertEquals(def.database, parsed.database, "${def.dialect}")
            if (def.dialect != Dialect.Oracle) {
                assertEquals(def.username, parsed.username, "${def.dialect}")
            }
        }
        val withPass = parseConnectionString("postgresql://u:p@postgres_db:5433/app")
        assertEquals("postgres_db", withPass.host)
        assertEquals(5433, withPass.port)
        assertEquals("u", withPass.username)
        assertEquals("p", withPass.password)
    }

    @Test
    fun sqlServerHandlesUnbracketedIpv6AndRejectsInvalidUnbracketedPort() {
        val unbracketed =
            parseConnectionString("Server=2001:db8::1;Database=db;User ID=u;Password=p")
        assertEquals("2001:db8::1", unbracketed.host)
        assertEquals(1433, unbracketed.port)

        assertFailsWith<ConnectionStringParseError> {
            parseConnectionString("Server=host,nope;Database=db;User ID=u;Password=p")
        }
        assertFailsWith<ConnectionStringParseError> {
            parseConnectionString("jdbc:sqlserver://host:nope;databaseName=db;user=u;password=p")
        }
    }

    @Test
    fun decodeComponentIgnoresNonAsciiHexDigits() {
        assertEquals("%\u0661\u0660", decodeComponent("%\u0661\u0660"))
    }

    @Test
    fun malformedDb2PropertyDoesNotLeakSecretTextInErrorMessage() {
        val error =
            assertFailsWith<ConnectionStringParseError> {
                parseConnectionString(
                    "jdbc:db2://db.example.com:50000/app:user=u;password:TopSecret;",
                )
            }
        assertTrue(error.message!!.contains("malformed property"))
        assertFalse(error.message!!.contains("TopSecret"))
    }

    @Test
    fun parsesOracleMarkerlessAndEasyConnectPasswordsContainingQueryAndFragmentDelimiters() {
        val markerlessQuery =
            parseConnectionString("jdbc:oracle:thin:scott/p?123@localhost:1521/FREEPDB1")
        assertEquals("scott", markerlessQuery.username)
        assertEquals("p?123", markerlessQuery.password)
        assertEquals("localhost", markerlessQuery.host)
        assertEquals(1521, markerlessQuery.port)
        assertEquals("FREEPDB1", markerlessQuery.database)
        assertEquals("jdbc:oracle:thin:@localhost:1521/FREEPDB1", markerlessQuery.sanitizedInput)

        val markerlessHashWithWallet =
            parseConnectionString(
                "jdbc:oracle:thin:scott/p#123@localhost:1521/FREEPDB1?wallet_location=/wallets/team@example",
            )
        assertEquals("scott", markerlessHashWithWallet.username)
        assertEquals("p#123", markerlessHashWithWallet.password)
        assertEquals("localhost", markerlessHashWithWallet.host)
        assertEquals("FREEPDB1", markerlessHashWithWallet.database)
        assertEquals(
            "jdbc:oracle:thin:@localhost:1521/FREEPDB1?wallet_location=/wallets/team@example",
            markerlessHashWithWallet.sanitizedInput,
        )

        val slashSlashQuery =
            parseConnectionString("jdbc:oracle:thin:scott/p?123@//localhost:1521/FREEPDB1")
        assertEquals("scott", slashSlashQuery.username)
        assertEquals("p?123", slashSlashQuery.password)
        assertEquals("localhost", slashSlashQuery.host)
        assertEquals("FREEPDB1", slashSlashQuery.database)
        assertEquals("jdbc:oracle:thin:@//localhost:1521/FREEPDB1", slashSlashQuery.sanitizedInput)

        val atSlashQuestionPassword =
            parseConnectionString("jdbc:oracle:thin:scott/p@1/x?2@localhost:1521/FREEPDB1")
        assertEquals("scott", atSlashQuestionPassword.username)
        assertEquals("p@1/x?2", atSlashQuestionPassword.password)
        assertEquals("localhost", atSlashQuestionPassword.host)
        assertEquals(1521, atSlashQuestionPassword.port)
        assertEquals("FREEPDB1", atSlashQuestionPassword.database)
        assertEquals(
            "jdbc:oracle:thin:@localhost:1521/FREEPDB1",
            atSlashQuestionPassword.sanitizedInput,
        )

        val atSlashQuestionWithWalletAt =
            parseConnectionString(
                "jdbc:oracle:thin:scott/p@1/x?2@localhost:1521/FREEPDB1?wallet_location=/wallets/team@example/subdir",
            )
        assertEquals("p@1/x?2", atSlashQuestionWithWalletAt.password)
        assertEquals(
            "/wallets/team@example/subdir",
            atSlashQuestionWithWalletAt.transportSecurity.oracleWalletLocation,
        )
        assertEquals(
            "jdbc:oracle:thin:@localhost:1521/FREEPDB1?wallet_location=/wallets/team@example/subdir",
            atSlashQuestionWithWalletAt.sanitizedInput,
        )

        val atSlashHashPassword =
            parseConnectionString("jdbc:oracle:thin:scott/p@1/x#2@localhost:1521/FREEPDB1")
        assertEquals("p@1/x#2", atSlashHashPassword.password)
        assertEquals("localhost", atSlashHashPassword.host)
        assertEquals("FREEPDB1", atSlashHashPassword.database)
        assertEquals(
            "jdbc:oracle:thin:@localhost:1521/FREEPDB1",
            atSlashHashPassword.sanitizedInput,
        )

        val slashSlashWithAtParenQuery =
            parseConnectionString(
                $$"jdbc:oracle:thin:scott/pw@//localhost:1521/FREEPDB1?v$session.program=x@(y)",
            )
        assertEquals("localhost", slashSlashWithAtParenQuery.host)
        assertEquals("FREEPDB1", slashSlashWithAtParenQuery.database)
        assertEquals("pw", slashSlashWithAtParenQuery.password)
        assertEquals(
            listOf(DriverProperty($$"v$session.program", "x@(y)")),
            slashSlashWithAtParenQuery.driverProperties,
        )
        assertFalse(slashSlashWithAtParenQuery.sanitizedInput.contains("pw"))

        val markerlessWithAtParenQuery =
            parseConnectionString(
                $$"jdbc:oracle:thin:scott/pw@localhost:1521/FREEPDB1?v$session.program=x@(y)",
            )
        assertEquals("localhost", markerlessWithAtParenQuery.host)
        assertEquals("FREEPDB1", markerlessWithAtParenQuery.database)
        assertEquals("pw", markerlessWithAtParenQuery.password)
        assertEquals(
            listOf(DriverProperty($$"v$session.program", "x@(y)")),
            markerlessWithAtParenQuery.driverProperties,
        )
        assertFalse(markerlessWithAtParenQuery.sanitizedInput.contains("pw"))
    }

    @Test
    fun dropsRiskyAndUnsupportedParametersAndCollapsesAliasesAcrossDialects() {
        val pg =
            parseConnectionString(
                "postgresql://u:pw@db.example.com:5432/app" +
                    "?socketFactory=com.evil.F&options=-c%20default_transaction_read_only%3Doff",
            )
        assertTrue(pg.driverProperties.isEmpty())
        assertTrue(
            pg.warnings.any { "socketFactory" in it && "not supported for PostgreSQL" in it },
        )
        assertTrue(pg.warnings.any { "options" in it && "not supported for PostgreSQL" in it })
        assertFalse("pw" in pg.sanitizedInput)

        val mysql =
            parseConnectionString(
                "mysql://u:pw@db.example.com:3306/app" +
                    "?allowMultiQueries=true&allowLoadLocalInfile=true&readOnly=false&loggerFile=/tmp/a.log",
            )
        assertTrue(mysql.driverProperties.isEmpty())
        assertTrue(mysql.warnings.any { "readOnly" in it && "managed by Safe-DB" in it })
        assertTrue(
            mysql.warnings.any { "allowMultiQueries" in it && "not supported for MySQL" in it },
        )
        assertTrue(
            mysql.warnings.any { "allowLoadLocalInfile" in it && "not supported for MySQL" in it },
        )
        assertTrue(mysql.warnings.any { "loggerFile" in it && "not supported for MySQL" in it })
        assertFalse("pw" in mysql.sanitizedInput)

        val aliasDup =
            parseConnectionString(
                "postgresql://u@db.example.com:5432/app?ApplicationName=one&application_name=two",
            )
        assertEquals(listOf(DriverProperty("application_name", "two")), aliasDup.driverProperties)
        assertTrue(aliasDup.warnings.single().contains("last value"))

        val invalidValue =
            parseConnectionString(
                "postgresql://u@db.example.com:5432/app?tcpKeepAlive=maybe",
            )
        assertTrue(invalidValue.driverProperties.isEmpty())
        assertTrue(invalidValue.warnings.single().contains("was not imported"))

        val unsafeSessionVars =
            parseConnectionString(
                "mysql://u@db.example.com:3306/app?sessionVariables=transaction_read_only%3D0",
            )
        assertTrue(unsafeSessionVars.driverProperties.isEmpty())
        assertTrue(unsafeSessionVars.warnings.single().contains("was not imported"))
    }

    @Test
    fun oracleParserRejectsSidAndTruncatedUrlsWithoutLeakingPasswordsAndHandlesFragmentsAndTnsPrefixes() {
        val sidError =
            assertFailsWith<ConnectionStringParseError> {
                parseConnectionString("jdbc:oracle:thin:scott/MySecret?a=1@host:1521:ORCL")
            }
        assertFalse(sidError.message!!.contains("MySecret"))

        val truncatedError =
            assertFailsWith<ConnectionStringParseError> {
                parseConnectionString("jdbc:oracle:thin:scott/MySecret")
            }
        assertFalse(truncatedError.message!!.contains("MySecret"))

        val spacedTnsError =
            assertFailsWith<ConnectionStringParseError> {
                parseConnectionString("jdbc:oracle:thin:@( DESCRIPTION = (ADDRESS=(HOST=h)))")
            }
        assertTrue(
            spacedTnsError.message!!.contains("Oracle TNS DESCRIPTION blocks are not supported"),
        )

        val fragmentWithAt =
            parseConnectionString(
                "jdbc:oracle:thin:scott/MySecret?a=1@localhost:1521/FREEPDB1#frag@1",
            )
        assertEquals("scott", fragmentWithAt.username)
        assertEquals("MySecret?a=1", fragmentWithAt.password)
        assertEquals("localhost", fragmentWithAt.host)
        assertEquals(1521, fragmentWithAt.port)
        assertEquals("FREEPDB1", fragmentWithAt.database)
        assertEquals(
            "jdbc:oracle:thin:@localhost:1521/FREEPDB1#frag@1",
            fragmentWithAt.sanitizedInput,
        )
        assertFalse(fragmentWithAt.sanitizedInput.contains("MySecret"))

        val tnsInPassword =
            parseConnectionString(
                "jdbc:oracle:thin:scott/p@(description=x)@localhost:1521/FREEPDB1",
            )
        assertEquals("scott", tnsInPassword.username)
        assertEquals("p@(description=x)", tnsInPassword.password)
        assertEquals("localhost", tnsInPassword.host)
        assertEquals("FREEPDB1", tnsInPassword.database)
        assertEquals("jdbc:oracle:thin:@localhost:1521/FREEPDB1", tnsInPassword.sanitizedInput)

        val multiSegmentPath =
            parseConnectionString(
                "jdbc:oracle:thin:scott/MySecret?a=1@localhost:1521/FREEPDB1/extra",
            )
        assertEquals("scott", multiSegmentPath.username)
        assertEquals("MySecret?a=1", multiSegmentPath.password)
        assertEquals("localhost", multiSegmentPath.host)
        assertEquals("FREEPDB1", multiSegmentPath.database)
        assertEquals(
            "jdbc:oracle:thin:@localhost:1521/FREEPDB1/extra",
            multiSegmentPath.sanitizedInput,
        )
    }

    @Test
    fun mcpCliSurfaceOmitsDesktopSpecificGuidance() {
        val unrecognized =
            assertFailsWith<ConnectionStringParseError> {
                parseConnectionString("//db.example.com:5432/app", ConnectionUiSurface.McpCli)
            }
        assertTrue(unrecognized.message!!.contains("Press Enter for guided setup"))
        assertFalse(unrecognized.message!!.contains("below"))

        val tns =
            assertFailsWith<ConnectionStringParseError> {
                parseConnectionString(
                    "jdbc:oracle:thin:@(DESCRIPTION=(ADDRESS=(HOST=h)))",
                    ConnectionUiSurface.McpCli,
                )
            }
        assertTrue(tns.message!!.contains("Press Enter for guided setup"))
        assertFalse(tns.message!!.contains("below"))

        val mysqlUri =
            parseConnectionString(
                "mysql://u:pw@db.example.com:3306/app?ssl-ca=/tmp/ca.pem",
                ConnectionUiSurface.McpCli,
            )
        assertEquals(
            listOf(
                "A CA path was included in the URL and was not imported. MCP does not load desktop launch profiles; MySQL uses the JVM trust store.",
            ),
            mysqlUri.warnings,
        )
        assertFalse(mysqlUri.warnings.single().contains("launch-profile JSON"))

        val mysqlJdbc =
            parseConnectionString(
                "jdbc:mysql://db.example.com:3306/app?ssl_ca=/tmp/ca.pem",
                ConnectionUiSurface.McpCli,
            )
        assertEquals(mysqlUri.warnings, mysqlJdbc.warnings)
    }

    @Test
    fun oracleParserHardensAdversarialPasswordsFragmentsDeepPathsAndPrefixlessTcps() {
        val markerlessQueryBypass =
            parseConnectionString(
                "jdbc:oracle:thin:scott/MySecret@a/b?k=1@realhost:1521/FREEPDB1",
            )
        assertEquals("realhost", markerlessQueryBypass.host)
        assertEquals(1521, markerlessQueryBypass.port)
        assertEquals("FREEPDB1", markerlessQueryBypass.database)
        assertEquals("MySecret@a/b?k=1", markerlessQueryBypass.password)
        assertEquals(
            "jdbc:oracle:thin:@realhost:1521/FREEPDB1",
            markerlessQueryBypass.sanitizedInput,
        )

        val fakeSvcQuery =
            parseConnectionString(
                "jdbc:oracle:thin:scott/part1@fake/svc?k=MySecret@realhost:1521/FREEPDB1",
            )
        assertEquals("realhost", fakeSvcQuery.host)
        assertEquals("FREEPDB1", fakeSvcQuery.database)
        assertFalse("MySecret" in fakeSvcQuery.sanitizedInput)

        val explicitSlashBypass =
            parseConnectionString(
                "jdbc:oracle:thin:scott/part1@//fake/svc?k=MySecret@//realhost:1521/FREEPDB1",
            )
        assertEquals("realhost", explicitSlashBypass.host)
        assertEquals("FREEPDB1", explicitSlashBypass.database)
        assertFalse("MySecret" in explicitSlashBypass.sanitizedInput)

        val explicitInPassword =
            parseConnectionString(
                "jdbc:oracle:thin:scott/MySecret@//a/b?k=1@realhost:1521/FREEPDB1",
            )
        assertEquals("realhost", explicitInPassword.host)
        assertEquals("FREEPDB1", explicitInPassword.database)
        assertFalse("MySecret" in explicitInPassword.sanitizedInput)

        val tcpsInPassword =
            parseConnectionString(
                "jdbc:oracle:thin:scott/MySecret@tcps://fake/s?k=1@tcps://realhost:2484/FREEPDB1?wallet_location=/w",
            )
        assertEquals("realhost", tcpsInPassword.host)
        assertEquals(2484, tcpsInPassword.port)
        assertEquals("FREEPDB1", tcpsInPassword.database)
        assertEquals("/w", tcpsInPassword.transportSecurity.oracleWalletLocation)
        assertFalse("MySecret" in tcpsInPassword.sanitizedInput)

        val doubleHashFragment =
            parseConnectionString(
                "jdbc:oracle:thin:scott/MySecret@//a/b#frag@realhost:1521/FREEPDB1#realfrag@2",
            )
        assertEquals("realhost", doubleHashFragment.host)
        assertEquals("FREEPDB1", doubleHashFragment.database)
        assertFalse("MySecret" in doubleHashFragment.sanitizedInput)

        val fakeHashFragment =
            parseConnectionString(
                "jdbc:oracle:thin:scott/part1@fake/svc#MySecret@realhost:1521/FREEPDB1#frag@1",
            )
        assertEquals("realhost", fakeHashFragment.host)
        assertEquals("FREEPDB1", fakeHashFragment.database)
        assertFalse("MySecret" in fakeHashFragment.sanitizedInput)

        val fragLooksLikePortless =
            parseConnectionString(
                "jdbc:oracle:thin:scott/S3CR3T_AAA@realhost:1521/FREEPDB1#frag@foo/bar",
            )
        assertEquals("realhost", fragLooksLikePortless.host)
        assertEquals("FREEPDB1", fragLooksLikePortless.database)
        assertFalse("S3CR3T_AAA" in fragLooksLikePortless.sanitizedInput)

        val portlessRealTarget =
            parseConnectionString(
                "jdbc:oracle:thin:scott/part1@fake/svc?k=MySecret@realhost/FREEPDB1",
            )
        assertEquals("realhost", portlessRealTarget.host)
        assertEquals("FREEPDB1", portlessRealTarget.database)
        assertFalse("MySecret" in portlessRealTarget.sanitizedInput)

        val deepPathValid =
            parseConnectionString("jdbc:oracle:thin:u/MySecret@h" + "/a".repeat(3_000))
        assertEquals("h", deepPathValid.host)
        assertEquals("a", deepPathValid.database)
        assertEquals("MySecret", deepPathValid.password)
        assertFalse("MySecret" in deepPathValid.sanitizedInput)

        // Malformed SID, space-bearing, deep-path, and prefixless credentialed tcps: URLs reject
        // cleanly without leaking secrets or throwing StackOverflowError.
        val rejected =
            listOf(
                "jdbc:oracle:thin:scott/part1@fake/svc?k=MySecret@realhost:1521:ORCL",
                "jdbc:oracle:thin:scott/MySecret@a/b?k=1@bad host",
                "jdbc:oracle:thin:scott/MySecret@a:1:b?k=1@realhost:1521:ORCL",
                "jdbc:oracle:thin:scott/part1@tcps:a/b?k=MySecret@bad host:1521/svc?wallet_location=/w@x",
                "jdbc:oracle:thin:u/MySecret@h" + "/a".repeat(3_000) + " x",
                "tcps:scott/MySecret?a=1@realhost:2484/FREEPDB1",
                "tcps:scott/MySecret@realhost:2484/FREEPDB1",
                "tcps://scott:MySecret@realhost:2484/FREEPDB1",
            )
        for (raw in rejected) {
            val error =
                assertFailsWith<ConnectionStringParseError>(raw) { parseConnectionString(raw) }
            assertFalse("MySecret" in error.message.orEmpty(), "Leaked secret for $raw")
        }

        // Valid prefixless tcps:// and tcps:/tcp: forms remain supported.
        val validTcpsSlash =
            parseConnectionString("tcps://host:2484/svc?wallet_location=/wallets/team@example")
        assertEquals("host", validTcpsSlash.host)
        assertEquals(2484, validTcpsSlash.port)
        assertEquals("svc", validTcpsSlash.database)
        assertEquals("/wallets/team@example", validTcpsSlash.transportSecurity.oracleWalletLocation)

        val validTcpsNoSlash =
            parseConnectionString("tcps:host:2484/svc?wallet_location=/path/to/wallet")
        assertEquals("host", validTcpsNoSlash.host)
        assertEquals(2484, validTcpsNoSlash.port)
        assertEquals("svc", validTcpsNoSlash.database)
        assertEquals("/path/to/wallet", validTcpsNoSlash.transportSecurity.oracleWalletLocation)

        val validTcpNoSlash = parseConnectionString("tcp:host:1521/svc")
        assertEquals("host", validTcpNoSlash.host)
        assertEquals(1521, validTcpNoSlash.port)
        assertEquals("svc", validTcpNoSlash.database)
    }

    @Test
    fun oracleParserHandlesCandidateOuterTargetsTnsCrossingPrefixlessTcpsWalletAtAndIpv6ZoneId() {
        // Item 1: Rightmost ported Easy Connect target with `@` in query/fragment beats earlier
        // explicit markers in password with zero secret leak.
        val candidateOuterValid =
            listOf(
                "jdbc:oracle:thin:scott/part1@//fake/svc?k=MySecret@realhost:1521/FREEPDB1?wallet_location=/w@x",
                "jdbc:oracle:thin:scott/part1@tcps://fake/s?k=MySecret@realhost:1521/FREEPDB1?wallet_location=/w@x",
                "jdbc:oracle:thin:scott/part1@tcp:fake/svc?k=MySecret@realhost:1521/FREEPDB1?wallet_location=/w@x",
                "jdbc:oracle:thin:scott/part1@//fake/svc?k=MySecret@realhost:1521/FREEPDB1?wallet_location=/w@x#frag@1",
                "jdbc:oracle:thin:scott/p1@//fake:1521:ORCL?k=MY_S3CR3T_TOK@realhost:1521/FREEPDB1?wallet_location=/w@x",
            )
        for (raw in candidateOuterValid) {
            val parsed = parseConnectionString(raw)
            assertEquals("realhost", parsed.host, raw)
            assertEquals(1521, parsed.port, raw)
            assertEquals("FREEPDB1", parsed.database, raw)
            assertEquals("/w@x", parsed.transportSecurity.oracleWalletLocation, raw)
            assertFalse("MySecret" in parsed.sanitizedInput, "Leaked MySecret for $raw")
            assertFalse("MY_S3CR3T_TOK" in parsed.sanitizedInput, "Leaked MY_S3CR3T_TOK for $raw")
        }

        val candidateOuterSid =
            assertFailsWith<ConnectionStringParseError> {
                parseConnectionString(
                    "jdbc:oracle:thin:scott/part1@fake:1521/svc?k=MySecret@realhost:1521:ORCL?wallet_location=/w@x",
                )
            }
        assertFalse("MySecret" in candidateOuterSid.message.orEmpty())

        // Item 2: Passwords containing @(description=...) before Easy Connect URLs ending in `)`
        // parse cleanly without leaking or falsely failing as TNS.
        val tnsCrossingValid =
            listOf(
                "jdbc:oracle:thin:scott/p1@(description=MY_S3CR3T_TOK@realhost:1521/FREEPDB1?note=1)",
                "jdbc:oracle:thin:scott/p1@(description=MY_S3CR3T_TOK@realhost:1521/FREEPDB1#done)",
                "jdbc:oracle:thin:scott/p1@(description=MY_S3CR3T_TOK@realhost:1521/FREEPDB1/sub)",
                "jdbc:oracle:thin:scott/p1@(description=(MY_S3CR3T_TOK)@realhost:1521/FREEPDB1?x=1)",
                "jdbc:oracle:thin:scott/p1@(description=MY_S3CR3T_TOK@realhost:1521/FREEPDB1?note=1)   ",
                "jdbc:oracle:thin:scott/p1@(description=MY_S3CR3T_TOK@realhost/FREEPDB1?note=1)",
            )
        for (raw in tnsCrossingValid) {
            val parsed = parseConnectionString(raw)
            assertEquals("realhost", parsed.host, raw)
            assertEquals(1521, parsed.port, raw)
            assertEquals("FREEPDB1", parsed.database, raw)
            assertFalse("MY_S3CR3T_TOK" in parsed.sanitizedInput, "Leaked secret for $raw")
        }

        val tnsCrossingSid =
            assertFailsWith<ConnectionStringParseError> {
                parseConnectionString(
                    "jdbc:oracle:thin:scott/p1@(description=(MY_S3CR3T_TOK)@realhost:1521:ORCL?note=1)",
                )
            }
        assertEquals("Oracle connection string is not a valid URL.", tnsCrossingSid.message)

        val genuineTnsWithAt =
            assertFailsWith<ConnectionStringParseError> {
                parseConnectionString(
                    "jdbc:oracle:thin:scott/tiger@(DESCRIPTION=(ADDRESS=(HOST=h))(CONNECT_DATA=(USER=a/b@c)))",
                )
            }
        assertTrue(
            genuineTnsWithAt.message!!.contains("Oracle TNS DESCRIPTION blocks are not supported"),
        )

        // Item 3: Valid prefixless tcps:/tcp: URLs containing `@` in query or fragment parse
        // cleanly while invalid credentialed forms still reject cleanly.
        val tcpsWalletAt =
            parseConnectionString("tcps:host:2484/svc?wallet_location=/wallets/team@example")
        assertEquals("host", tcpsWalletAt.host)
        assertEquals(2484, tcpsWalletAt.port)
        assertEquals("svc", tcpsWalletAt.database)
        assertEquals("/wallets/team@example", tcpsWalletAt.transportSecurity.oracleWalletLocation)

        val tcpsWalletSubdirAt =
            parseConnectionString("tcps:host:2484/svc?wallet_location=/wallets/team@example/subdir")
        assertEquals("host", tcpsWalletSubdirAt.host)
        assertEquals(2484, tcpsWalletSubdirAt.port)
        assertEquals("svc", tcpsWalletSubdirAt.database)
        assertEquals(
            "/wallets/team@example/subdir",
            tcpsWalletSubdirAt.transportSecurity.oracleWalletLocation,
        )

        val tcpParamAt = parseConnectionString($$"tcp:host:1521/svc?v$session.program=a@b")
        assertEquals("host", tcpParamAt.host)
        assertEquals(1521, tcpParamAt.port)
        assertEquals("svc", tcpParamAt.database)
        assertEquals(
            listOf(DriverProperty($$"v$session.program", "a@b")),
            tcpParamAt.driverProperties,
        )

        val tcpsFragAt = parseConnectionString("tcps:host:2484/svc#frag@1")
        assertEquals("host", tcpsFragAt.host)
        assertEquals(2484, tcpsFragAt.port)
        assertEquals("svc", tcpsFragAt.database)

        for (bad in
            listOf(
                "tcps:scott/MySecret?a=1@bad host",
                "tcps:scott:MySecret@realhost:2484/FREEPDB1",
            )) {
            val err =
                assertFailsWith<ConnectionStringParseError>(bad) { parseConnectionString(bad) }
            assertFalse("MySecret" in err.message.orEmpty())
        }

        // Item 6: RFC 6874 IPv6 zone IDs parse cleanly with `@` in wallet query.
        val ipv6Zone =
            parseConnectionString(
                "jdbc:oracle:thin:scott/MY_S3CR3T_TOK@[fe80::1%25eth0]:1521/FREEPDB1?wallet_location=/w@x",
            )
        assertEquals("fe80::1%25eth0", ipv6Zone.host)
        assertEquals(1521, ipv6Zone.port)
        assertEquals("FREEPDB1", ipv6Zone.database)
        assertEquals("scott", ipv6Zone.username)
        assertEquals("MY_S3CR3T_TOK", ipv6Zone.password)
        assertEquals("/w@x", ipv6Zone.transportSecurity.oracleWalletLocation)
        assertEquals(
            "jdbc:oracle:thin:@[fe80::1%25eth0]:1521/FREEPDB1?wallet_location=/w@x",
            ipv6Zone.sanitizedInput,
        )
    }
}

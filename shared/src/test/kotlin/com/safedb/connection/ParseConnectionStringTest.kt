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
                "jdbc:oracle:thin:scott/pw@//localhost:1521/FREEPDB1?param=x@(y)",
            )
        assertEquals("localhost", slashSlashWithAtParenQuery.host)
        assertEquals("FREEPDB1", slashSlashWithAtParenQuery.database)
        assertEquals("pw", slashSlashWithAtParenQuery.password)
        assertEquals(
            listOf(DriverProperty("param", "x@(y)")),
            slashSlashWithAtParenQuery.driverProperties,
        )
        assertFalse(slashSlashWithAtParenQuery.sanitizedInput.contains("pw"))

        val markerlessWithAtParenQuery =
            parseConnectionString(
                "jdbc:oracle:thin:scott/pw@localhost:1521/FREEPDB1?param=x@(y)",
            )
        assertEquals("localhost", markerlessWithAtParenQuery.host)
        assertEquals("FREEPDB1", markerlessWithAtParenQuery.database)
        assertEquals("pw", markerlessWithAtParenQuery.password)
        assertEquals(
            listOf(DriverProperty("param", "x@(y)")),
            markerlessWithAtParenQuery.driverProperties,
        )
        assertFalse(markerlessWithAtParenQuery.sanitizedInput.contains("pw"))
    }

    @Test
    fun capsImportedDriverPropertiesAtMaxWithWarning() {
        val params = (1..52).joinToString("&") { "customParam$it=value$it" }
        val parsed = parseConnectionString("postgresql://u@db.example.com:5432/app?$params")
        assertEquals(50, parsed.driverProperties.size)
        assertEquals(
            1,
            parsed.warnings.count { "At most 50 driver parameters are allowed" in it },
        )
    }
}

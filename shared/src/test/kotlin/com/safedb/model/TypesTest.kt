package com.safedb.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TypesTest {
    @Test
    fun transportSecurityIgnoresRemovedConnectionCaJson() {
        val decoded =
            SafeDbJson.lenient.decodeFromString(
                TransportSecurity.serializer(),
                """{"mode":"VerifyIdentity","ca_pem":"legacy-ca","legacy_implicit":true}""",
            )

        assertEquals(TransportSecurity(TransportSecurityMode.VerifyIdentity), decoded)
        val encoded = SafeDbJson.store.encodeToString(TransportSecurity.serializer(), decoded)
        assertTrue("ca_pem" !in encoded)
        assertTrue("legacy_implicit" !in encoded)
    }

    @Test
    fun dialectDisplayNamesMatchProductSpelling() {
        assertEquals("PostgreSQL", Dialect.Postgres.displayName())
        assertEquals("MySQL", Dialect.MySql.displayName())
        assertEquals("SQL Server", Dialect.Mssql.displayName())
        assertEquals("Oracle", Dialect.Oracle.displayName())
        assertEquals("Db2", Dialect.Db2.displayName())
    }

    @Test
    fun validateRejectsBlankFields() {
        val base = sampleConnection()
        assertFailsWith<IllegalArgumentException> { base.copy(id = " ").validate().getOrThrow() }
        assertFailsWith<IllegalArgumentException> { base.copy(host = "").validate().getOrThrow() }
        assertFailsWith<IllegalArgumentException> {
            base.copy(database = " ").validate().getOrThrow()
        }
        assertFailsWith<IllegalArgumentException> {
            base.copy(username = "").validate().getOrThrow()
        }
        assertFailsWith<IllegalArgumentException> { base.copy(port = 0).validate().getOrThrow() }
        assertFailsWith<IllegalArgumentException> {
            base.copy(version = CURRENT_CONNECTION_VERSION + 1).validate().getOrThrow()
        }
    }

    @Test
    fun validateRequiresOracleWalletForVerifiedTransport() {
        val def =
            sampleConnection()
                .copy(
                    dialect = Dialect.Oracle,
                    transportSecurity =
                        TransportSecurity(mode = TransportSecurityMode.VerifyIdentity),
                )
        assertFailsWith<IllegalArgumentException> { def.validate().getOrThrow() }
        assertTrue(
            def.copy(
                    transportSecurity =
                        TransportSecurity(
                            mode = TransportSecurityMode.VerifyIdentity,
                            oracleWalletLocation = "/wallet",
                        ),
                )
                .validate()
                .isSuccess,
        )
    }

    @Test
    fun credentialFingerprintChangesWhenEndpointChanges() {
        val base = sampleConnection()
        val otherHost = base.copy(host = "db.example.com")
        assertNotEquals(base.credentialFingerprint(), otherHost.credentialFingerprint())
    }

    @Test
    fun credentialFingerprintStableForSameMaterial() {
        val first = sampleConnection().credentialFingerprint()
        val second = sampleConnection().credentialFingerprint()
        assertEquals(first, second)
    }

    @Test
    fun driverPropertiesAreValidatedAndCannotStoreSecretsOrManagedSettings() {
        val base = sampleConnection()

        assertFailsWith<IllegalArgumentException> {
            base
                .copy(
                    driverProperties =
                        List(MAX_DRIVER_PROPERTIES + 1) { index ->
                            DriverProperty("param$index", "value")
                        },
                )
                .validate()
                .getOrThrow()
        }
        assertFailsWith<IllegalArgumentException> {
            base
                .copy(driverProperties = listOf(DriverProperty(" ", "value")))
                .validate()
                .getOrThrow()
        }
        assertFailsWith<IllegalArgumentException> {
            base
                .copy(driverProperties = listOf(DriverProperty("accessToken", "secret")))
                .validate()
                .getOrThrow()
        }
        assertFailsWith<IllegalArgumentException> {
            base
                .copy(
                    dialect = Dialect.Mssql,
                    driverProperties =
                        listOf(DriverProperty("keyVaultProviderClientKey", "client-secret")),
                )
                .validate()
                .getOrThrow()
        }
        assertFailsWith<IllegalArgumentException> {
            base
                .copy(driverProperties = listOf(DriverProperty("sslMode", "disable")))
                .validate()
                .getOrThrow()
        }
        assertFailsWith<IllegalArgumentException> {
            base
                .copy(
                    driverProperties =
                        listOf(
                            DriverProperty("currentSchema", "a"),
                            DriverProperty("CURRENTSCHEMA", "b"),
                        ),
                )
                .validate()
                .getOrThrow()
        }
        assertTrue(
            base
                .copy(driverProperties = listOf(DriverProperty("currentSchema", "")))
                .validate()
                .isSuccess,
        )
        assertFailsWith<IllegalArgumentException> {
            base
                .copy(
                    dialect = Dialect.Mssql,
                    driverProperties =
                        listOf(DriverProperty("clientKey", "/certificates/client-key.pem")),
                )
                .validate()
                .getOrThrow()
        }
    }

    @Test
    fun driverPropertyAllowlistEnforcesSupportedNamesAliasesReservedAndValues() {
        val allowedCases =
            listOf(
                Dialect.Postgres to DriverProperty("ApplicationName", "Safe-DB"),
                Dialect.Postgres to DriverProperty("application_name", "Safe-DB"),
                Dialect.Postgres to DriverProperty("targetServerType", "preferSecondary"),
                Dialect.Postgres to DriverProperty("defaultRowFetchSize", "100"),
                Dialect.Postgres to DriverProperty("tcpKeepAlive", "true"),
                Dialect.MySql to DriverProperty("serverTimezone", "UTC"),
                Dialect.MySql to DriverProperty("zeroDateTimeBehavior", "CONVERT_TO_NULL"),
                Dialect.MySql to DriverProperty("tinyInt1isBit", "false"),
                Dialect.MySql to
                    DriverProperty(
                        "sessionVariables",
                        "sql_mode='STRICT_TRANS_TABLES,NO_BACKSLASH_ESCAPES'",
                    ),
                Dialect.MySql to DriverProperty("sessionVariables", "@@session.sql_mode='ANSI'"),
                Dialect.MySql to
                    DriverProperty("sessionVariables", "wait_timeout=60,time_zone='+00:00'"),
                Dialect.MySql to DriverProperty("sessionVariables", "sql_mode=''"),
                Dialect.MySql to DriverProperty("sessionVariables", "sql_mode='a''b'"),
                Dialect.Mssql to DriverProperty("applicationIntent", "ReadOnly"),
                Dialect.Mssql to DriverProperty("Application Name", "Safe-DB"),
                Dialect.Oracle to DriverProperty("defaultRowPrefetch", "50"),
                Dialect.Oracle to DriverProperty($$"v$session.program", "Safe-DB"),
                Dialect.Oracle to DriverProperty("oracle.jdbc.timezoneAsRegion", "false"),
                Dialect.Db2 to DriverProperty("currentSchema", "REPORTING"),
                Dialect.Db2 to DriverProperty("clientProgramName", "Safe-DB"),
            )
        for ((dialect, prop) in allowedCases) {
            val result =
                sampleConnection()
                    .copy(
                        dialect = dialect,
                        port = 5432,
                        driverProperties = listOf(prop),
                    )
                    .validate()
            assertTrue(
                result.isSuccess,
                "Expected valid $dialect $prop, got ${result.exceptionOrNull()}",
            )
        }

        val riskyCases =
            listOf(
                Dialect.Postgres to DriverProperty("socketFactory", "com.evil.F"),
                Dialect.Postgres to
                    DriverProperty("options", "-c default_transaction_read_only=off"),
                Dialect.Postgres to DriverProperty("loggerFile", "/tmp/pg.log"),
                Dialect.MySql to DriverProperty("allowLoadLocalInfile", "true"),
                Dialect.MySql to DriverProperty("allowUrlInLocalInfile", "true"),
                Dialect.MySql to DriverProperty("allowMultiQueries", "true"),
                Dialect.MySql to DriverProperty("autoDeserialize", "true"),
                Dialect.MySql to DriverProperty("loggerFile", "/tmp/my.log"),
                Dialect.Mssql to DriverProperty("socketFactoryClass", "com.evil.F"),
                Dialect.Oracle to DriverProperty("oracle.net.tns_admin", "/tmp/tns"),
                Dialect.Db2 to DriverProperty("clientRerouteServerListJNDIName", "ldap://x/y"),
                Dialect.Db2 to DriverProperty("traceFile", "/tmp/db2.trc"),
            )
        for ((dialect, prop) in riskyCases) {
            val result =
                sampleConnection()
                    .copy(dialect = dialect, driverProperties = listOf(prop))
                    .validate()
            assertTrue(result.isFailure, "Expected failure for $dialect $prop")
            assertTrue(result.exceptionOrNull()!!.message!!.contains("not supported"))
        }

        val reservedCases =
            listOf(
                Dialect.Postgres to "readOnly",
                Dialect.Postgres to "readOnlyMode",
                Dialect.Postgres to "connectTimeout",
                Dialect.MySql to "readOnly",
                Dialect.MySql to "socketTimeout",
                Dialect.Oracle to "loginTimeout",
            )
        for ((dialect, name) in reservedCases) {
            val error =
                assertFailsWith<IllegalArgumentException>("$dialect $name") {
                    validateDriverProperties(dialect, listOf(DriverProperty(name, "1")))
                        .getOrThrow()
                }
            assertTrue(error.message!!.contains("managed by Safe-DB"), error.message)
        }

        val aliasDup =
            validateDriverProperties(
                Dialect.Postgres,
                listOf(
                    DriverProperty("ApplicationName", "a"),
                    DriverProperty("application_name", "b"),
                ),
            )
        assertTrue(aliasDup.isFailure)
        assertTrue(aliasDup.exceptionOrNull()!!.message!!.contains("unique"))

        val invalidValues =
            listOf(
                Dialect.Postgres to DriverProperty("targetServerType", "bad"),
                Dialect.Postgres to DriverProperty("defaultRowFetchSize", "-1"),
                Dialect.Postgres to DriverProperty("tcpKeepAlive", "yes"),
                Dialect.MySql to DriverProperty("zeroDateTimeBehavior", "INVALID"),
                Dialect.Mssql to DriverProperty("applicationIntent", "Admin"),
                Dialect.Oracle to DriverProperty("defaultRowPrefetch", "0"),
                Dialect.MySql to DriverProperty("sessionVariables", "   "),
                Dialect.MySql to DriverProperty("sessionVariables", "sql_mode='unclosed"),
                Dialect.MySql to DriverProperty("sessionVariables", "wait_timeout=1; DROP TABLE t"),
                Dialect.MySql to DriverProperty("sessionVariables", "wait_timeout=(SELECT 1)"),
                Dialect.MySql to DriverProperty("sessionVariables", "@x=1"),
                Dialect.MySql to DriverProperty("sessionVariables", "sql_mode:=1"),
                Dialect.MySql to DriverProperty("sessionVariables", "sql_mode='a''b'c'"),
                Dialect.MySql to DriverProperty("sessionVariables", "wait_timeout=1-- comment"),
                Dialect.MySql to DriverProperty("sessionVariables", "transaction_read_only=0"),
                Dialect.MySql to DriverProperty("sessionVariables", "@@session.tx_read_only=OFF"),
                Dialect.MySql to DriverProperty("sessionVariables", "local_infile=1"),
                Dialect.MySql to DriverProperty("sessionVariables", "sql_mode="),
                Dialect.MySql to DriverProperty("sessionVariables", "sql_mode='ok', "),
                Dialect.MySql to DriverProperty("sessionVariables", "sql_mode='bad\\esc'"),
            )
        for ((dialect, prop) in invalidValues) {
            assertTrue(
                validateDriverProperties(dialect, listOf(prop)).isFailure,
                "Expected invalid value failure for $dialect $prop",
            )
        }

        assertEquals(
            "ApplicationName",
            canonicalAllowedDriverPropertyName(Dialect.Postgres, "application_name"),
        )
        assertTrue(isAllowedDriverPropertyName(Dialect.Postgres, "ApplicationName"))
        assertFalse(isAllowedDriverPropertyName(Dialect.Postgres, "socketFactory"))
        assertNotNull(validateAllowedDriverPropertyValue(Dialect.Postgres, "unknown", "1"))
        assertNull(validateAllowedDriverPropertyValue(Dialect.Postgres, "tcpKeepAlive", "TRUE"))
    }

    @Test
    fun managedTlsFactoryAndOracleDnPropertiesCannotBeSaved() {
        assertFailsWith<IllegalArgumentException> {
            sampleConnection()
                .copy(driverProperties = listOf(DriverProperty("SSL_FACTORY", "custom.Factory")))
                .validate()
                .getOrThrow()
        }
        assertFailsWith<IllegalArgumentException> {
            sampleConnection()
                .copy(
                    dialect = Dialect.Oracle,
                    transportSecurity =
                        TransportSecurity(
                            TransportSecurityMode.VerifyIdentity,
                            oracleWalletLocation = "/wallet",
                        ),
                    driverProperties =
                        listOf(DriverProperty("oracle.net.ssl_server_dn_match", "false")),
                )
                .validate()
                .getOrThrow()
        }
    }

    @Test
    fun driverPropertyOrderDoesNotChangeFingerprintButValuesDo() {
        val base = sampleConnection()
        val first =
            base.copy(
                driverProperties =
                    listOf(
                        DriverProperty("currentSchema", "reporting"),
                        DriverProperty("ApplicationName", "Safe-DB"),
                    ),
            )
        val reordered = first.copy(driverProperties = first.driverProperties.reversed())
        val changed =
            first.copy(driverProperties = listOf(DriverProperty("currentSchema", "analytics")))

        assertEquals(first.credentialFingerprint(), reordered.credentialFingerprint())
        assertNotEquals(first.credentialFingerprint(), changed.credentialFingerprint())
    }

    @Test
    fun validateEnforcesHostAndDatabaseSafetyAcrossAllDialects() {
        for (dialect in Dialect.entries) {
            val base =
                sampleConnection()
                    .copy(
                        dialect = dialect,
                        port =
                            when (dialect) {
                                Dialect.Postgres -> 5432
                                Dialect.MySql -> 3306
                                Dialect.Mssql -> 1433
                                Dialect.Oracle -> 1521
                                Dialect.Db2 -> 50000
                            },
                    )
            assertTrue(base.copy(host = "::1").validate().isSuccess, "$dialect ::1")
            assertTrue(base.copy(host = "db-1.example.com").validate().isSuccess, "$dialect host")

            for (badHost in
                listOf(
                    "db\nexample.com",
                    "db\u0000",
                    "db example.com",
                    "localhost ",
                    "127.0.0.1:1521",
                    ":",
                    "[::1",
                    "::1]",
                    "[db.example.com]",
                )) {
                assertTrue(
                    base.copy(host = badHost).validate().isFailure,
                    "$dialect badHost=$badHost",
                )
            }
            for (ch in listOf(';', '/', '?', '#', '@', '=', '&', ',', '\\', '{', '}')) {
                assertTrue(
                    base.copy(host = "db${ch}example").validate().isFailure,
                    "$dialect host=$ch",
                )
            }

            for (badDb in listOf("app\n1", "app\u0000")) {
                assertTrue(base.copy(database = badDb).validate().isFailure, "$dialect badDb")
            }
            for (ch in listOf(';', '/', '?', '#', '@', '=', '&', '\\', '{', '}')) {
                assertTrue(
                    base.copy(database = "app${ch}x").validate().isFailure,
                    "$dialect db=$ch",
                )
            }
        }

        val oracleBase = sampleConnection().copy(dialect = Dialect.Oracle, port = 1521)
        assertTrue(oracleBase.copy(host = "[::1]").validate().isSuccess)
        assertTrue(oracleBase.copy(host = "db_1.example-prod").validate().isSuccess)
        assertTrue(oracleBase.copy(database = "ORCL_PDB1.local-1").validate().isSuccess)
        assertTrue(oracleBase.copy(database = "analytics db").validate().isFailure)
        assertTrue(oracleBase.copy(database = "::1").validate().isFailure)

        for (dialect in listOf(Dialect.Postgres, Dialect.MySql, Dialect.Mssql)) {
            assertTrue(
                sampleConnection()
                    .copy(dialect = dialect, database = "analytics db")
                    .validate()
                    .isSuccess,
                "$dialect space in database",
            )
        }
        assertTrue(
            sampleConnection()
                .copy(dialect = Dialect.Db2, port = 50000, database = "app:extra=1")
                .validate()
                .isFailure,
        )
        assertEquals(
            sampleConnection().copy(host = "::1").credentialFingerprint(),
            sampleConnection().copy(host = "[::1]").credentialFingerprint(),
        )
    }

    @Test
    fun validateConnectionHostAndDatabaseCoverDialectRules() {
        assertTrue(validateConnectionHost(null, "db.example.com").isSuccess)
        assertEquals(
            "Host cannot contain whitespace",
            validateConnectionHost(null, "bad host").exceptionOrNull()?.message,
        )
        assertEquals(
            "Host contains invalid characters",
            validateConnectionHost(Dialect.Oracle, "host\u00e9.example.com")
                .exceptionOrNull()
                ?.message,
        )

        assertTrue(validateConnectionDatabase(null, "app:1").isSuccess)
        assertTrue(validateConnectionDatabase(Dialect.Postgres, "app:1").isSuccess)
        assertTrue(
            validateConnectionDatabase(Dialect.Db2, "app:1")
                .exceptionOrNull()
                ?.message
                ?.contains("':'") == true,
        )
        assertEquals(
            "Database contains invalid characters",
            validateConnectionDatabase(Dialect.Oracle, "app\u00e9").exceptionOrNull()?.message,
        )
    }

    @Test
    fun validateConnectionDatabaseUsesCustomFieldLabelAcrossAllErrorPaths() {
        assertEquals(
            "Service name is required",
            validateConnectionDatabase(Dialect.Oracle, "   ", fieldLabel = "Service name")
                .exceptionOrNull()
                ?.message,
        )
        assertEquals(
            "Service cannot contain control characters",
            validateConnectionDatabase(Dialect.Oracle, "app\n1", fieldLabel = "Service")
                .exceptionOrNull()
                ?.message,
        )
        assertEquals(
            "Service cannot contain ';', '/', '?', '#', '@', '=', '&', '\\', '{', or '}'",
            validateConnectionDatabase(Dialect.Oracle, "app;1", fieldLabel = "Service")
                .exceptionOrNull()
                ?.message,
        )
        assertEquals(
            "Location cannot contain ':', ';', '/', '?', '#', '@', '=', '&', '\\', '{', or '}'",
            validateConnectionDatabase(Dialect.Db2, "app:1", fieldLabel = "Location")
                .exceptionOrNull()
                ?.message,
        )
        assertEquals(
            "Service name contains invalid characters",
            validateConnectionDatabase(Dialect.Oracle, "app\u00e9", fieldLabel = "Service name")
                .exceptionOrNull()
                ?.message,
        )
    }

    @Test
    fun validationHelpersReturnInvalidConnectionException() {
        val base = sampleConnection()
        val propError =
            assertFailsWith<InvalidConnectionException> {
                validateDriverProperties(
                        Dialect.Postgres,
                        listOf(DriverProperty("loggerLevel", "TRACE")),
                    )
                    .getOrThrow()
            }
        assertTrue(propError.message!!.contains("not supported"))

        val hostError =
            assertFailsWith<InvalidConnectionException> {
                validateConnectionHost(Dialect.Postgres, "bad host").getOrThrow()
            }
        assertEquals("Host cannot contain whitespace", hostError.message)

        val dbError =
            assertFailsWith<InvalidConnectionException> {
                validateConnectionDatabase(Dialect.Db2, "app:1").getOrThrow()
            }
        assertTrue(dbError.message!!.contains("':'"))

        val defError =
            assertFailsWith<InvalidConnectionException> {
                base
                    .copy(driverProperties = listOf(DriverProperty("loggerLevel", "TRACE")))
                    .validate()
                    .getOrThrow()
            }
        assertEquals(propError.message, defError.message)
    }
}

private fun sampleConnection() =
    ConnectionDef(
        id = "c1",
        name = "Test",
        dialect = Dialect.Postgres,
        host = "localhost",
        port = 5432,
        database = "demo",
        username = "readonly",
        transportSecurity = TransportSecurity(mode = TransportSecurityMode.Disabled),
    )

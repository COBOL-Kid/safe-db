package com.safedb.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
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
        assertTrue(
            base
                .copy(
                    dialect = Dialect.Mssql,
                    driverProperties =
                        listOf(DriverProperty("clientKey", "/certificates/client-key.pem")),
                )
                .validate()
                .isSuccess,
        )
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

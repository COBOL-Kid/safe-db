package com.safedb.ui

import com.safedb.connection.displayedTransportMode
import com.safedb.connection.formatConnectionString
import com.safedb.connection.transportCompatibilityWarning
import com.safedb.connection.transportOptionsFor
import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.DriverProperty
import com.safedb.model.TransportSecurity
import com.safedb.model.TransportSecurityMode
import com.safedb.model.displayName
import com.safedb.secrets.MissingPasswordReason
import com.safedb.secrets.PasswordNotFoundException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConnectionFormStateTest {
    @Test
    fun transportOptionsMatchDialectCapabilities() {
        assertEquals(
            listOf(
                TransportSecurityMode.VerifyIdentity,
                TransportSecurityMode.VerifyCa,
                TransportSecurityMode.EncryptOnly,
                TransportSecurityMode.Disabled,
            ),
            transportOptionsFor(Dialect.Postgres).map { it.value },
        )
        assertEquals(
            listOf(
                TransportSecurityMode.VerifyIdentity,
                TransportSecurityMode.EncryptOnly,
                TransportSecurityMode.Disabled,
            ),
            transportOptionsFor(Dialect.Mssql).map { it.value },
        )
        assertEquals(
            listOf(
                TransportSecurityMode.VerifyIdentity,
                TransportSecurityMode.VerifyCa,
                TransportSecurityMode.Disabled,
            ),
            transportOptionsFor(Dialect.Oracle).map { it.value },
        )
        val recommended = transportOptionsFor(Dialect.Postgres).first()
        assertTrue(recommended.recommended)
        assertEquals("SSL with hostname verification", recommended.label)
        assertTrue(recommended.description.contains("verifies the database hostname"))
        assertEquals(
            "SSL certificate verification only (no hostname check)",
            transportOptionsFor(Dialect.MySql)
                .first { it.value == TransportSecurityMode.VerifyCa }
                .label,
        )
        assertEquals(
            "SSL encrypt only (no cert check)",
            transportOptionsFor(Dialect.Mssql)
                .first { it.value == TransportSecurityMode.EncryptOnly }
                .label,
        )
        assertEquals(
            "SSL disabled (unencrypted)",
            transportOptionsFor(Dialect.Postgres)
                .first { it.value == TransportSecurityMode.Disabled }
                .label,
        )
        assertEquals(
            listOf(
                "TCPS with server identity verification",
                "TCPS certificate verification only (no identity check)",
                "TCPS disabled (unencrypted TCP)",
            ),
            transportOptionsFor(Dialect.Oracle).map { it.label },
        )
        assertTrue(
            transportOptionsFor(Dialect.Mssql)
                .first { it.value == TransportSecurityMode.EncryptOnly }
                .description
                .contains("without validating the server certificate"),
        )
    }

    @Test
    fun legacyTransportModesDisplaySafelyWithoutRewritingStoredValue() {
        val sqlServer =
            ConnectionFormState(
                sampleConnection()
                    .copy(
                        dialect = Dialect.Mssql,
                        transportSecurity = TransportSecurity(TransportSecurityMode.VerifyCa),
                    ),
            )
        assertEquals(
            TransportSecurityMode.VerifyIdentity,
            displayedTransportMode(sqlServer.dialect, sqlServer.transportMode),
        )
        assertEquals(TransportSecurityMode.VerifyCa, sqlServer.buildDef().transportSecurity.mode)

        val oracle =
            ConnectionFormState(
                sampleConnection()
                    .copy(
                        dialect = Dialect.Oracle,
                        transportSecurity =
                            TransportSecurity(
                                TransportSecurityMode.EncryptOnly,
                                oracleWalletLocation = "/wallet",
                            ),
                    ),
            )
        assertEquals(
            TransportSecurityMode.VerifyCa,
            displayedTransportMode(oracle.dialect, oracle.transportMode),
        )
        assertEquals(TransportSecurityMode.EncryptOnly, oracle.buildDef().transportSecurity.mode)

        val db2 =
            ConnectionFormState(
                sampleConnection()
                    .copy(
                        dialect = Dialect.Db2,
                        port = 50000,
                        transportSecurity = TransportSecurity(TransportSecurityMode.VerifyCa),
                    ),
            )
        assertEquals(
            TransportSecurityMode.VerifyIdentity,
            displayedTransportMode(db2.dialect, db2.transportMode),
        )
        assertEquals(TransportSecurityMode.VerifyCa, db2.buildDef().transportSecurity.mode)
        assertEquals(
            "Db2 SSL is either on with hostname verification or off; this mode is shown as SSL with hostname verification.",
            transportCompatibilityWarning(db2.dialect, db2.transportMode),
        )
    }

    @Test
    fun oracleWalletPersistsOnlyWhenApplicable() {
        val state = ConnectionFormState()
        state.handleHostInput("db.example.com")
        state.selectDialect(Dialect.Oracle)
        assertEquals(TransportSecurityMode.VerifyIdentity, state.transportMode)
        state.updateOracleWallet("  /wallet  ")
        val oracle = state.buildDef().transportSecurity
        assertEquals("/wallet", oracle.oracleWalletLocation)

        state.changeTransportMode(TransportSecurityMode.Disabled)
        assertNull(state.buildDef().transportSecurity.oracleWalletLocation)
    }

    @Test
    fun loadingProfileDoesNotRewriteLegacyHiddenWallet() {
        val original =
            sampleConnection()
                .copy(
                    transportSecurity =
                        TransportSecurity(
                            TransportSecurityMode.EncryptOnly,
                            oracleWalletLocation = "/legacy-unused-wallet",
                        ),
                )
        val state = ConnectionFormState(original)

        assertEquals(original.transportSecurity, state.buildDef().transportSecurity)

        state.changeTransportMode(TransportSecurityMode.Disabled)
        assertNull(state.buildDef().transportSecurity.oracleWalletLocation)
    }

    @Test
    fun newFormUsesStableIdAndLocalTransportDefaults() {
        val state = ConnectionFormState()
        val first = state.buildDef()
        val second = state.buildDef()

        assertEquals(first.id, second.id)
        assertEquals(TransportSecurityMode.Disabled, state.transportMode)
    }

    @Test
    fun remoteHostAutomaticallyUsesVerifiedTransportUntilManuallyOverridden() {
        val state = ConnectionFormState()

        state.handleHostInput("db.example.com")
        assertEquals(TransportSecurityMode.VerifyIdentity, state.transportMode)

        state.changeTransportMode(TransportSecurityMode.EncryptOnly)
        state.handleHostInput("localhost")
        assertEquals(TransportSecurityMode.EncryptOnly, state.transportMode)
    }

    @Test
    fun applyConnectionStringPopulatesFieldsAndSafeDriverProperties() {
        val state = ConnectionFormState()
        state.connectionString =
            "postgresql://user:secret@db.example.com:5432/app?sslmode=verify-full&currentSchema=reporting"

        state.applyParsedInput()

        assertEquals("db.example.com", state.host)
        assertEquals("app", state.database)
        assertEquals("user", state.username)
        assertEquals("secret", state.password)
        assertEquals("currentSchema", state.driverProperties.single().name)
        assertEquals("reporting", state.driverProperties.single().value)
        assertFalse(state.connectionString.contains("secret"))
    }

    @Test
    fun editFormPreservesIdAndNeverPreloadsPassword() {
        val original = sampleConnection()
        val state = ConnectionFormState(original)

        assertEquals(original.id, state.buildDef().id)
        assertEquals("", state.password)
        assertFalse(state.passwordChangeEnabled)
        assertNull(state.passwordForOperation())
        assertTrue(state.connectionString.contains("readonly@"))
    }

    @Test
    fun nameOnlyEditKeepsSavedPassword() {
        val state = ConnectionFormState(sampleConnection())

        state.updateName("Renamed")

        assertFalse(state.credentialMaterialChanged())
        assertNull(state.validateForm())
        assertNull(state.passwordForOperation())
    }

    @Test
    fun endpointOrPropertyEditRequiresExplicitPasswordChange() {
        val state = ConnectionFormState(sampleConnection())
        state.handleHostInput("other.example.com")

        assertTrue(state.credentialMaterialChanged())
        assertTrue(state.validateForm()!!.contains("password"))

        state.enablePasswordChange()
        assertNull(state.validateForm())
        assertEquals("", state.passwordForOperation())
    }

    @Test
    fun validateFormDelegatesHostAndDatabaseValidationBeforePasswordPrompt() {
        val state = ConnectionFormState(sampleConnection())
        state.handleHostInput("127.0.0.1:5432")

        val error = state.validateForm()
        assertNotNull(error)
        assertFalse(error.contains("password"))
    }

    @Test
    fun driverPropertyOperationsAffectBuiltDefinitionAndFingerprint() {
        val state = ConnectionFormState(sampleConnection())
        val originalFingerprint = state.original!!.credentialFingerprint()

        state.addDriverProperty()
        state.updateDriverPropertyName(1, "currentSchema")
        state.updateDriverPropertyValue(1, "analytics")
        state.enablePasswordChange()

        assertEquals(2, state.buildDef().driverProperties.size)
        assertNotEquals(originalFingerprint, state.buildDef().credentialFingerprint())

        state.removeDriverProperty(1)
        assertEquals(1, state.buildDef().driverProperties.size)
    }

    @Test
    fun db2OffersDisabledAndVerifyIdentity() {
        val options = transportOptionsFor(Dialect.Db2)
        assertEquals(
            listOf(TransportSecurityMode.VerifyIdentity, TransportSecurityMode.Disabled),
            options.map { it.value },
        )
        assertTrue(options.first().description.contains("BASIC"))
        assertEquals("Db2", Dialect.Db2.displayName())
    }

    @Test
    fun db2SelectionSwitchesToDefaultPortWithoutWallet() {
        val state = ConnectionFormState()
        state.selectDialect(Dialect.Db2)

        assertEquals(50000, state.port)

        state.updateDatabase("sample")
        state.updateUsername("readonly")
        state.changeTransportMode(TransportSecurityMode.VerifyIdentity)
        assertNull(state.validateForm())
        assertNull(state.buildDef().transportSecurity.oracleWalletLocation)
    }

    @Test
    fun dialectSelectionKeepsAutomaticPortInSync() {
        val state = ConnectionFormState()

        state.selectDialect(Dialect.MySql)

        assertEquals(3306, state.port)
    }

    @Test
    fun unnamedConnectionUsesTheDialectDisplayName() {
        val state = ConnectionFormState()
        state.selectDialect(Dialect.MySql)
        state.updateDatabase("shop")
        state.updateUsername("readonly")

        assertEquals("MySQL localhost:3306", state.buildDef().name)
    }

    @Test
    fun manuallyEnteredPortSurvivesDialectChange() {
        val state = ConnectionFormState()
        state.handlePortInput("15432")

        state.selectDialect(Dialect.MySql)

        assertEquals(15432, state.port)
    }

    @Test
    fun applyingStringWithoutPasswordClearsNewConnectionPassword() {
        val state = ConnectionFormState()
        state.updatePassword("old")
        state.connectionString = "postgresql://user@localhost/db"

        state.applyParsedInput()

        assertEquals("", state.password)
        assertTrue(state.passwordChangeEnabled)
    }

    @Test
    fun applyingPasswordFreeStringToEditDoesNotPretendCredentialWasLoaded() {
        val state = ConnectionFormState(sampleConnection())
        state.connectionString = "postgresql://readonly@db.example.com/app"

        state.applyParsedInput()

        assertFalse(state.passwordChangeEnabled)
        assertNull(state.passwordForOperation())
    }

    @Test
    fun applyingGeneratedOracleStringKeepsTheSavedUsernameAndPassword() {
        val original =
            sampleConnection()
                .copy(
                    dialect = Dialect.Oracle,
                    port = 1521,
                    database = "service",
                    transportSecurity = TransportSecurity(TransportSecurityMode.Disabled),
                    driverProperties = emptyList(),
                )
        val state = ConnectionFormState(original)

        state.applyParsedInput()

        assertEquals("readonly", state.username)
        assertFalse(state.passwordChangeEnabled)
        assertNull(state.passwordForOperation())
        assertFalse(state.credentialMaterialChanged())
        assertNull(state.validateForm())
    }

    @Test
    fun duplicateDriverPropertyNamesFailValidationIgnoringCase() {
        val state = ConnectionFormState()
        state.updateDatabase("app")
        state.updateUsername("readonly")
        state.addDriverProperty()
        state.updateDriverPropertyName(0, "currentSchema")
        state.addDriverProperty()
        state.updateDriverPropertyName(1, "CURRENTSCHEMA")

        assertTrue(state.validateForm()!!.contains("unique"))
    }

    @Test
    fun secretLikeDriverPropertyFailsValidation() {
        val state = ConnectionFormState()
        state.updateDatabase("app")
        state.updateUsername("readonly")
        state.addDriverProperty()
        state.updateDriverPropertyName(0, "clientSecret")

        assertTrue(state.validateForm()!!.contains("secret"))
    }

    @Test
    fun unsupportedUrlAndManualDriverParametersAreWarnedOrRejected() {
        val state = ConnectionFormState()
        state.connectionString =
            "postgresql://user:secret@db.example.com:5432/app?currentSchema=reporting&socketFactory=com.evil.F"

        state.applyParsedInput()

        assertEquals(
            listOf("currentSchema" to "reporting"),
            state.driverProperties.map { it.name to it.value },
        )
        assertTrue(
            state.parseWarnings.any {
                "socketFactory" in it && "not supported for PostgreSQL" in it
            },
        )

        state.addDriverProperty()
        state.updateDriverPropertyName(1, "socketFactory")
        state.updateDriverPropertyValue(1, "com.evil.F")
        val validationError = state.validateForm()!!
        assertTrue(validationError.contains("not supported for PostgreSQL"))
        assertTrue(validationError.contains("ApplicationName"))
    }

    @Test
    fun oracleVerifiedTransportRequiresWallet() {
        val state = ConnectionFormState()
        state.selectDialect(Dialect.Oracle)
        state.updateDatabase("service")
        state.updateUsername("readonly")
        state.changeTransportMode(TransportSecurityMode.VerifyIdentity)

        assertTrue(state.validateForm()!!.contains("wallet"))

        state.updateOracleWallet("/wallet")
        assertNull(state.validateForm())
    }

    @Test
    fun requirePasswordReentryOpensPasswordEntryAndLocksKeepSaved() {
        val state = ConnectionFormState(sampleConnection())
        val initialFocusRequest = state.passwordFocusRequest

        state.handleTestError(
            PasswordNotFoundException("Not stored", MissingPasswordReason.NotStored),
        )

        assertTrue(state.savedPasswordMissing)
        assertTrue(state.passwordChangeEnabled)
        assertEquals("", state.password)
        assertFalse(state.showPassword)
        assertEquals(
            "Password not found for this connection. Enter the password above to test or save.",
            state.testError,
        )
        assertEquals(initialFocusRequest + 1, state.passwordFocusRequest)

        state.updatePassword("secret")
        state.keepSavedPassword()
        assertTrue(state.passwordChangeEnabled)
        assertEquals("secret", state.password)
    }

    @Test
    fun handleTestErrorCoversMissingPasswordBranchesAndClearsPriorResults() {
        val disabledState = ConnectionFormState(sampleConnection())
        disabledState.testResult = "stale ok"
        disabledState.formError = "stale form error"
        disabledState.handleTestError(
            PasswordNotFoundException("Disabled backend", MissingPasswordReason.DisabledOverride),
        )
        assertFalse(disabledState.savedPasswordMissing)
        assertFalse(disabledState.passwordChangeEnabled)
        assertEquals("Disabled backend", disabledState.testError)
        assertNull(disabledState.testResult)
        assertNull(disabledState.formError)

        val memoryState = ConnectionFormState(sampleConnection())
        memoryState.testResult = "stale ok"
        memoryState.formError = "stale form error"
        memoryState.handleTestError(
            PasswordNotFoundException("Memory store", MissingPasswordReason.MemoryStore),
        )
        assertTrue(memoryState.savedPasswordMissing)
        assertTrue(memoryState.passwordChangeEnabled)
        assertTrue(memoryState.testError!!.contains("memory only for this session"))
        assertNull(memoryState.testResult)
        assertNull(memoryState.formError)

        val notStoredState = ConnectionFormState(sampleConnection())
        notStoredState.handleTestError(
            PasswordNotFoundException("Not stored", MissingPasswordReason.NotStored),
        )
        assertTrue(notStoredState.savedPasswordMissing)
        assertTrue(notStoredState.passwordChangeEnabled)
        assertEquals(
            "Password not found for this connection. Enter the password above to test or save.",
            notStoredState.testError,
        )

        val alreadyEditingPassword = ConnectionFormState(sampleConnection())
        alreadyEditingPassword.enablePasswordChange()
        alreadyEditingPassword.handleTestError(
            PasswordNotFoundException("Explicit password error", MissingPasswordReason.NotStored),
        )
        assertFalse(alreadyEditingPassword.savedPasswordMissing)
        assertEquals("Explicit password error", alreadyEditingPassword.testError)

        val genericState = ConnectionFormState(sampleConnection())
        genericState.testResult = "stale ok"
        genericState.formError = "stale form error"
        genericState.handleTestError(IllegalStateException("Network timeout"))
        assertEquals("Network timeout", genericState.testError)
        assertNull(genericState.testResult)
        assertNull(genericState.formError)
    }

    @Test
    fun applyParsedInputReportsParseErrorsAndKeepSavedPasswordRevertsEdit() {
        val state = ConnectionFormState(sampleConnection())
        state.connectionString = "not-a-valid-jdbc-string"
        state.applyParsedInput()
        assertTrue(!state.parseError.isNullOrBlank())

        state.enablePasswordChange()
        state.password = "temp"
        assertTrue(state.passwordChangeEnabled)
        state.keepSavedPassword()
        assertFalse(state.passwordChangeEnabled)
        assertEquals("", state.password)
    }

    @Test
    fun portInputFiltersNonDigitsAndCapsLengthWithoutWipingExistingDigits() {
        val state = ConnectionFormState()
        state.handlePortInput("12ab34")
        assertEquals(1234, state.port)

        state.handlePortInput("5433 ")
        assertEquals(5433, state.port)

        state.handlePortInput("99999999999")
        assertEquals(99999, state.port)

        state.handlePortInput("-5")
        assertEquals(5, state.port)
    }

    @Test
    fun failedParseScrubsPasswordClearsOnEditAndRejectsDuplicateNames() {
        val state = ConnectionFormState()
        state.updateConnectionString("bogus://user:secret@host/db")
        state.applyParsedInput()
        assertTrue(!state.parseError.isNullOrBlank())
        assertFalse(state.connectionString.contains("secret"))

        state.selectDialect(Dialect.MySql)
        assertNull(state.parseError)

        state.updateName("Production Replica")
        state.updateDatabase("app")
        state.updateUsername("readonly")
        val dupError = state.validateForm(existingConnections = listOf(sampleConnection()))
        assertTrue(dupError!!.contains("already exists"))

        val editSame = ConnectionFormState(sampleConnection())
        assertNull(editSame.validateForm(existingConnections = listOf(sampleConnection())))
    }

    @Test
    fun explicitSslConnectionStringPreservesTransportAcrossSubsequentHostChanges() {
        val state = ConnectionFormState()
        state.connectionString = "postgresql://user@db.example.com:5432/app?sslmode=require"

        state.applyParsedInput()

        assertEquals(TransportSecurityMode.EncryptOnly, state.transportMode)
        assertTrue(state.transportOverridden)

        state.handleHostInput("localhost")
        assertEquals(TransportSecurityMode.EncryptOnly, state.transportMode)
    }

    @Test
    fun editingConnectionStringApplyPreservesOverriddenFlag() {
        val state = ConnectionFormState(sampleConnection())
        state.connectionString = "postgresql://readonly@db.example.com/app"

        state.applyParsedInput()

        assertTrue(state.transportOverridden)
        assertEquals(TransportSecurityMode.VerifyIdentity, state.transportMode)

        state.handleHostInput("localhost")
        assertEquals(TransportSecurityMode.VerifyIdentity, state.transportMode)
    }

    @Test
    fun nonExplicitNewConnectionStringStillAdaptsToHostChanges() {
        val state = ConnectionFormState()
        state.connectionString = "postgresql://user@db.example.com:5432/app"

        state.applyParsedInput()

        assertEquals(TransportSecurityMode.VerifyIdentity, state.transportMode)
        assertFalse(state.transportOverridden)

        state.handleHostInput("localhost")
        assertEquals(TransportSecurityMode.Disabled, state.transportMode)
    }

    @Test
    fun oracleWalletSurvivesApplyAndHostEdits() {
        val parsedState = ConnectionFormState()
        parsedState.connectionString =
            "jdbc:oracle:thin:@//db.example.com:1521/orcl?wallet_location=/wallet"

        parsedState.applyParsedInput()

        assertEquals(Dialect.Oracle, parsedState.dialect)
        assertEquals("/wallet", parsedState.oracleWalletLocation)
        assertTrue(parsedState.transportOverridden)
        val parsedMode = parsedState.transportMode

        parsedState.handleHostInput("localhost")
        assertEquals("/wallet", parsedState.oracleWalletLocation)
        assertEquals(parsedMode, parsedState.transportMode)

        val manualState = ConnectionFormState()
        manualState.selectDialect(Dialect.Oracle)
        manualState.updateOracleWallet("/manual-wallet")
        manualState.handleHostInput("db.example.com")
        assertEquals("/manual-wallet", manualState.oracleWalletLocation)
    }

    @Test
    fun ipv6ConnectionStringRoundTripsInEditAndNewForm() {
        val ipv6Original =
            sampleConnection()
                .copy(
                    host = "::1",
                    port = 5432,
                    transportSecurity = TransportSecurity(TransportSecurityMode.Disabled),
                    driverProperties = emptyList(),
                )
        val editState = ConnectionFormState(ipv6Original)
        assertTrue(editState.connectionString.contains("[::1]:5432"))

        editState.applyParsedInput()
        assertNull(editState.parseError)
        assertEquals("::1", editState.host)
        assertFalse(editState.credentialMaterialChanged())
        assertNull(editState.validateForm())

        val cases =
            listOf(
                Triple(
                    "postgresql://readonly:secret@[2001:db8::1]:5432/app?sslmode=verify-full",
                    "[2001:db8::1]:5432",
                    "2001:db8::1",
                ),
                Triple(
                    "jdbc:sqlserver://[2001:db8::1]:1433;databaseName=app;user=readonly;encrypt=true",
                    "[2001:db8::1]:1433",
                    "2001:db8::1",
                ),
                Triple(
                    "jdbc:oracle:thin:@tcps://[2001:db8::1]:2484/orcl?wallet_location=/wallet",
                    "[2001:db8::1]:2484",
                    "2001:db8::1",
                ),
                Triple(
                    "jdbc:db2://[::1]:50000/SAFEDB:sslConnection=false;",
                    "[::1]:50000",
                    "::1",
                ),
            )
        for ((input, expectedAuthority, expectedHost) in cases) {
            val state = ConnectionFormState()
            state.connectionString = input
            state.applyParsedInput()

            assertNull(state.parseError, "Unexpected parse error for $input: ${state.parseError}")
            assertEquals(expectedHost, state.host)
            assertFalse(state.connectionString.contains("secret"))
            if (state.username.isBlank()) {
                state.updateUsername("readonly")
            }
            assertNull(state.validateForm(), "Unexpected validation error for $input")
            val formatted = formatConnectionString(state.buildDef())
            assertTrue(
                formatted.contains(expectedAuthority),
                "Expected $expectedAuthority in formatted '$formatted'",
            )
        }
    }

    private fun sampleConnection() =
        ConnectionDef(
            id = "c1",
            name = "Production Replica",
            dialect = Dialect.Postgres,
            host = "db.example.com",
            port = 5432,
            database = "app",
            username = "readonly",
            transportSecurity = TransportSecurity(TransportSecurityMode.VerifyIdentity),
            driverProperties = listOf(DriverProperty("applicationName", "Safe-DB")),
        )
}

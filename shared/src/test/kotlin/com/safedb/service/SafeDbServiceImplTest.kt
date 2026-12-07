package com.safedb.service

import com.safedb.model.CURRENT_CONNECTION_VERSION
import com.safedb.model.CURRENT_SCHEMA_VERSION
import com.safedb.model.ColumnCategory
import com.safedb.model.ColumnInfo
import com.safedb.model.ColumnSel
import com.safedb.model.CompiledQuery
import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.DriverProperty
import com.safedb.model.EvidenceConfidence
import com.safedb.model.ExplainResult
import com.safedb.model.FilterGroup
import com.safedb.model.HistoryEntry
import com.safedb.model.IndexInfo
import com.safedb.model.InvalidConnectionException
import com.safedb.model.MetadataCoverage
import com.safedb.model.NormalizedQueryPlan
import com.safedb.model.Outcome
import com.safedb.model.PlanAccessMethod
import com.safedb.model.PlanRelationAccess
import com.safedb.model.PlanUnavailableReason
import com.safedb.model.QueryResult
import com.safedb.model.QuerySpec
import com.safedb.model.ResultCell
import com.safedb.model.ResultColumn
import com.safedb.model.Schema
import com.safedb.model.Settings
import com.safedb.model.TableInfo
import com.safedb.model.TableRef
import com.safedb.model.TableSizeClass
import com.safedb.model.TableSizeEstimate
import com.safedb.model.TransportSecurity
import com.safedb.model.TransportSecurityMode
import com.safedb.query.QUERY_RISK_SCORE_VERSION
import com.safedb.query.QueryError
import com.safedb.query.QueryRiskSeverity
import com.safedb.query.QueryRunner
import com.safedb.query.RiskGateState
import com.safedb.secrets.CredentialSession
import com.safedb.secrets.CredentialStore
import com.safedb.secrets.DisabledMemoryStore
import com.safedb.secrets.SecretsManager
import com.safedb.store.ConfigStore
import com.safedb.store.QueryStore
import com.safedb.store.SettingsStore
import java.nio.file.Files
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

class SafeDbServiceImplTest {
    @BeforeTest
    fun setup() {
        CredentialSession.lockCredentials()
    }

    @Test
    fun deleteConnectionRestoresProfileWhenCredentialDeleteFails() = runBlocking {
        SecretsManager.useStoreForTest(FailingDeleteStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        val settingsStore = SettingsStore.new(dir)
        settingsStore.save(
            Settings.default()
                .copy(
                    defaultConnectionId = "c1",
                    defaultSchema = "public",
                    lastSelectedSchemas = mapOf("c1" to "public", "c2" to "reporting"),
                ),
        )
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = QueryStore.new(dir),
                settingsStore = settingsStore,
            )
        configStore.save(sampleConnection())

        assertFailsWith<IllegalStateException> { service.deleteConnection("c1") }

        assertEquals("Delete me", configStore.get("c1")?.name)
        val preserved = settingsStore.load()
        assertEquals("c1", preserved.defaultConnectionId)
        assertEquals("public", preserved.defaultSchema)
        assertEquals(mapOf("c1" to "public", "c2" to "reporting"), preserved.lastSelectedSchemas)
    }

    @Test
    fun deleteConnectionClearsDefaultConnectionSchemaAndLastSelectedSchemas(): Unit = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-delete-default")
        try {
            val configStore = ConfigStore.new(dir)
            val settingsStore = SettingsStore.new(dir)
            val service =
                SafeDbServiceImpl(
                    configStore = configStore,
                    queryStore = QueryStore.new(dir),
                    settingsStore = settingsStore,
                )
            service.createConnection(sampleConnection().copy(id = "c1", name = "First"), "pw1")
            service.createConnection(sampleConnection().copy(id = "c2", name = "Second"), "pw2")
            settingsStore.save(
                Settings.default()
                    .copy(
                        defaultConnectionId = "c1",
                        defaultSchema = "public",
                        lastSelectedSchemas = mapOf("c1" to "public", "c2" to "reporting"),
                    ),
            )

            service.deleteConnection("c1")

            val updated = settingsStore.load()
            assertNull(updated.defaultConnectionId)
            assertNull(updated.defaultSchema)
            assertEquals(mapOf("c2" to "reporting"), updated.lastSelectedSchemas)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun deleteConnectionPreservesOtherDefaultWhileRemovingDeletedSchemaHistory(): Unit =
        runBlocking {
            SecretsManager.useStoreForTest(DisabledMemoryStore())
            val dir = Files.createTempDirectory("safedb-service-delete-other")
            try {
                val configStore = ConfigStore.new(dir)
                val settingsStore = SettingsStore.new(dir)
                val service =
                    SafeDbServiceImpl(
                        configStore = configStore,
                        queryStore = QueryStore.new(dir),
                        settingsStore = settingsStore,
                    )
                service.createConnection(sampleConnection().copy(id = "c1", name = "First"), "pw1")
                service.createConnection(sampleConnection().copy(id = "c2", name = "Second"), "pw2")
                settingsStore.save(
                    Settings.default()
                        .copy(
                            defaultConnectionId = "c2",
                            defaultSchema = "reporting",
                            lastSelectedSchemas = mapOf("c1" to "public", "c2" to "reporting"),
                        ),
                )

                service.deleteConnection("c1")

                val updated = settingsStore.load()
                assertEquals("c2", updated.defaultConnectionId)
                assertEquals("reporting", updated.defaultSchema)
                assertEquals(mapOf("c2" to "reporting"), updated.lastSelectedSchemas)
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

    @Test
    fun createConnectionAcceptsEmptyPassword() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val service =
            SafeDbServiceImpl(
                configStore = ConfigStore.new(dir),
                queryStore = QueryStore.new(dir),
                settingsStore = SettingsStore.new(dir),
            )

        service.createConnection(sampleConnection(), "")

        assertEquals("", SecretsManager.passwordForDefinition(sampleConnection()).getOrThrow())
    }

    @Test
    fun createConnectionRollsBackProfileWhenPasswordSaveFails() = runBlocking {
        SecretsManager.useStoreForTest(FailingSaveStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = QueryStore.new(dir),
                settingsStore = SettingsStore.new(dir),
            )

        assertFailsWith<IllegalStateException> {
            service.createConnection(sampleConnection(), "secret")
        }

        assertEquals(null, configStore.get("c1"))
    }

    @Test
    fun updateConnectionRequiresPasswordWhenEndpointChanges() {
        runBlocking {
            SecretsManager.useStoreForTest(DisabledMemoryStore())
            val dir = Files.createTempDirectory("safedb-service-test")
            val configStore = ConfigStore.new(dir)
            val service =
                SafeDbServiceImpl(
                    configStore = configStore,
                    queryStore = QueryStore.new(dir),
                    settingsStore = SettingsStore.new(dir),
                )
            configStore.save(sampleConnection())
            SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()

            assertFailsWith<IllegalArgumentException> {
                service.updateConnection(
                    sampleConnection().copy(host = "db.example.com"),
                    password = null,
                )
            }
        }
    }

    @Test
    fun updateConnectionRequiresPasswordWhenDriverPropertiesChange() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = QueryStore.new(dir),
                settingsStore = SettingsStore.new(dir),
            )
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()

        assertFailsWith<IllegalArgumentException> {
            service.updateConnection(
                sampleConnection()
                    .copy(driverProperties = listOf(DriverProperty("currentSchema", "reporting"))),
                password = null,
            )
        }
        // JUnit discovers only void tests. assertFailsWith would otherwise be the return value.
        Unit
    }

    @Test
    fun testConnectionReusesStoredPasswordOnlyForMatchingFingerprint() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "stored-secret").getOrThrow()
        var connectedPassword: String? = null
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = QueryStore.new(dir),
                settingsStore = SettingsStore.new(dir),
                querySessionFactory = null,
                adapterFactory =
                    AdapterFactory { _, password ->
                        connectedPassword = password
                        FakeConnectedAdapter()
                    },
            )

        assertEquals("ok", service.testConnection(sampleConnection().copy(name = "Renamed"), null))
        assertEquals("stored-secret", connectedPassword)
        assertFailsWith<IllegalArgumentException> {
            service.testConnection(sampleConnection().copy(host = "other.example.com"), null)
        }
        // JUnit discovers only void tests. assertFailsWith would otherwise be the return value.
        Unit
    }

    @Test
    fun runQueryRecordsHistoryOnSuccess() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        val queryStore = QueryStore.new(dir)
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()

        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = queryStore,
                settingsStore = SettingsStore.new(dir),
                querySessionFactory =
                    QuerySessionFactory { _, _ ->
                        QuerySession(schema = sampleSchema(), runner = StubRunner())
                    },
            )

        val result = service.runQuery(QueryRunRequest("c1", sampleQuerySpec()))
        assertEquals(1, result.queryResult.rowCount)
        assertEquals(1, queryStore.listHistory().size)
        val history = queryStore.listHistory().single()
        assertEquals("Delete me", history.connectionName)
        assertEquals(QUERY_RISK_SCORE_VERSION, history.riskScoreVersion)
        assertEquals(history.riskStaticScore, history.riskFinalScore)
        assertEquals("Available", history.riskPlanStatus)
        assertEquals("Allowed", history.riskGateState)
        assertEquals(1.0, history.riskOptimizerCost)
        assertTrue(history.riskConfirmationCodes.isEmpty())
        assertNull(history.riskConfirmationAccepted)
        assertTrue("NoEffectiveRestriction" in history.riskSignalCodes)
    }

    @Test
    fun runQueryUsesTheStoredQueryTimeoutForPlanAndExecution() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        val queryStore = QueryStore.new(dir)
        val settingsStore = SettingsStore.new(dir)
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()
        settingsStore.save(Settings.default().copy(queryTimeoutSeconds = 30))
        val adapter = FakeConnectedAdapter()
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = queryStore,
                settingsStore = settingsStore,
                querySessionFactory = null,
                adapterFactory = AdapterFactory { _, _ -> adapter },
            )

        service.runQuery(QueryRunRequest("c1", sampleQuerySpec()))

        assertEquals(listOf(30_000), adapter.explainTimeouts)
        assertEquals(listOf(30_000), adapter.executeTimeouts)
    }

    @Test
    fun runQueryRecordsRequiredAndAcceptedPlanConfirmation() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        val queryStore = QueryStore.new(dir)
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()
        val runner = UnavailablePlanRunner()
        val spec = sampleQuerySpec()
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = queryStore,
                settingsStore = SettingsStore.new(dir),
                querySessionFactory =
                    QuerySessionFactory { _, _ -> QuerySession(sampleSchema(), runner) },
            )

        val failure =
            assertFailsWith<QueryFailureException> { service.runQuery(QueryRunRequest("c1", spec)) }
        val confirmationError = assertIs<QueryError.ConfirmationRequired>(failure.queryError)

        service.runQuery(QueryRunRequest("c1", spec, confirmationError.requirement.confirmation))

        val history = queryStore.listHistory()
        assertEquals(2, history.size)
        val required = history.single { it.error != null }
        val accepted = history.single { it.error == null }
        assertEquals("ConfirmationRequired", required.riskGateState)
        assertEquals(listOf("PlanUnavailable"), required.riskConfirmationCodes)
        assertEquals(false, required.riskConfirmationAccepted)
        assertEquals("Allowed", accepted.riskGateState)
        assertEquals(listOf("PlanUnavailable"), accepted.riskConfirmationCodes)
        assertEquals(true, accepted.riskConfirmationAccepted)
        assertEquals(1, runner.executeCalls)
    }

    @Test
    fun assessQueryReportsAssessmentWithoutRecordingHistory() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        val queryStore = QueryStore.new(dir)
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = queryStore,
                settingsStore = SettingsStore.new(dir),
                querySessionFactory =
                    QuerySessionFactory { _, _ -> QuerySession(sampleSchema(), StubRunner()) },
            )

        val spec = sampleQuerySpec().copy(filters = FilterGroup(id = "root"))
        val result: QueryAssessmentResult = service.assessQuery(QueryRunRequest("c1", spec))

        assertEquals(spec, result.normalizedSpec)
        assertEquals(listOf(ResultColumn("t0__id", "int")), result.columns)
        assertEquals(0, result.parameterCount)
        assertTrue(result.compiledSql.startsWith("SELECT "))
        assertEquals(RiskGateState.Allowed, result.riskEvaluation.decision.state)
        assertTrue(queryStore.listHistory().isEmpty())
    }

    @Test
    fun assessQueryThrowsOnValidationFailureWithoutHistory() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        val queryStore = QueryStore.new(dir)
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = queryStore,
                settingsStore = SettingsStore.new(dir),
                querySessionFactory =
                    QuerySessionFactory { _, _ -> QuerySession(sampleSchema(), StubRunner()) },
            )

        val failure =
            assertFailsWith<QueryFailureException> {
                service.assessQuery(
                    QueryRunRequest(
                        "c1",
                        sampleQuerySpec()
                            .copy(tables = listOf(TableRef("safedb_test", "missing", "t0"))),
                    ),
                )
            }

        assertIs<QueryError.Validation>(failure.queryError)
        assertTrue(queryStore.listHistory().isEmpty())
    }

    @Test
    fun cancelledAdapterExecutionPropagatesClosesSessionAndWritesNoHistory() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        val queryStore = QueryStore.new(dir)
        val adapter = FakeConnectedAdapter(executionFailure = CancellationException("cancelled"))
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = queryStore,
                settingsStore = SettingsStore.new(dir),
                querySessionFactory = null,
                adapterFactory = AdapterFactory { _, _ -> adapter },
            )

        assertFailsWith<CancellationException> {
            service.runQuery(QueryRunRequest("c1", sampleQuerySpec()))
        }

        assertEquals(1, adapter.closeCount)
        assertTrue(queryStore.listHistory().isEmpty())
    }

    @Test
    fun testConnectionAlwaysClosesAdapter() = runBlocking {
        val dir = Files.createTempDirectory("safedb-service-test")
        val adapter = FakeConnectedAdapter()
        val service =
            SafeDbServiceImpl(
                configStore = ConfigStore.new(dir),
                queryStore = QueryStore.new(dir),
                settingsStore = SettingsStore.new(dir),
                querySessionFactory = null,
                adapterFactory = AdapterFactory { _, _ -> adapter },
            )

        assertEquals("ok", service.testConnection(sampleConnection(), "secret"))
        assertEquals(1, adapter.closeCount)

        adapter.testFailure = IllegalStateException("probe failed")
        assertFailsWith<IllegalStateException> {
            service.testConnection(sampleConnection(), "secret")
        }
        assertEquals(2, adapter.closeCount)
    }

    @Test
    fun schemaIntrospectionFailureClosesAdapter() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()
        val adapter =
            FakeConnectedAdapter(introspectionFailure = IllegalStateException("metadata failed"))
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = QueryStore.new(dir),
                settingsStore = SettingsStore.new(dir),
                querySessionFactory = null,
                adapterFactory = AdapterFactory { _, _ -> adapter },
            )

        assertFailsWith<IllegalStateException> { service.getSchema("c1") }
        assertEquals(1, adapter.closeCount)
    }

    @Test
    fun getSchemaAndRunQueryAlwaysIntrospectFreshSchema() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()
        val adapter = FakeConnectedAdapter()
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = QueryStore.new(dir),
                settingsStore = SettingsStore.new(dir),
                querySessionFactory = null,
                adapterFactory = AdapterFactory { _, _ -> adapter },
            )

        service.getSchema("c1")
        service.runQuery(QueryRunRequest("c1", sampleQuerySpec()))
        service.getSchema("c1")

        assertEquals(3, adapter.introspectionCount)
        assertEquals(3, adapter.closeCount)
    }

    @Test
    fun runQueryIntrospectsFreshSchemaAfterGetSchema() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()
        val adapter = FakeConnectedAdapter(schema = sampleSchema(TableSizeClass.Small))
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = QueryStore.new(dir),
                settingsStore = SettingsStore.new(dir),
                querySessionFactory = null,
                adapterFactory = AdapterFactory { _, _ -> adapter },
            )

        service.getSchema("c1")
        adapter.schema = sampleSchema(TableSizeClass.Large)
        adapter.explainResult =
            ExplainResult.Available(
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            PlanRelationAccess(
                                schema = "safedb_test",
                                table = "customers",
                                alias = "t0",
                                method = PlanAccessMethod.TableScan,
                                estimatedRows = 150_000,
                            ),
                        ),
                    rawOptimizerCost = 1.0,
                ),
            )

        val result = service.runQuery(QueryRunRequest("c1", sampleQuerySpec()))

        assertEquals(QueryRiskSeverity.Elevated, result.riskEvaluation.finalAssessment?.severity)
        assertEquals(RiskGateState.Allowed, result.riskEvaluation.decision.state)
        assertEquals(2, adapter.introspectionCount)
        assertEquals(1, adapter.executeCount)
    }

    @Test
    fun runQueryIntrospectionFailureClosesAdapter() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()
        val adapter =
            FakeConnectedAdapter(introspectionFailure = IllegalStateException("metadata failed"))
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = QueryStore.new(dir),
                settingsStore = SettingsStore.new(dir),
                querySessionFactory = null,
                adapterFactory = AdapterFactory { _, _ -> adapter },
            )

        val failure =
            assertFailsWith<IllegalStateException> {
                service.runQuery(QueryRunRequest("c1", sampleQuerySpec()))
            }

        assertEquals("metadata failed", failure.message)
        assertEquals(1, adapter.introspectionCount)
        assertEquals(1, adapter.closeCount)
    }

    @Test
    fun runQueryRecordsFailureAndClosesSession() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        val queryStore = QueryStore.new(dir)
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()
        var closeCount = 0
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = queryStore,
                settingsStore = SettingsStore.new(dir),
                querySessionFactory =
                    QuerySessionFactory { _, _ ->
                        QuerySession(
                            schema = sampleSchema(),
                            runner = FailingRunner(),
                            onClose = { closeCount += 1 },
                        )
                    },
            )

        val failure =
            assertFailsWith<QueryFailureException> {
                service.runQuery(QueryRunRequest("c1", sampleQuerySpec()))
            }

        assertTrue(failure.message?.contains("execution failed") == true)
        assertEquals(1, closeCount)
        val history = queryStore.listHistory().single()
        assertTrue(assertNotNull(history.error).contains("execution failed"))
        assertEquals(QUERY_RISK_SCORE_VERSION, history.riskScoreVersion)
        assertEquals("Allowed", history.riskGateState)
    }

    @Test
    fun runQuerySkipsHistoryWhenRecordingIsDisabledAfterExecution() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        val queryStore = QueryStore.new(dir)
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()
        var record = true
        val stub = StubRunner()
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = queryStore,
                settingsStore = SettingsStore.new(dir),
                querySessionFactory =
                    QuerySessionFactory { _, _ ->
                        QuerySession(
                            schema = sampleSchema(),
                            runner =
                                object : QueryRunner by stub {
                                    override suspend fun executeQuery(
                                        compiled: CompiledQuery,
                                        timeoutMs: Int,
                                    ): Outcome<QueryResult> {
                                        record = false
                                        return stub.executeQuery(compiled, timeoutMs)
                                    }
                                },
                        )
                    },
            )

        val result =
            service.runQuery(
                QueryRunRequest(
                    "c1",
                    sampleQuerySpec(),
                    historyRecording = QueryHistoryRecording { record },
                ),
            )

        assertEquals(1, result.queryResult.rowCount)
        assertTrue(queryStore.listHistory().isEmpty())
    }

    @Test
    fun runQuerySkipsFailureHistoryWhenRecordingIsDisabled() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        val queryStore = QueryStore.new(dir)
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = queryStore,
                settingsStore = SettingsStore.new(dir),
                querySessionFactory =
                    QuerySessionFactory { _, _ ->
                        QuerySession(schema = sampleSchema(), runner = FailingRunner())
                    },
            )

        assertFailsWith<QueryFailureException> {
            service.runQuery(
                QueryRunRequest(
                    "c1",
                    sampleQuerySpec(),
                    historyRecording = QueryHistoryRecording { false },
                ),
            )
        }

        assertTrue(queryStore.listHistory().isEmpty())
    }

    @Test
    fun createConnectionRejectsUnsupportedVersionWithoutWriting() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = QueryStore.new(dir),
                settingsStore = SettingsStore.new(dir),
            )
        val def = sampleConnection().copy(version = CURRENT_CONNECTION_VERSION + 1)

        val failure =
            assertFailsWith<IllegalArgumentException> { service.createConnection(def, "secret") }

        assertTrue(failure.message?.contains("Unsupported connection version") == true)
        assertTrue(configStore.list().isEmpty())
        assertTrue(Files.notExists(dir.resolve("connections.json")))
        assertTrue(SecretsManager.passwordForDefinition(def).isFailure)
    }

    @Test
    fun createConnectionQuarantinesUnsupportedFileThenRetrySucceeds() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val path = dir.resolve("connections.json")
        Files.writeString(
            path,
            """
            [
              {
                "version": ${CURRENT_CONNECTION_VERSION + 1},
                "id": "legacy",
                "name": "Legacy",
                "dialect": "Postgres",
                "host": "localhost",
                "port": 5432,
                "database": "demo",
                "username": "readonly",
                "transport_security": { "mode": "Disabled" }
              }
            ]
            """
                .trimIndent(),
        )
        val service =
            SafeDbServiceImpl(
                configStore = ConfigStore.new(dir),
                queryStore = QueryStore.new(dir),
                settingsStore = SettingsStore.new(dir),
            )

        val failure =
            assertFailsWith<IllegalStateException> {
                service.createConnection(sampleConnection(), "secret")
            }

        assertTrue(failure.message?.contains("used an unsupported schema") == true)
        assertFalse(Files.exists(path))
        assertEquals(
            1L,
            Files.list(dir).use { files ->
                files
                    .filter { it.fileName.toString().startsWith("connections.unsupported-") }
                    .count()
            },
        )
        assertTrue(SecretsManager.passwordForDefinition(sampleConnection()).isFailure)

        val created = service.createConnection(sampleConnection(), "secret")
        assertEquals("c1", created.id)
        assertTrue(SecretsManager.passwordForDefinition(sampleConnection()).isSuccess)
    }

    @Test
    fun runQueryWithUnsupportedSpecDoesNotRecordOrEvictHistory() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        val queryStore = QueryStore.new(dir, maxHistory = 1)
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()
        queryStore.addHistory(
            HistoryEntry(
                id = "valid",
                connectionId = "c1",
                connectionName = "Delete me",
                spec = sampleQuerySpec(),
                rowCount = 1,
                warnings = emptyList(),
                timestamp = "1",
            ),
        )
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = queryStore,
                settingsStore = SettingsStore.new(dir),
                querySessionFactory =
                    QuerySessionFactory { _, _ ->
                        QuerySession(
                            schema = sampleSchema(),
                            runner = FailingRunner(),
                            onClose = {},
                        )
                    },
            )

        val failure =
            assertFailsWith<QueryFailureException> {
                service.runQuery(
                    QueryRunRequest(
                        "c1",
                        sampleQuerySpec().copy(schemaVersion = CURRENT_SCHEMA_VERSION + 1),
                    ),
                )
            }

        assertTrue(failure.message?.contains("unsupported") == true)
        assertEquals(listOf("valid"), queryStore.listHistory().map { it.id })
    }

    @Test
    fun runQueryWithSchemaIntrospectsOnceAndRecordsHistory() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        val queryStore = QueryStore.new(dir)
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()
        val adapter = FakeConnectedAdapter()
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = queryStore,
                settingsStore = SettingsStore.new(dir),
                querySessionFactory = null,
                adapterFactory = AdapterFactory { _, _ -> adapter },
            )

        val expectedSpec = sampleQuerySpec()
        var resolvedSchemaTables = 0
        val resolved =
            service.runQueryWithSchema("c1") { def, schema, _ ->
                assertEquals("c1", def.id)
                resolvedSchemaTables = schema.tables.size
                expectedSpec
            }

        assertEquals(1, resolvedSchemaTables)
        assertEquals("c1", resolved.connection.id)
        assertEquals(expectedSpec, resolved.spec)
        assertEquals(RiskGateState.Allowed, resolved.result.riskEvaluation.decision.state)
        assertEquals(1, adapter.introspectionCount)
        assertEquals(1, adapter.executeCount)
        assertEquals(1, adapter.closeCount)
        assertEquals(1, queryStore.listHistory().size)
    }

    @Test
    fun assessQueryWithSchemaIntrospectsOnceWithoutRecordingHistory() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        val queryStore = QueryStore.new(dir)
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()
        val adapter = FakeConnectedAdapter()
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = queryStore,
                settingsStore = SettingsStore.new(dir),
                querySessionFactory = null,
                adapterFactory = AdapterFactory { _, _ -> adapter },
            )

        val expectedSpec = sampleQuerySpec()
        val resolved = service.assessQueryWithSchema("c1") { _, _, _ -> expectedSpec }

        assertEquals("c1", resolved.connection.id)
        assertEquals(expectedSpec, resolved.spec)
        assertTrue(resolved.assessment.compiledSql.startsWith("SELECT "))
        assertEquals(1, adapter.introspectionCount)
        assertEquals(0, adapter.executeCount)
        assertEquals(1, adapter.closeCount)
        assertTrue(queryStore.listHistory().isEmpty())
    }

    @Test
    fun runQueryWithSchemaResolveFailureClosesAdapterWithoutHistory() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-test")
        val configStore = ConfigStore.new(dir)
        val queryStore = QueryStore.new(dir)
        configStore.save(sampleConnection())
        SecretsManager.savePasswordForDefinition(sampleConnection(), "secret").getOrThrow()
        val adapter = FakeConnectedAdapter()
        val service =
            SafeDbServiceImpl(
                configStore = configStore,
                queryStore = queryStore,
                settingsStore = SettingsStore.new(dir),
                querySessionFactory = null,
                adapterFactory = AdapterFactory { _, _ -> adapter },
            )

        val failure =
            assertFailsWith<IllegalStateException> {
                service.runQueryWithSchema("c1") { _, _, _ ->
                    throw IllegalStateException("parse failed")
                }
            }

        assertEquals("parse failed", failure.message)
        assertEquals(1, adapter.introspectionCount)
        assertEquals(0, adapter.executeCount)
        assertEquals(1, adapter.closeCount)
        assertTrue(queryStore.listHistory().isEmpty())
    }

    @Test
    fun rejectsMissingConnectionOnNullPasswordTestOrUpdateAndGuardsNullRecipeStore() = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-edge")
        try {
            val service =
                SafeDbServiceImpl(
                    configStore = ConfigStore.new(dir),
                    queryStore = QueryStore.new(dir),
                    settingsStore = SettingsStore.new(dir),
                    recipeStore = null,
                    querySessionFactory = null,
                )

            val missingPasswordFailure =
                assertFailsWith<IllegalArgumentException> {
                    service.testConnection(sampleConnection().copy(id = "missing"), password = null)
                }
            assertEquals(
                "A password is required for a new connection",
                missingPasswordFailure.message,
            )
            assertFailsWith<ConnectionNotFoundException> {
                service.updateConnection(sampleConnection().copy(id = "missing"), password = null)
            }
            assertEquals(emptyList(), service.listExploreRecipes())
            assertFailsWith<IllegalStateException> { service.deleteExploreRecipe("r1") }
            Unit
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun createConnectionRejectsCaseInsensitiveAndTrimmedDuplicateNames(): Unit = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-dup-name")
        try {
            val configStore = ConfigStore.new(dir)
            val service =
                SafeDbServiceImpl(
                    configStore = configStore,
                    queryStore = QueryStore.new(dir),
                    settingsStore = SettingsStore.new(dir),
                )
            service.createConnection(sampleConnection().copy(id = "c1", name = "Primary DB"), "pw1")

            val caseCollision =
                assertFailsWith<IllegalArgumentException> {
                    service.createConnection(
                        sampleConnection().copy(id = "c2", name = "primary db"),
                        "pw2",
                    )
                }
            assertEquals("A connection named 'primary db' already exists", caseCollision.message)
            assertNull(configStore.get("c2"))

            val trimmedCollision =
                assertFailsWith<IllegalArgumentException> {
                    service.createConnection(
                        sampleConnection().copy(id = "c3", name = "  PRIMARY DB  "),
                        "pw3",
                    )
                }
            assertEquals("A connection named 'PRIMARY DB' already exists", trimmedCollision.message)
            assertNull(configStore.get("c3"))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun updateConnectionAllowsSameIdNameAndRejectsCollisionWithOtherConnection(): Unit =
        runBlocking {
            SecretsManager.useStoreForTest(DisabledMemoryStore())
            val dir = Files.createTempDirectory("safedb-service-update-dup-name")
            try {
                val configStore = ConfigStore.new(dir)
                val service =
                    SafeDbServiceImpl(
                        configStore = configStore,
                        queryStore = QueryStore.new(dir),
                        settingsStore = SettingsStore.new(dir),
                    )
                val first = sampleConnection().copy(id = "c1", name = "Primary DB")
                val second = sampleConnection().copy(id = "c2", name = "Analytics DB")
                service.createConnection(first, "pw1")
                service.createConnection(second, "pw2")

                service.updateConnection(first.copy(name = "primary db"), password = null)
                assertEquals("primary db", configStore.get("c1")?.name)

                val collision =
                    assertFailsWith<IllegalArgumentException> {
                        service.updateConnection(
                            second.copy(name = "  PRIMARY DB  "),
                            password = null,
                        )
                    }
                assertEquals("A connection named 'PRIMARY DB' already exists", collision.message)
                assertEquals("Analytics DB", configStore.get("c2")?.name)
            } finally {
                dir.toFile().deleteRecursively()
            }
        }

    @Test
    fun legacySavedConnectionWithBlockedSettingFailsWithInvalidConnectionExceptionAcrossServiceOperations():
        Unit = runBlocking {
        SecretsManager.useStoreForTest(DisabledMemoryStore())
        val dir = Files.createTempDirectory("safedb-service-legacy-invalid")
        try {
            val configStore = ConfigStore.new(dir)
            val older =
                ConnectionDef(
                    id = "legacy-pg",
                    name = "Legacy Postgres",
                    dialect = Dialect.Postgres,
                    host = "localhost",
                    port = 5432,
                    database = "app",
                    username = "readonly",
                    transportSecurity = TransportSecurity(mode = TransportSecurityMode.Disabled),
                    driverProperties = listOf(DriverProperty("loggerLevel", "TRACE")),
                )
            val expectedMessage =
                assertFailsWith<InvalidConnectionException> { older.validate().getOrThrow() }
                    .message!!
            configStore.save(older)

            var adapterConnectCalls = 0
            var sessionOpenCalls = 0
            val service =
                SafeDbServiceImpl(
                    configStore = configStore,
                    queryStore = QueryStore.new(dir),
                    settingsStore = SettingsStore.new(dir),
                    querySessionFactory =
                        QuerySessionFactory { _, _ ->
                            sessionOpenCalls++
                            error("querySessionFactory should not be called for invalid connection")
                        },
                    adapterFactory =
                        AdapterFactory { _, _ ->
                            adapterConnectCalls++
                            error("adapterFactory should not be called for invalid connection")
                        },
                )

            // Fails with InvalidConnectionException even before checking SecretsManager.
            assertEquals(
                expectedMessage,
                assertFailsWith<InvalidConnectionException> { service.getSchema(older.id) }.message,
            )

            // Still fails with InvalidConnectionException when a valid bound password is stored.
            SecretsManager.savePasswordForDefinition(older, "secret").getOrThrow()
            assertEquals(
                expectedMessage,
                assertFailsWith<InvalidConnectionException> { service.testConnection(older, null) }
                    .message,
            )
            assertEquals(
                expectedMessage,
                assertFailsWith<InvalidConnectionException> { service.getSchema(older.id) }.message,
            )
            assertEquals(
                expectedMessage,
                assertFailsWith<InvalidConnectionException> {
                        service.runQuery(QueryRunRequest(older.id, sampleQuerySpec()))
                    }
                    .message,
            )
            assertEquals(
                expectedMessage,
                assertFailsWith<InvalidConnectionException> {
                        service.runQueryWithSchema(older.id) { _, _, _ -> sampleQuerySpec() }
                    }
                    .message,
            )
            assertEquals(
                expectedMessage,
                assertFailsWith<InvalidConnectionException> {
                        service.assessQuery(QueryRunRequest(older.id, sampleQuerySpec()))
                    }
                    .message,
            )
            assertEquals(
                expectedMessage,
                assertFailsWith<InvalidConnectionException> {
                        service.assessQueryWithSchema(older.id) { _, _, _ -> sampleQuerySpec() }
                    }
                    .message,
            )
            assertEquals(0, adapterConnectCalls)
            assertEquals(0, sessionOpenCalls)

            // Listing and deleting older connections remain operational.
            assertEquals(listOf(older), service.listConnections())
            service.deleteConnection(older.id)
            assertTrue(service.listConnections().isEmpty())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}

private fun sampleQuerySpec() =
    QuerySpec(
        tables = listOf(TableRef(schema = "safedb_test", name = "customers", alias = "t0")),
        columns = listOf(ColumnSel("t0", "id")),
        joins = emptyList(),
        filters = FilterGroup.empty(),
        limit = 10,
        schemaVersion = CURRENT_SCHEMA_VERSION,
    )

private fun sampleSchema(sizeClass: TableSizeClass = TableSizeClass.Unknown) =
    Schema(
        tables =
            listOf(
                TableInfo(
                    schema = "safedb_test",
                    name = "customers",
                    columns =
                        listOf(
                            ColumnInfo(
                                name = "id",
                                dataType = "int",
                                nullable = false,
                                isIndexed = true,
                                joinEligible = true,
                                category = ColumnCategory.Integer,
                            ),
                        ),
                    indexes =
                        listOf(
                            IndexInfo(
                                name = "customers_pkey",
                                columns = listOf("id"),
                                supportsEquality = true,
                                isUnique = true,
                                isPrimary = true,
                            ),
                        ),
                    tableSize =
                        TableSizeEstimate(
                            sizeClass = sizeClass,
                            coverage = MetadataCoverage.complete(),
                            confidence = EvidenceConfidence.High,
                        ),
                ),
            ),
    )

private class StubRunner : QueryRunner {
    val timeouts = mutableListOf<Int>()

    override suspend fun explain(compiled: CompiledQuery, timeoutMs: Int): ExplainResult =
        availablePlan()

    override suspend fun executeQuery(
        compiled: CompiledQuery,
        timeoutMs: Int,
    ): Outcome<QueryResult> {
        timeouts += timeoutMs
        return Outcome.ok(
            QueryResult(
                columns = listOf(ResultColumn("id", "int")),
                rows = listOf(listOf(ResultCell.integer(1))),
                rowCount = 1,
                truncated = false,
                warnings = emptyList(),
            ),
        )
    }
}

private class FailingRunner : QueryRunner {
    override suspend fun explain(compiled: CompiledQuery, timeoutMs: Int): ExplainResult =
        availablePlan()

    override suspend fun executeQuery(
        compiled: CompiledQuery,
        timeoutMs: Int,
    ): Outcome<QueryResult> = Outcome.err("execution failed")
}

private class UnavailablePlanRunner : QueryRunner {
    var executeCalls = 0

    override suspend fun explain(compiled: CompiledQuery, timeoutMs: Int): ExplainResult =
        ExplainResult.Unavailable(PlanUnavailableReason.PermissionDenied, "planner denied")

    override suspend fun executeQuery(
        compiled: CompiledQuery,
        timeoutMs: Int,
    ): Outcome<QueryResult> {
        executeCalls += 1
        return Outcome.ok(QueryResult(emptyList(), emptyList(), 0, false, emptyList()))
    }
}

private class FakeConnectedAdapter(
    private val introspectionFailure: Throwable? = null,
    private val executionFailure: Throwable? = null,
    var schema: Schema = sampleSchema(),
    var explainResult: ExplainResult = availablePlan(),
) : ConnectedAdapter {
    var closeCount = 0
    var introspectionCount = 0
    var executeCount = 0
    var testFailure: Throwable? = null
    val explainTimeouts = mutableListOf<Int>()
    val executeTimeouts = mutableListOf<Int>()

    override suspend fun test(): String {
        testFailure?.let { throw it }
        return "ok"
    }

    override suspend fun introspect(): Schema {
        introspectionCount += 1
        introspectionFailure?.let { throw it }
        return schema
    }

    override suspend fun explain(compiled: CompiledQuery, timeoutMs: Int): ExplainResult {
        explainTimeouts += timeoutMs
        return explainResult
    }

    override suspend fun executeQuery(compiled: CompiledQuery, timeoutMs: Int): QueryResult {
        executeCount += 1
        executeTimeouts += timeoutMs
        executionFailure?.let { throw it }
        return QueryResult(emptyList(), emptyList(), 0, false, emptyList())
    }

    override fun close() {
        closeCount += 1
    }
}

private fun availablePlan(): ExplainResult =
    ExplainResult.Available(NormalizedQueryPlan(rawOptimizerCost = 1.0))

private fun sampleConnection() =
    ConnectionDef(
        id = "c1",
        name = "Delete me",
        dialect = Dialect.MySql,
        host = "localhost",
        port = 3306,
        database = "safedb_test",
        username = "testuser",
        transportSecurity = TransportSecurity(),
    )

private class FailingDeleteStore : CredentialStore {
    override fun setPassword(service: String, account: String, password: String) = Unit

    override fun getPassword(service: String, account: String): String? = null

    override fun deletePassword(service: String, account: String) {
        throw IllegalStateException()
    }

    override fun vendor(): String = "failing-delete"
}

private class FailingSaveStore : CredentialStore {
    override fun setPassword(service: String, account: String, password: String) {
        throw IllegalStateException("save failed")
    }

    override fun getPassword(service: String, account: String): String? = null

    override fun deletePassword(service: String, account: String) = Unit

    override fun vendor(): String = "failing-save"
}

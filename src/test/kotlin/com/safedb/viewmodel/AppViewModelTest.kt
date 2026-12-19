package com.safedb.viewmodel

import com.safedb.SchemaSelectionIntent
import com.safedb.SchemaSelectionSource
import com.safedb.explore.ExploreConfig
import com.safedb.explore.ExploreMode
import com.safedb.explore.ExploreRecipe
import com.safedb.explore.exploreSpecHash
import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.QueryResult
import com.safedb.model.QueryRiskGate
import com.safedb.model.ResultCell
import com.safedb.model.ResultColumn
import com.safedb.model.SavedQuery
import com.safedb.model.Schema
import com.safedb.model.TableInfo
import com.safedb.model.TableRef
import com.safedb.service.ConnectionNotFoundException
import com.safedb.service.FakeSafeDbServiceSupport
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun restoreQueryForConnectionLoadsSchemaAndHydratesSpec() =
        runTest(dispatcher) {
            val service = FakeSafeDbService()
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            advanceUntilIdle()

            var completed: Boolean? = null
            viewModel.restoreQueryForConnection("c1", sampleSpec()) { completed = it }
            advanceUntilIdle()

            assertEquals(true, completed)
            assertEquals("c1", viewModel.schema.loadedConnectionId)
            assertEquals(1, viewModel.query.tableCount)
            assertEquals("users", viewModel.query.spec.tables.single().name)
            assertEquals(25, viewModel.query.limit)
            assertNull(viewModel.query.hydrationWarning)
            assertEquals("public", viewModel.schema.selectedSchema)
            assertEquals(0, service.settingsSaveCount)
        }

    @Test
    fun restoreCrossSchemaQuerySelectsFirstSchemaAndHydratesAllTables() =
        runTest(dispatcher) {
            val service =
                FakeSafeDbService(
                    schemaTables =
                        listOf(
                            sampleTable(),
                            TableInfo("reporting", "orders", emptyList(), emptyList()),
                        ),
                )
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            advanceUntilIdle()
            val spec =
                sampleSpec()
                    .copy(
                        tables =
                            listOf(
                                TableRef("reporting", "orders", "t0"),
                                TableRef("public", "users", "t1"),
                            ),
                    )

            viewModel.restoreQueryForConnection("c1", spec)
            advanceUntilIdle()

            assertEquals("reporting", viewModel.schema.selectedSchema)
            assertEquals(listOf("orders", "users"), viewModel.query.spec.tables.map { it.name })
            assertEquals(0, service.settingsSaveCount)
        }

    @Test
    fun lockCredentialsDelegatesThroughService() =
        runTest(dispatcher) {
            val service = FakeSafeDbService()
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            advanceUntilIdle()

            viewModel.lockCredentials()
            advanceUntilIdle()

            assertTrue(service.locked)
        }

    @Test
    fun openExploreCreatesSessionAndCloseClearsIt() =
        runTest(dispatcher) {
            val service = FakeSafeDbService()
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            advanceUntilIdle()
            val connection =
                ConnectionDef(
                    id = "c1",
                    name = "Local",
                    dialect = Dialect.MySql,
                    host = "localhost",
                    port = 3306,
                    database = "safedb",
                    username = "root",
                )
            val result =
                QueryResult(
                    columns = listOf(ResultColumn("t0__status", "varchar")),
                    rows = listOf(listOf(ResultCell.text("pending"))),
                    rowCount = 1,
                    truncated = false,
                    warnings = emptyList(),
                )

            viewModel.openExplore(
                connection,
                BuilderQuerySample(connection.id, sampleSpec(), result),
            )

            val explore = assertNotNull(viewModel.explore.value)
            assertEquals("Local", explore.session.connectionLabel)
            assertTrue(explore.isLoading(ExploreMode.Pivot))
            advanceUntilIdle()
            assertFalse(explore.isLoading(ExploreMode.Pivot))
            viewModel.closeExplore()
            assertNull(viewModel.explore.value)
        }

    @Test
    fun openExploreRecordsTheOriginScreen() =
        runTest(dispatcher) {
            val viewModel = AppViewModel(FakeSafeDbService(), dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                val connection = testConnection()
                val result =
                    QueryResult(
                        columns = listOf(ResultColumn("t0__status", "varchar")),
                        rows = listOf(listOf(ResultCell.text("pending"))),
                        rowCount = 1,
                        truncated = false,
                        warnings = emptyList(),
                    )

                val sample = BuilderQuerySample(connection.id, sampleSpec(), result)
                viewModel.openExplore(connection, sample)
                assertEquals(ExploreOrigin.Builder, viewModel.exploreOrigin.value)

                viewModel.openExplore(connection, sample, ExploreOrigin.Sql)
                assertEquals(ExploreOrigin.Sql, viewModel.exploreOrigin.value)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun refreshExploreSampleReplacesSessionSampleAndSpecHash() =
        runTest(dispatcher) {
            val service = FakeSafeDbService()
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            advanceUntilIdle()
            val connection =
                ConnectionDef(
                    id = "c1",
                    name = "Local",
                    dialect = Dialect.MySql,
                    host = "localhost",
                    port = 3306,
                    database = "safedb",
                    username = "root",
                )
            val sampleA =
                QueryResult(
                    columns = listOf(ResultColumn("t0__status", "varchar")),
                    rows = listOf(listOf(ResultCell.text("pending"))),
                    rowCount = 1,
                    truncated = false,
                    warnings = emptyList(),
                )
            val sampleB =
                QueryResult(
                    columns = listOf(ResultColumn("t0__status", "varchar")),
                    rows =
                        listOf(
                            listOf(ResultCell.text("pending")),
                            listOf(ResultCell.text("shipped")),
                        ),
                    rowCount = 2,
                    truncated = false,
                    warnings = emptyList(),
                )
            val specA = sampleSpec()
            val specB = sampleSpec().copy(limit = 50)

            viewModel.openExplore(connection, BuilderQuerySample(connection.id, specA, sampleA))
            viewModel.refreshExploreSample(
                connection,
                BuilderQuerySample(connection.id, specB, sampleB),
            )

            val session = viewModel.explore.value?.session
            assertEquals(2, session?.sample?.rowCount)
            assertEquals(sampleB.rows, session?.sample?.rows)
            assertEquals(exploreSpecHash(specB), session?.baseSpecHash)
            assertEquals(50, session?.builderLimit)

            val other = connection.copy(id = "c2", name = "Other")
            viewModel.refreshExploreSample(other, BuilderQuerySample(other.id, specA, sampleA))
            assertEquals("c1", viewModel.explore.value?.session?.connectionId)
            assertEquals("Local", viewModel.explore.value?.session?.connectionLabel)
            assertEquals(sampleB.rows, viewModel.explore.value?.session?.sample?.rows)
        }

    @Test
    fun appLoadingWaitsForSettingsAndConnectionsBeforeBecomingReady() =
        runTest(dispatcher) {
            val settingsGate = CompletableDeferred<Unit>()
            val connectionsGate = CompletableDeferred<Unit>()
            val viewModel =
                AppViewModel(
                    FakeSafeDbService(
                        settingsLoadGate = settingsGate,
                        connectionsLoadGate = connectionsGate,
                    ),
                    dispatcher,
                    dispatcher,
                )
            runCurrent()

            assertTrue(viewModel.initialLoading.value)

            settingsGate.complete(Unit)
            runCurrent()

            assertTrue(viewModel.initialLoading.value)

            connectionsGate.complete(Unit)
            advanceUntilIdle()

            assertFalse(viewModel.initialLoading.value)
        }

    @Test
    fun queryBackedRecipeRestoresRunsAndOpensMatchingExploreSession() =
        runTest(dispatcher) {
            val service = FakeSafeDbService()
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                val connection = testConnection()
                val recipe =
                    ExploreRecipe(
                        id = "r1",
                        name = "Users pivot",
                        createdAt = "1",
                        updatedAt = "1",
                        defaultMode = ExploreMode.Pivot,
                        pivot = ExploreConfig(),
                        querySpec = sampleSpec(),
                    )

                viewModel.runRecipe(connection, recipe)
                advanceUntilIdle()

                val pending = viewModel.pendingRecipeRun.value
                assertEquals("r1", pending?.recipe?.id)
                assertNull(viewModel.recipeApplyNotice.value)
                assertNotNull(viewModel.query.currentSample(connection.id))
                viewModel.onQuerySettled(connection.id, listOf(connection))

                assertNull(viewModel.pendingRecipeRun.value)
                assertEquals("r1", viewModel.explore.value?.appliedRecipeId)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun queryBackedRecipeRemainsPendingAcrossConfirmation() =
        runTest(dispatcher) {
            val service = FakeSafeDbService(confirmationRequired = true)
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                viewModel.query.onQueryRiskGateChanged(QueryRiskGate.Standard)
                val connection = testConnection()
                val recipe =
                    ExploreRecipe(
                        id = "r-confirm",
                        name = "Confirmed users",
                        createdAt = "1",
                        updatedAt = "1",
                        defaultMode = ExploreMode.Pivot,
                        pivot = ExploreConfig(),
                        querySpec = sampleSpec(),
                    )

                viewModel.runRecipe(connection, recipe)
                advanceUntilIdle()

                assertNotNull(viewModel.query.pendingConfirmation)
                assertEquals("r-confirm", viewModel.pendingRecipeRun.value?.recipe?.id)

                viewModel.query.onQueryRiskGateChanged(QueryRiskGate.Flexible)
                assertNotNull(viewModel.query.pendingConfirmation)
                assertEquals("r-confirm", viewModel.pendingRecipeRun.value?.recipe?.id)
                viewModel.query.onQueryRiskGateChanged(QueryRiskGate.Standard)

                viewModel.query.confirmPendingExecution("c1")
                advanceUntilIdle()

                assertEquals("r-confirm", viewModel.pendingRecipeRun.value?.recipe?.id)
                assertNotNull(viewModel.query.currentSample(connection.id))
                viewModel.onQuerySettled(connection.id, listOf(connection))
                assertNull(viewModel.pendingRecipeRun.value)
                assertEquals("r-confirm", viewModel.explore.value?.appliedRecipeId)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun queryBackedRecipeRiskBlockTerminatesPendingRun() =
        runTest(dispatcher) {
            val service = FakeSafeDbService(riskGateFirstRun = true)
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            advanceUntilIdle()
            val connection = testConnection()
            val recipe =
                ExploreRecipe(
                    id = "r5",
                    name = "Risk blocked",
                    createdAt = "1",
                    updatedAt = "1",
                    defaultMode = ExploreMode.Pivot,
                    pivot = ExploreConfig(),
                    querySpec = sampleSpec(),
                )

            viewModel.runRecipe(connection, recipe)
            advanceUntilIdle()

            assertTrue(viewModel.query.pendingRiskGate)
            assertNull(viewModel.pendingRecipeRun.value)
            assertNotNull(viewModel.query.error)
            assertNull(viewModel.explore.value)
            assertEquals(listOf("h1"), viewModel.history.entries.value.map { it.id })
            assertNotNull(viewModel.history.entries.value.single().error)

            viewModel.query.onActiveConnectionChanged("c2")

            assertFalse(viewModel.query.pendingRiskGate)
            assertNull(viewModel.query.error)
            assertNull(viewModel.query.riskEvaluation)
            assertTrue(viewModel.query.canRun)
        }

    @Test
    fun queryBackedRecipeIsCancelledWhenTheBuilderQueryNoLongerMatchesTheRecipe() =
        runTest(dispatcher) {
            val service = FakeSafeDbService()
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                val connection = testConnection()
                val recipe =
                    ExploreRecipe(
                        id = "r6",
                        name = "Drifted spec",
                        createdAt = "1",
                        updatedAt = "1",
                        defaultMode = ExploreMode.Pivot,
                        pivot = ExploreConfig(),
                        querySpec = sampleSpec(),
                    )

                viewModel.runRecipe(connection, recipe)
                advanceUntilIdle()
                assertNotNull(viewModel.pendingRecipeRun.value)

                viewModel.query.setLimit(50)
                viewModel.onQuerySettled(connection.id, listOf(connection))

                assertNull(viewModel.pendingRecipeRun.value)
                assertNull(viewModel.explore.value)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun queryBackedRecipeIsCancelledWhenActiveConnectionChanges() =
        runTest(dispatcher) {
            val gate = CompletableDeferred<Unit>()
            val service = FakeSafeDbService(queryGate = gate)
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            advanceUntilIdle()
            val connection = testConnection()
            val recipe =
                ExploreRecipe(
                    id = "r3",
                    name = "Switching",
                    createdAt = "1",
                    updatedAt = "1",
                    defaultMode = ExploreMode.Pivot,
                    pivot = ExploreConfig(),
                    querySpec = sampleSpec(),
                )

            viewModel.runRecipe(connection, recipe)
            advanceUntilIdle()

            viewModel.onQuerySettled(connection.id, listOf(connection))
            assertNotNull(viewModel.pendingRecipeRun.value)
            viewModel.onQuerySettled("c2", listOf(connection))
            assertNull(viewModel.pendingRecipeRun.value)
            gate.complete(Unit)
        }

    @Test
    fun queryBackedRecipeDoesNotRemainPendingWhenHydratedQueryCannotRun() =
        runTest(dispatcher) {
            val service = FakeSafeDbService(schemaTables = emptyList())
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            advanceUntilIdle()
            val connection = testConnection()
            val recipe =
                ExploreRecipe(
                    id = "r4",
                    name = "Missing tables",
                    createdAt = "1",
                    updatedAt = "1",
                    defaultMode = ExploreMode.Pivot,
                    pivot = ExploreConfig(),
                    querySpec = sampleSpec(),
                )

            viewModel.runRecipe(connection, recipe)
            advanceUntilIdle()

            assertNull(viewModel.pendingRecipeRun.value)
            assertNull(viewModel.recipeApplyNotice.value)
            assertFalse(viewModel.query.canRun)
            assertNull(viewModel.query.currentSample(connection.id))
            assertNull(viewModel.explore.value)
            assertEquals(0, service.queryAttempts)
        }

    @Test
    fun restoreReusesLoadedSchemaAndRecipeRunDoesNotReload() =
        runTest(dispatcher) {
            val service = FakeSafeDbService()
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                viewModel.restoreQueryForConnection("c1", sampleSpec())
                advanceUntilIdle()
                assertEquals(1, service.schemaLoadCount)
                assertEquals(1, viewModel.query.tableCount)

                val recipe =
                    ExploreRecipe(
                        id = "r-reuse",
                        name = "Reuse schema",
                        createdAt = "1",
                        updatedAt = "1",
                        defaultMode = ExploreMode.Pivot,
                        pivot = ExploreConfig(),
                        querySpec = sampleSpec(),
                    )
                viewModel.runRecipe(testConnection(), recipe)
                advanceUntilIdle()

                assertEquals(1, service.schemaLoadCount)
                assertEquals(1, service.queryAttempts)
                assertEquals("r-reuse", viewModel.pendingRecipeRun.value?.recipe?.id)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun recipeRestoreInvokesOnRestoredWhenQueryCannotRun() =
        runTest(dispatcher) {
            val gate = CompletableDeferred<Unit>()
            val started = CompletableDeferred<Unit>()
            val service = FakeSafeDbService(queryGate = gate, queryStarted = started)
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                viewModel.restoreQueryForConnection("c1", sampleSpec())
                advanceUntilIdle()

                viewModel.query.run("c1")
                runCurrent()
                assertTrue(started.isCompleted)
                assertTrue(viewModel.query.running)
                assertFalse(viewModel.query.canRun)

                var restored = false
                val recipe =
                    ExploreRecipe(
                        id = "r-busy",
                        name = "Busy canvas",
                        createdAt = "1",
                        updatedAt = "1",
                        defaultMode = ExploreMode.Pivot,
                        pivot = ExploreConfig(),
                        querySpec = sampleSpec(),
                    )
                viewModel.runRecipe(testConnection(), recipe) { restored = true }
                advanceUntilIdle()

                assertTrue(restored)
                assertNull(viewModel.pendingRecipeRun.value)
                assertEquals(1, service.queryAttempts)
                assertEquals(
                    "The recipe is on the canvas but was not run because a query is already running or waiting for confirmation. Wait, then press Run.",
                    viewModel.recipeApplyNotice.value,
                )

                viewModel.dismissRecipeApplyNotice()
                assertNull(viewModel.recipeApplyNotice.value)

                gate.complete(Unit)
                advanceUntilIdle()
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun recipeRunIsSuppressedWhileTheSqlEditorHasAQueryInFlight() =
        runTest(dispatcher) {
            val gate = CompletableDeferred<Unit>()
            val started = CompletableDeferred<Unit>()
            val service = FakeSafeDbService(queryGate = gate, queryStarted = started)
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()

                viewModel.sqlEditor.run("c1", sampleSpec(), viewModel.sqlEditor.text.text)
                runCurrent()
                assertTrue(started.isCompleted)
                assertTrue(viewModel.sqlEditor.running)

                val recipe =
                    ExploreRecipe(
                        id = "r-sql-busy",
                        name = "SQL busy",
                        createdAt = "1",
                        updatedAt = "1",
                        defaultMode = ExploreMode.Pivot,
                        pivot = ExploreConfig(),
                        querySpec = sampleSpec(),
                    )
                viewModel.runRecipe(testConnection(), recipe)
                advanceUntilIdle()

                assertEquals(1, viewModel.query.tableCount)
                assertEquals(1, service.queryAttempts)
                assertFalse(viewModel.query.running)
                assertNull(viewModel.pendingRecipeRun.value)
                assertNull(viewModel.explore.value)
                assertEquals(
                    "The recipe is on the canvas but was not run because a query is already running or waiting for confirmation. Wait, then press Run.",
                    viewModel.recipeApplyNotice.value,
                )

                gate.complete(Unit)
                advanceUntilIdle()
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun recipeRunIsSuppressedWhileTheSqlEditorAwaitsConfirmation() =
        runTest(dispatcher) {
            val service = FakeSafeDbService(confirmationRequired = true)
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()

                viewModel.sqlEditor.run("c1", sampleSpec(), viewModel.sqlEditor.text.text)
                advanceUntilIdle()
                assertTrue(viewModel.sqlEditor.occupiesQuerySlot)
                assertFalse(viewModel.sqlEditor.running)
                assertNotNull(viewModel.sqlEditor.pendingConfirmation)

                val recipe =
                    ExploreRecipe(
                        id = "r-sql-confirm",
                        name = "SQL confirmation",
                        createdAt = "1",
                        updatedAt = "1",
                        defaultMode = ExploreMode.Pivot,
                        pivot = ExploreConfig(),
                        querySpec = sampleSpec(),
                    )
                viewModel.runRecipe(testConnection(), recipe)
                advanceUntilIdle()

                assertEquals(1, service.queryAttempts)
                assertFalse(viewModel.query.running)
                assertNull(viewModel.pendingRecipeRun.value)
                assertEquals(
                    "The recipe is on the canvas but was not run because a query is already running or waiting for confirmation. Wait, then press Run.",
                    viewModel.recipeApplyNotice.value,
                )
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun settledSqlRiskRejectionDoesNotBlockBuilderOrRecipes() =
        runTest(dispatcher) {
            val service = FakeSafeDbService(riskGateFirstRun = true)
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()

                viewModel.sqlEditor.run("c1", sampleSpec(), viewModel.sqlEditor.text.text)
                advanceUntilIdle()
                assertTrue(viewModel.sqlEditor.pendingRiskGate)
                assertFalse(viewModel.sqlEditor.running)

                // The rejection has settled, so the SQL editor no longer occupies the shared slot.
                assertFalse(viewModel.sqlEditor.occupiesQuerySlot)

                // Applying a recipe must run instead of reporting a nonexistent active query.
                val recipe =
                    ExploreRecipe(
                        id = "r-after-risk",
                        name = "After risk rejection",
                        createdAt = "1",
                        updatedAt = "1",
                        defaultMode = ExploreMode.Pivot,
                        pivot = ExploreConfig(),
                        querySpec = sampleSpec(),
                    )
                viewModel.runRecipe(testConnection(), recipe)
                advanceUntilIdle()

                assertNull(viewModel.recipeApplyNotice.value)
                assertEquals(2, service.queryAttempts)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun completedBuilderAndSqlQueriesAppearInHistoryWithoutReload() =
        runTest(dispatcher) {
            val service = FakeSafeDbService()
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                assertTrue(viewModel.history.entries.value.isEmpty())

                viewModel.query.addTable(sampleTable())
                viewModel.query.run("c1")
                advanceUntilIdle()

                assertEquals(listOf("h1"), viewModel.history.entries.value.map { it.id })
                assertEquals("c1", viewModel.history.entries.value.single().connectionId)
                assertNull(viewModel.history.entries.value.single().error)

                viewModel.sqlEditor.run("c1", sampleSpec(), viewModel.sqlEditor.text.text)
                advanceUntilIdle()

                assertEquals(listOf("h2", "h1"), viewModel.history.entries.value.map { it.id })

                viewModel.history.delete("h1")
                advanceUntilIdle()
                assertEquals(listOf("h2"), viewModel.history.entries.value.map { it.id })

                val saved =
                    SavedQuery(
                        id = "q-saved",
                        name = "Users sample",
                        connectionId = "c1",
                        spec = sampleSpec(),
                        createdAt = "1",
                    )
                viewModel.savedQueries.save(saved)
                advanceUntilIdle()
                assertEquals(listOf("q-saved"), viewModel.savedQueries.queries.value.map { it.id })
                assertEquals(listOf("h2"), viewModel.history.entries.value.map { it.id })
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun settledBuilderRiskRejectionDoesNotBlockTheSqlEditor() =
        runTest(dispatcher) {
            val service = FakeSafeDbService(riskGateFirstRun = true)
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()

                viewModel.query.addTable(sampleTable())
                viewModel.query.run("c1")
                advanceUntilIdle()
                assertTrue(viewModel.query.pendingRiskGate)
                assertFalse(viewModel.query.running)

                // The builder's settled rejection releases the shared slot, so the SQL editor's
                // own run may start.
                assertFalse(viewModel.query.occupiesQuerySlot)
                if (!viewModel.query.occupiesQuerySlot) {
                    viewModel.sqlEditor.run("c1", sampleSpec(), viewModel.sqlEditor.text.text)
                }
                advanceUntilIdle()

                assertEquals(2, service.queryAttempts)
                assertNotNull(viewModel.sqlEditor.results)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun exploreOriginContextAndRefreshActiveSampleHandleBuilderAndSqlOrigins() =
        runTest(dispatcher) {
            val service = FakeSafeDbService()
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                val connection = testConnection()
                val connections = listOf(connection)

                assertFalse(
                    viewModel.exploreOriginContext("c1", null, connections).sampleRefreshEnabled,
                )

                viewModel.query.addTable(sampleTable())
                viewModel.query.run("c1")
                advanceUntilIdle()
                val builderSample = viewModel.query.currentSample("c1")!!

                viewModel.openExplore(connection, builderSample)
                val builderContext =
                    viewModel.exploreOriginContext("c1", null, connections, ExploreOrigin.Builder)
                assertTrue(builderContext.sampleRefreshEnabled)
                assertEquals(builderSample.spec, builderContext.currentSpec)
                assertEquals(
                    SampleStaleness.Fresh,
                    viewModel.explore.value!!.staleness(
                        builderContext.currentSpec,
                        "c1",
                        builderContext.latestSampleRunId,
                    ),
                )

                val untrackedSample =
                    BuilderQuerySample(connection.id, builderSample.spec, builderSample.result)
                assertNull(untrackedSample.runId)
                assertNotNull(builderContext.latestSampleRunId)
                viewModel.openExplore(connection, untrackedSample)
                assertEquals(
                    SampleStaleness.Fresh,
                    viewModel.explore.value!!.staleness(
                        builderContext.currentSpec,
                        "c1",
                        builderContext.latestSampleRunId,
                    ),
                )

                viewModel.openExplore(connection, builderSample)
                viewModel.query.setLimit(40)
                val staleBuilderContext =
                    viewModel.exploreOriginContext("c1", null, connections, ExploreOrigin.Builder)
                assertFalse(staleBuilderContext.sampleRefreshEnabled)
                assertNull(staleBuilderContext.latestSampleRunId)
                assertEquals(
                    SampleStaleness.SpecChanged,
                    viewModel.explore.value!!.staleness(
                        staleBuilderContext.currentSpec,
                        "c1",
                        staleBuilderContext.latestSampleRunId,
                    ),
                )
                viewModel.refreshActiveExploreSample("c1", null, connections)
                assertEquals(
                    builderSample.spec.limit,
                    viewModel.explore.value?.session?.builderLimit,
                )

                viewModel.query.run("c1")
                advanceUntilIdle()
                viewModel.refreshActiveExploreSample("c1", null, connections)
                assertEquals(40, viewModel.explore.value?.session?.builderLimit)

                assertFalse(
                    viewModel.exploreOriginContext("c2", null, connections).sampleRefreshEnabled,
                )
                viewModel.refreshActiveExploreSample("c2", null, connections)
                assertEquals(40, viewModel.explore.value?.session?.builderLimit)

                val sqlSpec = sampleSpec().copy(limit = 15)
                viewModel.sqlEditor.run("c1", sqlSpec, viewModel.sqlEditor.text.text)
                advanceUntilIdle()
                val sqlSample = viewModel.sqlEditor.currentSample("c1", sqlSpec)!!
                viewModel.openExplore(connection, sqlSample, ExploreOrigin.Sql)

                val sqlContext =
                    viewModel.exploreOriginContext("c1", sqlSpec, connections, ExploreOrigin.Sql)
                assertTrue(sqlContext.sampleRefreshEnabled)
                assertEquals(sqlSpec, sqlContext.currentSpec)
                assertEquals(
                    SampleStaleness.Fresh,
                    viewModel.explore.value!!.staleness(
                        sqlContext.currentSpec,
                        "c1",
                        sqlContext.latestSampleRunId,
                    ),
                )

                // Re-running the exact same SQL must still mark Explore stale via runId.
                viewModel.sqlEditor.run("c1", sqlSpec, viewModel.sqlEditor.text.text)
                advanceUntilIdle()
                val rerunContext =
                    viewModel.exploreOriginContext("c1", sqlSpec, connections, ExploreOrigin.Sql)
                assertEquals(
                    SampleStaleness.NewerSample,
                    viewModel.explore.value!!.staleness(
                        rerunContext.currentSpec,
                        "c1",
                        rerunContext.latestSampleRunId,
                    ),
                )
                viewModel.refreshActiveExploreSample("c1", sqlSpec, connections)
                val refreshedContext =
                    viewModel.exploreOriginContext("c1", sqlSpec, connections, ExploreOrigin.Sql)
                assertEquals(
                    SampleStaleness.Fresh,
                    viewModel.explore.value!!.staleness(
                        refreshedContext.currentSpec,
                        "c1",
                        refreshedContext.latestSampleRunId,
                    ),
                )

                val updatedSqlSpec = sampleSpec().copy(limit = 30)
                viewModel.sqlEditor.run("c1", updatedSqlSpec, viewModel.sqlEditor.text.text)
                advanceUntilIdle()
                viewModel.refreshActiveExploreSample("c1", updatedSqlSpec, connections)
                assertEquals(30, viewModel.explore.value?.session?.builderLimit)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun runRecipeFromExploreSelectsConnectionClosesExploreAndNavigates() =
        runTest(dispatcher) {
            val service = FakeSafeDbService()
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                val connection = testConnection()
                val sample =
                    QueryResult(
                        columns = listOf(ResultColumn("t0__status", "varchar")),
                        rows = listOf(listOf(ResultCell.text("pending"))),
                        rowCount = 1,
                        truncated = false,
                        warnings = emptyList(),
                    )
                viewModel.openExplore(
                    connection,
                    BuilderQuerySample(connection.id, sampleSpec(), sample),
                )
                assertNotNull(viewModel.explore.value)

                var selectedSchema: String? = null
                var navigated = false
                val recipe =
                    ExploreRecipe(
                        id = "r-from-explore",
                        name = "From explore",
                        createdAt = "1",
                        updatedAt = "1",
                        defaultMode = ExploreMode.Pivot,
                        pivot = ExploreConfig(),
                        querySpec = sampleSpec(),
                    )

                viewModel.runRecipeFromExplore(
                    connection = connection,
                    recipe = recipe,
                    onSelectConnection = { selectedSchema = it.schema },
                    onRestored = { navigated = true },
                )
                assertNotNull(viewModel.explore.value)
                assertNull(selectedSchema)

                advanceUntilIdle()
                assertNull(viewModel.explore.value)
                assertEquals("public", selectedSchema)
                assertTrue(navigated)
                assertEquals("r-from-explore", viewModel.pendingRecipeRun.value?.recipe?.id)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun settingsLoadDefaultSchemaOptionsReusesSchemaLoadedInAppViewModel() =
        runTest(dispatcher) {
            val service = FakeSafeDbService()
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                viewModel.schema.load("c1")
                advanceUntilIdle()
                assertEquals(1, service.schemaLoadCount)

                viewModel.settings.loadDefaultSchemaOptions("c1")
                advanceUntilIdle()

                assertEquals(listOf("public"), viewModel.settings.defaultSchemaOptions.value)
                assertEquals(1, service.schemaLoadCount)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun restoreQueryForConnectionFailurePreservesLoadedSchemaAndQuery() =
        runTest(dispatcher) {
            val c1 = testConnection()
            val c2 = testConnection().copy(id = "c2", name = "Analytics")
            val service =
                object : FakeSafeDbServiceSupport() {
                    var failC2WithMessage: String? = "connection refused"

                    override suspend fun listConnections() = listOf(c1, c2)

                    override suspend fun getSchema(connectionId: String): Schema =
                        when (connectionId) {
                            "c1" -> Schema(listOf(sampleTable()))
                            "c2" ->
                                if (failC2WithMessage != null) {
                                    throw IllegalStateException(failC2WithMessage)
                                } else {
                                    throw IllegalStateException()
                                }
                            else -> throw ConnectionNotFoundException()
                        }
                }
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                viewModel.restoreQueryForConnection("c1", sampleSpec())
                advanceUntilIdle()
                assertEquals("c1", viewModel.schema.loadedConnectionId)
                assertEquals(1, viewModel.query.tableCount)

                var completed: Boolean? = null
                viewModel.restoreQueryForConnection(
                    "c2",
                    sampleSpec().copy(limit = 50),
                ) {
                    completed = it
                }
                advanceUntilIdle()

                assertEquals(false, completed)
                assertEquals("c1", viewModel.schema.loadedConnectionId)
                assertNotNull(viewModel.schema.schema)
                assertEquals(1, viewModel.query.tableCount)
                assertEquals(25, viewModel.query.limit)
                assertEquals(
                    "Could not restore query for Analytics: connection refused",
                    viewModel.queryRestoreError.value,
                )

                viewModel.dismissQueryRestoreError()
                assertNull(viewModel.queryRestoreError.value)

                service.failC2WithMessage = null
                viewModel.restoreQueryForConnection("c2", sampleSpec()) { completed = it }
                advanceUntilIdle()
                assertEquals(false, completed)
                assertTrue(
                    viewModel.queryRestoreError.value!!.startsWith(
                        "Could not restore query for Analytics:",
                    ),
                )
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun restoreQueryForMissingConnectionReportsDeletedConnection() =
        runTest(dispatcher) {
            val service =
                object : FakeSafeDbServiceSupport() {
                    override suspend fun getSchema(connectionId: String): Schema =
                        if (connectionId == "c1") {
                            Schema(listOf(sampleTable()))
                        } else {
                            throw ConnectionNotFoundException()
                        }
                }
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                viewModel.restoreQueryForConnection("c1", sampleSpec())
                advanceUntilIdle()

                var completed: Boolean? = null
                viewModel.restoreQueryForConnection("missing", sampleSpec()) { completed = it }
                advanceUntilIdle()

                assertEquals(false, completed)
                assertEquals(
                    "Could not restore query: the saved connection no longer exists.",
                    viewModel.queryRestoreError.value,
                )
                assertEquals("c1", viewModel.schema.loadedConnectionId)
                assertEquals(1, viewModel.query.tableCount)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun overlappingRestoreIgnoresStaleCompletionAndStaleFailure() =
        runTest(dispatcher) {
            val c1Gate = CompletableDeferred<Schema>()
            val c2Gate = CompletableDeferred<Schema>()
            val ordersTable = TableInfo("reporting", "orders", emptyList(), emptyList())
            val service =
                object : FakeSafeDbServiceSupport() {
                    override suspend fun getSchema(connectionId: String): Schema =
                        when (connectionId) {
                            "c1" -> c1Gate.await()
                            "c2" -> c2Gate.await()
                            else -> throw ConnectionNotFoundException()
                        }
                }
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                var firstCompleted: Boolean? = null
                var secondCompleted: Boolean? = null
                val spec1 = sampleSpec().copy(limit = 10)
                val spec2 =
                    sampleSpec()
                        .copy(
                            tables = listOf(TableRef("reporting", "orders", "t0")),
                            limit = 40,
                        )

                viewModel.restoreQueryForConnection("c1", spec1) { firstCompleted = it }
                viewModel.restoreQueryForConnection("c2", spec2) { secondCompleted = it }
                runCurrent()

                c2Gate.complete(Schema(listOf(ordersTable)))
                advanceUntilIdle()
                assertEquals(true, secondCompleted)
                assertEquals("c2", viewModel.schema.loadedConnectionId)
                assertEquals(40, viewModel.query.limit)

                c1Gate.complete(Schema(listOf(sampleTable())))
                advanceUntilIdle()
                assertEquals(false, firstCompleted)
                assertEquals("c2", viewModel.schema.loadedConnectionId)
                assertEquals(40, viewModel.query.limit)
                assertNull(viewModel.queryRestoreError.value)
            } finally {
                viewModel.close()
            }

            // Verify stale failure from earlier restore also does not surface an error.
            val failGate = CompletableDeferred<Schema>()
            val okGate = CompletableDeferred<Schema>()
            val service2 =
                object : FakeSafeDbServiceSupport() {
                    override suspend fun getSchema(connectionId: String): Schema =
                        when (connectionId) {
                            "c1" -> failGate.await()
                            "c2" -> okGate.await()
                            else -> throw ConnectionNotFoundException()
                        }
                }
            val vm2 = AppViewModel(service2, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                var staleCompleted: Boolean? = null
                var winnerCompleted: Boolean? = null
                vm2.restoreQueryForConnection("c1", sampleSpec()) { staleCompleted = it }
                vm2.restoreQueryForConnection("c2", sampleSpec().copy(limit = 77)) {
                    winnerCompleted = it
                }
                runCurrent()

                okGate.complete(Schema(listOf(sampleTable())))
                advanceUntilIdle()
                assertEquals(true, winnerCompleted)

                failGate.completeExceptionally(IllegalStateException("stale failure"))
                advanceUntilIdle()
                assertEquals(false, staleCompleted)
                assertEquals("c2", vm2.schema.loadedConnectionId)
                assertEquals(77, vm2.query.limit)
                assertNull(vm2.queryRestoreError.value)
            } finally {
                vm2.close()
            }
        }

    @Test
    fun restoreQueryWithMissingSchemaSetsPreferredSchemaWarning() =
        runTest(dispatcher) {
            val viewModel = AppViewModel(FakeSafeDbService(), dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                val spec =
                    sampleSpec()
                        .copy(tables = listOf(TableRef("missing_schema", "users", "saved_t0")))
                var completed: Boolean? = null
                viewModel.restoreQueryForConnection("c1", spec) { completed = it }
                advanceUntilIdle()

                assertEquals(true, completed)
                assertNull(viewModel.schema.selectedSchema)
                assertTrue(
                    viewModel.schema.preferredSchemaWarning!!.contains("missing_schema"),
                )
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun adoptLoadedSchemaInvalidatesInFlightLoadAndAppliesSelection() =
        runTest(dispatcher) {
            val c2Gate = CompletableDeferred<Schema>()
            val service =
                object : FakeSafeDbServiceSupport() {
                    override suspend fun getSchema(connectionId: String): Schema = c2Gate.await()
                }
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                var staleLoaded: Boolean? = null
                viewModel.schema.load("c2") { staleLoaded = it }
                runCurrent()
                assertTrue(viewModel.schema.loading)

                var unavailableSelection: SchemaSelectionIntent? = null
                viewModel.schema.adoptLoadedSchema(
                    connectionId = "c1",
                    loaded = Schema(listOf(sampleTable())),
                    selection =
                        SchemaSelectionIntent("missing", SchemaSelectionSource.RestoredQuery),
                    onUnavailableSelection = { unavailableSelection = it },
                )

                assertFalse(viewModel.schema.loading)
                assertNull(viewModel.schema.error)
                assertEquals("c1", viewModel.schema.loadedConnectionId)
                assertEquals("missing", unavailableSelection?.schema)
                assertTrue(viewModel.schema.preferredSchemaWarning!!.contains("missing"))

                c2Gate.complete(Schema(listOf(sampleTable())))
                advanceUntilIdle()
                assertEquals(false, staleLoaded)
                assertEquals("c1", viewModel.schema.loadedConnectionId)
                assertFalse(viewModel.schema.loading)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun runRecipeFailureClearsPendingRunAndSurfacesRestoreError() =
        runTest(dispatcher) {
            val service =
                object : FakeSafeDbServiceSupport() {
                    override suspend fun getSchema(connectionId: String): Schema {
                        throw IllegalStateException("unreachable")
                    }
                }
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                var restoredCalled = false
                val recipe =
                    ExploreRecipe(
                        id = "r-fail",
                        name = "Failing recipe",
                        createdAt = "1",
                        updatedAt = "1",
                        defaultMode = ExploreMode.Pivot,
                        pivot = ExploreConfig(),
                        querySpec = sampleSpec(),
                    )
                viewModel.runRecipe(testConnection(), recipe) { restoredCalled = true }
                advanceUntilIdle()

                assertFalse(restoredCalled)
                assertNull(viewModel.pendingRecipeRun.value)
                assertEquals(
                    "Could not restore query: unreachable",
                    viewModel.queryRestoreError.value,
                )
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun cancellingInFlightRestoreDoesNotPopulateQueryRestoreError() =
        runTest(dispatcher) {
            val gate = CompletableDeferred<Schema>()
            val service =
                object : FakeSafeDbServiceSupport() {
                    override suspend fun getSchema(connectionId: String): Schema = gate.await()
                }
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            advanceUntilIdle()

            viewModel.restoreQueryForConnection("c1", sampleSpec())
            runCurrent()
            viewModel.close()
            advanceUntilIdle()

            assertNull(viewModel.queryRestoreError.value)
        }

    @Test
    fun cancelPendingQueryRestoreSupersedesInFlightRestore() =
        runTest(dispatcher) {
            val gate = CompletableDeferred<Schema>()
            val service =
                object : FakeSafeDbServiceSupport() {
                    override suspend fun getSchema(connectionId: String): Schema = gate.await()
                }
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                var restoredResult: Boolean? = null
                viewModel.restoreQueryForConnection("c1", sampleSpec()) { restored ->
                    restoredResult = restored
                }
                runCurrent()

                viewModel.cancelPendingQueryRestore()
                gate.complete(Schema(listOf(sampleTable())))
                advanceUntilIdle()

                assertEquals(false, restoredResult)
                assertNull(viewModel.schema.loadedConnectionId)
                assertTrue(viewModel.query.canvasTables.isEmpty())
                assertNull(viewModel.queryRestoreError.value)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun runRecipeFromExploreFailureKeepsExploreOpenAndPreservesConnection() =
        runTest(dispatcher) {
            val service =
                object : FakeSafeDbServiceSupport() {
                    override suspend fun getSchema(connectionId: String): Schema {
                        throw ConnectionNotFoundException()
                    }
                }
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                val connection = testConnection()
                val sample =
                    QueryResult(
                        columns = listOf(ResultColumn("t0__status", "varchar")),
                        rows = listOf(listOf(ResultCell.text("pending"))),
                        rowCount = 1,
                        truncated = false,
                        warnings = emptyList(),
                    )
                viewModel.openExplore(
                    connection,
                    BuilderQuerySample(connection.id, sampleSpec(), sample),
                )
                assertNotNull(viewModel.explore.value)

                var selectedCalled = false
                var restoredCalled = false
                val recipe =
                    ExploreRecipe(
                        id = "r-fail-explore",
                        name = "Broken explore recipe",
                        createdAt = "1",
                        updatedAt = "1",
                        defaultMode = ExploreMode.Pivot,
                        pivot = ExploreConfig(),
                        querySpec = sampleSpec(),
                    )
                viewModel.runRecipeFromExplore(
                    connection = connection,
                    recipe = recipe,
                    onSelectConnection = { selectedCalled = true },
                    onRestored = { restoredCalled = true },
                )
                advanceUntilIdle()

                assertNotNull(viewModel.explore.value)
                assertFalse(selectedCalled)
                assertFalse(restoredCalled)
                assertNull(viewModel.pendingRecipeRun.value)
                assertEquals(
                    "Could not restore query: the saved connection no longer exists.",
                    viewModel.queryRestoreError.value,
                )
            } finally {
                viewModel.close()
            }
        }
}

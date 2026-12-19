package com.safedb.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import com.safedb.ActiveConnectionOrigin
import com.safedb.AppRoute
import com.safedb.AppState
import com.safedb.SchemaSelectionIntent
import com.safedb.SchemaSelectionSource
import com.safedb.explore.ExploreConfig
import com.safedb.explore.ExploreMode
import com.safedb.explore.ExploreRecipe
import com.safedb.model.ColumnInfo
import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.FilterGroup
import com.safedb.model.HistoryEntry
import com.safedb.model.QueryResult
import com.safedb.model.QuerySpec
import com.safedb.model.ResultCell
import com.safedb.model.ResultColumn
import com.safedb.model.SavedQuery
import com.safedb.model.Schema
import com.safedb.model.Settings
import com.safedb.model.TableInfo
import com.safedb.model.TableRef
import com.safedb.service.ConnectionNotFoundException
import com.safedb.service.FakeSafeDbServiceSupport
import com.safedb.service.QueryRunRequest
import com.safedb.ui.theme.SafeDbTheme
import com.safedb.viewmodel.AppViewModel
import com.safedb.viewmodel.queryRunResult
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout

@OptIn(ExperimentalComposeUiApi::class, ExperimentalCoroutinesApi::class)
class AppShellTransitionTest {
    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `reverse transitions fade controls out in reverse reveal order`() {
        assertEquals(listOf(3, 2, 1, 0), sidebarRevealSteps(from = 4, to = 0))
        assertEquals(listOf(8, 7, 6, 5), sidebarRevealSteps(from = 9, to = 5))
    }

    @Test
    fun `interrupted transitions continue from their current step`() {
        assertEquals(listOf(3, 4), sidebarRevealSteps(from = 2, to = 4))
        assertEquals(listOf(1, 0), sidebarRevealSteps(from = 2, to = 0))
        assertEquals(emptyList(), sidebarRevealSteps(from = 4, to = 4))
    }

    @Test
    fun `settings requested during startup opens only after initial loading settles`() {
        assertEquals(false, shouldShowSettingsPanel(requested = false, initialLoading = true))
        assertEquals(false, shouldShowSettingsPanel(requested = true, initialLoading = true))
        assertEquals(true, shouldShowSettingsPanel(requested = true, initialLoading = false))
    }

    @Test
    fun `shouldConfirmDefaultLocationSwitch covers origin draft and target combinations`() {
        assertFalse(
            shouldConfirmDefaultLocationSwitch(
                activeConnectionId = "c1",
                activeConnectionOrigin = null,
                hasDraft = true,
                targetConnectionId = "c2",
            ),
        )
        assertFalse(
            shouldConfirmDefaultLocationSwitch(
                activeConnectionId = "c1",
                activeConnectionOrigin = ActiveConnectionOrigin.Explicit,
                hasDraft = true,
                targetConnectionId = "c2",
            ),
        )
        assertFalse(
            shouldConfirmDefaultLocationSwitch(
                activeConnectionId = "c1",
                activeConnectionOrigin = ActiveConnectionOrigin.Default,
                hasDraft = false,
                targetConnectionId = "c2",
            ),
        )
        assertFalse(
            shouldConfirmDefaultLocationSwitch(
                activeConnectionId = "c1",
                activeConnectionOrigin = ActiveConnectionOrigin.Default,
                hasDraft = true,
                targetConnectionId = "c1",
            ),
        )
        assertTrue(
            shouldConfirmDefaultLocationSwitch(
                activeConnectionId = "c1",
                activeConnectionOrigin = ActiveConnectionOrigin.Default,
                hasDraft = true,
                targetConnectionId = "c2",
            ),
        )
        assertTrue(
            shouldConfirmDefaultLocationSwitch(
                activeConnectionId = "c1",
                activeConnectionOrigin = ActiveConnectionOrigin.Default,
                hasDraft = true,
                targetConnectionId = null,
            ),
        )
    }

    @Test
    fun `deleting or editing active connection clears query recipe notice and schema while preserving inactive`() {
        val gate = CompletableDeferred<Unit>()
        val service = ShellTestService().apply { queryGate = gate }
        val viewModel = AppViewModel(service, Dispatchers.Unconfined, Dispatchers.Unconfined)
        val appState = AppState()
        val busyRecipe =
            ExploreRecipe(
                id = "r-busy",
                name = "Busy recipe",
                createdAt = "1",
                updatedAt = "1",
                defaultMode = ExploreMode.Pivot,
                pivot = ExploreConfig(),
                querySpec = sampleQuerySpec(),
            )
        try {
            appState.setActiveConnection(
                "c1",
                SchemaSelectionIntent("public", SchemaSelectionSource.User),
            )
            viewModel.schema.load("c1")
            viewModel.query.addTable(publicOrdersTable)
            viewModel.query.run("c1")
            // Trigger recipeApplyNotice while the query is in-flight.
            viewModel.runRecipe(service.c1, busyRecipe)
            assertNotNull(viewModel.recipeApplyNotice.value)

            // Verify inactive delete/change leaves c1 untouched.
            handleConnectionDeleted(appState, viewModel, "c2")
            assertEquals("c1", appState.activeConnectionId.value)
            assertEquals(1, viewModel.query.tableCount)
            assertNotNull(viewModel.schema.schema)
            assertNotNull(viewModel.recipeApplyNotice.value)

            handleConnectionChanged(appState, viewModel, "c2")
            assertEquals("c1", appState.activeConnectionId.value)
            assertEquals(1, viewModel.query.tableCount)
            assertNotNull(viewModel.schema.schema)
            assertNotNull(viewModel.recipeApplyNotice.value)

            // Verify onActiveConnectionChanged alone preserves canvasTables for restore flows.
            viewModel.query.onActiveConnectionChanged("c2")
            assertEquals(1, viewModel.query.tableCount)

            // Deleting active connection clears active connection, query, notice, and schema.
            handleConnectionDeleted(appState, viewModel, "c1")
            assertNull(appState.activeConnectionId.value)
            assertEquals(0, viewModel.query.tableCount)
            assertNull(viewModel.schema.schema)
            assertNull(viewModel.recipeApplyNotice.value)

            // Re-seed active c1 and test editing active connection.
            appState.setActiveConnection(
                "c1",
                SchemaSelectionIntent("public", SchemaSelectionSource.User),
            )
            viewModel.schema.load("c1")
            viewModel.query.addTable(publicOrdersTable)
            viewModel.query.run("c1")
            viewModel.runRecipe(service.c1, busyRecipe)
            assertNotNull(viewModel.recipeApplyNotice.value)

            handleConnectionChanged(appState, viewModel, "c1")
            assertNull(appState.activeConnectionId.value)
            assertEquals(0, viewModel.query.tableCount)
            assertNull(viewModel.schema.schema)
            assertNull(viewModel.recipeApplyNotice.value)
            gate.complete(Unit)
        } finally {
            viewModel.close()
        }
    }

    @Test
    fun `settings default change with draft prompts on top and defers save until confirmed`() {
        val service =
            ShellTestService(
                initialSettings = Settings(defaultConnectionId = "c1", defaultSchema = "public"),
            )
        val viewModel = AppViewModel(service, Dispatchers.Unconfined, Dispatchers.Unconfined)
        val appState = AppState()
        try {
            appState.activateDefaultConnection("c1", "public")
            viewModel.schema.load(
                "c1",
                SchemaSelectionIntent("public", SchemaSelectionSource.StartupDefault),
            )
            viewModel.query.addTable(publicOrdersTable)
            appState.openSettings()

            withComposeScene(
                width = 1080,
                height = 760,
                content = {
                    SafeDbTheme(isDark = false) {
                        val connections by viewModel.connections.connections.collectAsState()
                        val activeConnectionId by appState.activeConnectionId.collectAsState()
                        AppShellContent(
                            appState = appState,
                            viewModel = viewModel,
                            sqlParseResult =
                                rememberSqlParseResult(
                                    sqlText = viewModel.sqlEditor.text.text,
                                    connection =
                                        connections.firstOrNull { it.id == activeConnectionId },
                                    schemaViewModel = viewModel.schema,
                                ),
                            sidebarCollapsed = false,
                            onSidebarCollapsedChange = {},
                        )
                    }
                },
            ) { scene ->
                var clockNanos = 50_000_000L
                fun advance() {
                    repeat(6) {
                        clockNanos += 50_000_000L
                        scene.render(clockNanos)
                    }
                }

                scene.click(scene.requireContaining("Primary DB · app1").boundsInRoot.center)
                advance()
                scene.click(scene.requireContaining("Analytics DB, app2").boundsInRoot.center)
                advance()
                assertNotNull(
                    scene.findExact("Select a default schema to save this default location."),
                )
                scene.click(scene.requireExact("Select a schema").boundsInRoot.center)
                advance()
                scene.click(scene.requireExact("reporting").boundsInRoot.center)
                advance()

                // Confirm dialog must appear and settings must NOT be saved yet.
                assertNotNull(scene.findExact("Switch connection?"))
                assertTrue(service.savedSettingsHistory.isEmpty())

                // Cancel leaves saved default, active connection, and draft intact, and restores
                // dropdown.
                scene.click(scene.requireExact("Cancel").boundsInRoot.center)
                advance()
                assertNull(scene.findExact("Switch connection?"))
                assertEquals("c1", viewModel.settings.settings.value.defaultConnectionId)
                assertEquals("c1", appState.activeConnectionId.value)
                assertEquals(1, viewModel.query.tableCount)
                assertNotNull(scene.findContaining("Primary DB · app1"))

                // Retry switch and confirm: persists settings, clears draft, switches default
                // connection.
                scene.click(scene.requireContaining("Primary DB · app1").boundsInRoot.center)
                advance()
                scene.click(scene.requireContaining("Analytics DB, app2").boundsInRoot.center)
                advance()
                assertNotNull(
                    scene.findExact("Select a default schema to save this default location."),
                )
                scene.click(scene.requireExact("Select a schema").boundsInRoot.center)
                advance()
                scene.click(scene.requireExact("reporting").boundsInRoot.center)
                advance()
                scene.click(scene.requireExact("Switch and clear").boundsInRoot.center)
                advance()

                assertNull(scene.findExact("Switch connection?"))
                assertNull(
                    scene.findExact("Select a default schema to save this default location."),
                )
                assertEquals("c2", viewModel.settings.settings.value.defaultConnectionId)
                assertEquals("reporting", viewModel.settings.settings.value.defaultSchema)
                assertEquals("c2", appState.activeConnectionId.value)
                assertEquals(0, viewModel.query.tableCount)
                assertEquals(1, service.savedSettingsHistory.size)
            }
        } finally {
            viewModel.close()
        }
    }

    @Test
    fun `settings clear default to None with draft prompts on top and defers clear until confirmed`() {
        val service =
            ShellTestService(
                initialSettings = Settings(defaultConnectionId = "c1", defaultSchema = "public"),
            )
        val viewModel = AppViewModel(service, Dispatchers.Unconfined, Dispatchers.Unconfined)
        val appState = AppState()
        try {
            appState.activateDefaultConnection("c1", "public")
            viewModel.schema.load(
                "c1",
                SchemaSelectionIntent("public", SchemaSelectionSource.StartupDefault),
            )
            viewModel.query.addTable(publicOrdersTable)
            appState.openSettings()

            withComposeScene(
                width = 1080,
                height = 760,
                content = {
                    SafeDbTheme(isDark = false) {
                        AppShellContent(
                            appState = appState,
                            viewModel = viewModel,
                            sqlParseResult = null,
                            sidebarCollapsed = false,
                            onSidebarCollapsedChange = {},
                        )
                    }
                },
            ) { scene ->
                scene.click(scene.requireContaining("Primary DB · app1").boundsInRoot.center)
                scene.settle()
                scene.click(scene.requireExact("None").boundsInRoot.center)
                scene.settle()

                assertNotNull(scene.findExact("Clear default connection?"))
                assertTrue(service.savedSettingsHistory.isEmpty())

                scene.click(scene.requireExact("Cancel").boundsInRoot.center)
                scene.settle()
                scene.settle()
                assertNull(scene.findExact("Clear default connection?"))
                assertEquals("c1", viewModel.settings.settings.value.defaultConnectionId)
                assertEquals("c1", appState.activeConnectionId.value)
                assertEquals(1, viewModel.query.tableCount)
                assertTrue(viewModel.settings.defaultSchemaOptions.value.isNotEmpty())

                scene.click(scene.requireContaining("Primary DB · app1").boundsInRoot.center)
                scene.settle()
                scene.click(scene.requireExact("None").boundsInRoot.center)
                scene.settle()
                scene.click(scene.requireExact("Clear and continue").boundsInRoot.center)
                scene.settle()

                assertNull(scene.findExact("Clear default connection?"))
                assertNull(viewModel.settings.settings.value.defaultConnectionId)
                assertNull(appState.activeConnectionId.value)
                assertEquals(0, viewModel.query.tableCount)
                assertEquals(1, service.savedSettingsHistory.size)
            }
        } finally {
            viewModel.close()
        }
    }

    @Test
    fun `settings default change when explicit connection active does not prompt or clear draft`() {
        val service =
            ShellTestService(
                initialSettings = Settings(defaultConnectionId = "c1", defaultSchema = "public"),
            )
        val viewModel = AppViewModel(service, Dispatchers.Unconfined, Dispatchers.Unconfined)
        val appState = AppState()
        try {
            appState.setActiveConnection(
                "c1",
                SchemaSelectionIntent("public", SchemaSelectionSource.User),
            )
            viewModel.schema.load("c1", SchemaSelectionIntent("public", SchemaSelectionSource.User))
            viewModel.query.addTable(publicOrdersTable)
            appState.openSettings()

            withComposeScene(
                width = 1080,
                height = 760,
                content = {
                    SafeDbTheme(isDark = false) {
                        AppShellContent(
                            appState = appState,
                            viewModel = viewModel,
                            sqlParseResult = null,
                            sidebarCollapsed = false,
                            onSidebarCollapsedChange = {},
                        )
                    }
                },
            ) { scene ->
                scene.click(scene.requireContaining("Primary DB · app1").boundsInRoot.center)
                scene.settle()
                scene.click(scene.requireContaining("Analytics DB, app2").boundsInRoot.center)
                scene.settle()
                scene.click(scene.requireExact("Select a schema").boundsInRoot.center)
                scene.settle()
                scene.click(scene.requireExact("reporting").boundsInRoot.center)
                scene.settle()

                assertNull(scene.findExact("Switch connection?"))
                assertNull(
                    scene.findExact("Select a default schema to save this default location."),
                )
                assertEquals("c2", viewModel.settings.settings.value.defaultConnectionId)
                assertEquals("reporting", viewModel.settings.settings.value.defaultSchema)
                assertEquals("c1", appState.activeConnectionId.value)
                assertEquals(1, viewModel.query.tableCount)
            }
        } finally {
            viewModel.close()
        }
    }

    @Test
    fun `home and history restore failures preserve active session and show dismissible banner`() {
        val service = ShellTestService()
        val viewModel = AppViewModel(service, Dispatchers.Unconfined, Dispatchers.Unconfined)
        val appState = AppState()
        try {
            appState.setActiveConnection(
                "c1",
                SchemaSelectionIntent("public", SchemaSelectionSource.User),
            )
            viewModel.schema.load("c1", SchemaSelectionIntent("public", SchemaSelectionSource.User))
            viewModel.query.addTable(publicOrdersTable)
            assertTrue(viewModel.query.canRun)
            val settled = CompletableDeferred<Boolean>()
            viewModel.query.run("c1") { settled.complete(it) }
            // run() returns after launching; results are assigned when the controller settles.
            assertTrue(runBlocking { withTimeout(5_000) { settled.await() } })
            assertNotNull(viewModel.query.results)

            withComposeScene(
                width = 1080,
                height = 760,
                content = {
                    SafeDbTheme(isDark = false) {
                        AppShellContent(
                            appState = appState,
                            viewModel = viewModel,
                            sqlParseResult = null,
                            sidebarCollapsed = false,
                            onSidebarCollapsedChange = {},
                        )
                    }
                },
            ) { scene ->
                // Home saved query failure preserves c1 + query + results and shows dismissible
                // banner.
                scene.click(scene.requireContaining("Broken saved query").boundsInRoot.center)
                scene.settle()

                assertEquals(AppRoute.Home, appState.route.value)
                assertEquals("c1", appState.activeConnectionId.value)
                assertEquals(1, viewModel.query.tableCount)
                assertNotNull(viewModel.query.results)
                assertNotNull(scene.findContaining("no longer exists"))

                scene.click(scene.requireExact("Dismiss").boundsInRoot.center)
                scene.settle()
                assertNull(scene.findContaining("no longer exists"))

                // Home recent run failure also stays on Home and preserves c1 + query + results.
                scene.click(scene.requireByTag("home-history-h-missing").boundsInRoot.center)
                scene.settle()

                assertEquals(AppRoute.Home, appState.route.value)
                assertEquals("c1", appState.activeConnectionId.value)
                assertEquals(1, viewModel.query.tableCount)
                assertNotNull(viewModel.query.results)
                assertNotNull(scene.findContaining("no longer exists"))

                scene.click(scene.requireExact("Dismiss").boundsInRoot.center)
                scene.settle()
                assertNull(scene.findContaining("no longer exists"))

                // History rerun failure stays on History and preserves c1 + results.
                appState.navigate(AppRoute.History)
                scene.settle()
                scene.clickActionInTag("history-entry-h-missing", "Rerun")
                scene.settle()

                assertEquals(AppRoute.History, appState.route.value)
                assertEquals("c1", appState.activeConnectionId.value)
                assertNotNull(viewModel.query.results)
                assertNotNull(scene.findContaining("no longer exists"))

                // Succeeding history rerun clears error, switches to c2, navigates to Builder.
                scene.clickActionInTag("history-entry-h-ok", "Rerun")
                scene.settle()

                assertEquals(AppRoute.Builder, appState.route.value)
                assertEquals("c2", appState.activeConnectionId.value)
                assertNull(viewModel.queryRestoreError.value)
                assertEquals("events", viewModel.query.spec.tables.single().name)
            }
        } finally {
            viewModel.close()
        }
    }

    @Test
    fun `home workbench handles launch actions connection switch confirmation recent runs and shortcuts`() {
        val service = ShellTestService()
        val viewModel = AppViewModel(service, Dispatchers.Unconfined, Dispatchers.Unconfined)
        val appState = AppState()
        try {
            appState.setActiveConnection(
                "c1",
                SchemaSelectionIntent("public", SchemaSelectionSource.User),
            )
            viewModel.schema.load("c1", SchemaSelectionIntent("public", SchemaSelectionSource.User))
            viewModel.query.addTable(publicOrdersTable)

            withComposeScene(
                width = 1080,
                height = 760,
                content = {
                    SafeDbTheme(isDark = false) {
                        AppShellContent(
                            appState = appState,
                            viewModel = viewModel,
                            sqlParseResult = null,
                            sidebarCollapsed = false,
                            onSidebarCollapsedChange = {},
                        )
                    }
                },
            ) { scene ->
                scene.settle()
                assertNotNull(scene.findExact("Primary DB · Connected"))

                scene.clickActionInTag("home-connection-c1", "Builder")
                scene.settle()
                assertEquals(AppRoute.Builder, appState.route.value)
                assertEquals("c1", appState.activeConnectionId.value)
                assertEquals(1, viewModel.query.tableCount)

                appState.navigate(AppRoute.Home)
                scene.settle()
                scene.clickActionInTag("home-connection-c1", "SQL")
                scene.settle()
                assertEquals(AppRoute.Sql, appState.route.value)
                assertEquals("c1", appState.activeConnectionId.value)
                assertEquals(1, viewModel.query.tableCount)

                appState.navigate(AppRoute.Home)
                scene.settle()
                scene.clickActionInTag("home-connection-c1", "Map")
                scene.settle()
                assertEquals(AppRoute.Map, appState.route.value)
                assertEquals("c1", appState.activeConnectionId.value)
                assertEquals(1, viewModel.query.tableCount)

                // Selecting a different connection on Home with a draft prompts before clearing.
                appState.navigate(AppRoute.Home)
                scene.settle()
                scene.click(scene.requireByTag("home-connection-c2").boundsInRoot.center)
                scene.settle()
                assertNotNull(scene.findExact("Switch connection?"))

                scene.click(scene.requireExact("Cancel").boundsInRoot.center)
                scene.settle()
                assertNull(scene.findExact("Switch connection?"))
                assertEquals(AppRoute.Home, appState.route.value)
                assertEquals("c1", appState.activeConnectionId.value)
                assertEquals(1, viewModel.query.tableCount)

                scene.click(scene.requireByTag("home-connection-c2").boundsInRoot.center)
                scene.settle()
                scene.click(scene.requireExact("Switch and clear").boundsInRoot.center)
                scene.settle()
                assertNull(scene.findExact("Switch connection?"))
                assertEquals(AppRoute.Home, appState.route.value)
                assertEquals("c2", appState.activeConnectionId.value)
                assertEquals(0, viewModel.query.tableCount)

                // Switching back without a draft is immediate, and recent run opens Builder.
                scene.click(scene.requireByTag("home-connection-c1").boundsInRoot.center)
                scene.settle()
                assertEquals("c1", appState.activeConnectionId.value)

                scene.click(scene.requireByTag("home-history-h-ok").boundsInRoot.center)
                scene.settle()
                assertEquals(AppRoute.Builder, appState.route.value)
                assertEquals("c2", appState.activeConnectionId.value)
                assertEquals("events", viewModel.query.spec.tables.single().name)

                // Guardrail Settings link, Manage link, and + New Connection header CTA.
                appState.navigate(AppRoute.Home)
                scene.settle()
                scene.click(scene.requireExact("Settings").boundsInRoot.center)
                scene.settle()
                assertTrue(appState.settingsOpen.value)
                appState.closeSettings()
                scene.settle()

                scene.click(scene.requireExact("Manage").boundsInRoot.center)
                scene.settle()
                assertEquals(AppRoute.Connections, appState.route.value)
                assertNull(appState.connectionFormRequest.value)

                appState.navigate(AppRoute.Home)
                scene.settle()
                scene.click(scene.requireExact("+ New Connection").boundsInRoot.center)
                scene.settle()
                scene.settle()
                assertEquals(AppRoute.Connections, appState.route.value)
                assertNotNull(scene.findExact("New Connection"))
            }
        } finally {
            viewModel.close()
        }
    }
}

private val publicOrdersTable =
    TableInfo(
        schema = "public",
        name = "orders",
        columns = listOf(ColumnInfo("id", "bigint", nullable = false, isIndexed = true)),
        indexes = emptyList(),
    )

private val reportingEventsTable =
    TableInfo(
        schema = "reporting",
        name = "events",
        columns = listOf(ColumnInfo("id", "bigint", nullable = false, isIndexed = true)),
        indexes = emptyList(),
    )

private class ShellTestService(
    initialSettings: Settings = Settings.default(),
) : FakeSafeDbServiceSupport() {
    var currentSettings = initialSettings
    val savedSettingsHistory = mutableListOf<Settings>()
    var queryGate: CompletableDeferred<Unit>? = null

    val c1 =
        ConnectionDef(
            id = "c1",
            name = "Primary DB",
            dialect = Dialect.Postgres,
            host = "localhost",
            port = 5432,
            database = "app1",
            username = "reader",
        )
    private val c2 =
        ConnectionDef(
            id = "c2",
            name = "Analytics DB",
            dialect = Dialect.Postgres,
            host = "localhost",
            port = 5432,
            database = "app2",
            username = "reader",
        )

    private val c2Spec =
        QuerySpec(
            tables = listOf(TableRef("reporting", "events", "t0")),
            columns = emptyList(),
            joins = emptyList(),
            filters = FilterGroup.empty(),
            limit = 50,
        )

    override suspend fun listConnections() = listOf(c1, c2)

    override suspend fun getSettings() = currentSettings

    override suspend fun saveSettings(settings: Settings) {
        currentSettings = settings
        savedSettingsHistory += settings
    }

    override suspend fun getSchema(connectionId: String): Schema =
        when (connectionId) {
            "c1" -> Schema(listOf(publicOrdersTable))
            "c2" -> Schema(listOf(reportingEventsTable))
            else -> throw ConnectionNotFoundException()
        }

    override suspend fun testConnection(def: ConnectionDef, password: String?): String = "ok"

    override suspend fun listSavedQueries(): List<SavedQuery> =
        listOf(
            SavedQuery("sq-missing", "Broken saved query", "c_missing", sampleQuerySpec(), "1"),
        )

    override suspend fun listHistory(): List<HistoryEntry> =
        listOf(
            HistoryEntry(
                id = "h-missing",
                connectionId = "c_missing",
                connectionName = "Deleted DB",
                spec = sampleQuerySpec(),
                rowCount = 5,
                warnings = emptyList(),
                timestamp = "1",
            ),
            HistoryEntry(
                id = "h-ok",
                connectionId = "c2",
                connectionName = "Analytics DB",
                spec = c2Spec,
                rowCount = 12,
                warnings = emptyList(),
                timestamp = "2",
            ),
        )

    override suspend fun runQuery(request: QueryRunRequest): com.safedb.service.QueryRunResult {
        queryGate?.await()
        return queryRunResult(
            QueryResult(
                columns = listOf(ResultColumn("id", "bigint")),
                rows = listOf(listOf(ResultCell.IntegerCell(1L))),
                rowCount = 1,
                truncated = false,
                warnings = emptyList(),
            ),
        )
    }
}

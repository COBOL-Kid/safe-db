package com.safedb.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import com.safedb.AppRoute
import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.HistoryEntry
import com.safedb.model.QueryRiskGate
import com.safedb.model.SavedQuery
import com.safedb.model.Settings
import com.safedb.model.TableRef
import com.safedb.service.FakeSafeDbServiceSupport
import com.safedb.ui.theme.SafeDbTheme
import com.safedb.viewmodel.AppViewModel
import com.safedb.viewmodel.DatabaseReachability
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalComposeUiApi::class, ExperimentalCoroutinesApi::class)
class HomeScreenSavedQueriesTest {
    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun initialLoadingShowsSpinnerUntilConnectionsLoad() {
        val gate = CompletableDeferred<List<ConnectionDef>>()
        val harness = HomeScreenHarness(connectionsGate = gate)
        try {
            withHomeScreen(harness.viewModel) { scene ->
                assertTrue(harness.viewModel.initialLoading.value)
                assertNull(scene.findExact("Home"))
                assertNull(scene.findByTag("home-guardrail-strip"))

                gate.complete(listOf(homeConnection))
                scene.settle()

                assertNotNull(scene.findExact("Home"))
                assertNotNull(scene.findByTag("home-guardrail-strip"))
            }
        } finally {
            if (!gate.isCompleted) {
                gate.complete(emptyList())
            }
            harness.viewModel.close()
        }
    }

    @Test
    fun savedQueriesSectionShowsNamesAndDeleteControls() {
        val twoTableSpec =
            sampleQuerySpec()
                .copy(
                    tables =
                        listOf(
                            TableRef("public", "orders", "t0"),
                            TableRef("public", "customers", "t1"),
                        ),
                )
        val harness =
            HomeScreenHarness(
                queries =
                    mutableListOf(
                        SavedQuery("q1", "Pending orders", "c1", sampleQuerySpec(), "1"),
                        SavedQuery("q2", "Revenue last 30 days", "c_missing", twoTableSpec, "2"),
                    ),
            )
        try {
            withHomeScreen(harness.viewModel) { scene ->
                assertNotNull(scene.findExact("SAVED QUERIES"))
                assertNotNull(scene.findContaining("Pending orders"))
                assertNotNull(scene.findContaining("Revenue last 30 days"))
                assertNotNull(scene.findContaining("Local MySQL · 1 table"))
                assertNotNull(scene.findContaining("Unknown · 2 tables"))
                assertEquals(2, scene.nodesLabeled("Delete saved query").size)

                assertNotNull(scene.findExact("RECENT RUNS"))
                assertNotNull(scene.findExact("(0)"))
                assertNotNull(scene.findExact("No recent runs yet."))
                assertNull(scene.findExact("View all"))
            }
        } finally {
            harness.viewModel.close()
        }
    }

    @Test
    fun savedQueriesSectionIsHiddenWhenEmpty() {
        val harness = HomeScreenHarness(queries = mutableListOf())
        val navigated = mutableListOf<AppRoute>()
        try {
            withHomeScreen(
                harness.viewModel,
                activeConnectionId = null,
                onNavigate = { navigated += it },
            ) { scene ->
                assertNull(scene.findExact("SAVED QUERIES"))
                assertNull(scene.findExact("Delete saved query"))
                assertNotNull(scene.findExact("Home"))
                assertNotNull(scene.findExact("No queries yet"))
                assertNotNull(
                    scene.findExact(
                        "Select a connection on the left, then launch Builder or SQL to run your first query.",
                    ),
                )
                assertNull(scene.findExact("Build a Query"))
                assertNull(scene.findExact("SQL Editor"))
            }

            withHomeScreen(
                harness.viewModel,
                activeConnectionId = homeConnection.id,
                onNavigate = { navigated += it },
            ) { scene ->
                assertNull(scene.findExact("SAVED QUERIES"))
                assertNull(scene.findExact("Delete saved query"))
                assertNotNull(scene.findExact("No queries yet"))
                assertNotNull(
                    scene.findExact(
                        "Saved queries and recent query runs will appear here once you explore a database.",
                    ),
                )

                scene.click(scene.requireExact("Build a Query").boundsInRoot.center)
                scene.settle()
                scene.click(scene.requireExact("SQL Editor").boundsInRoot.center)
                scene.settle()
                assertEquals(listOf(AppRoute.Builder, AppRoute.Sql), navigated)
            }
        } finally {
            harness.viewModel.close()
        }
    }

    @Test
    fun confirmingDeleteRemovesOnlyThatSavedQuery() {
        val harness = HomeScreenHarness()
        try {
            withHomeScreen(harness.viewModel) { scene ->
                scene.clickActionInTag("saved-query-q1", "Delete saved query")
                scene.settle()
                assertNotNull(scene.findExact("Delete saved query?"))
                assertNotNull(scene.findExact("This saved query will be permanently removed."))
                scene.click(scene.requireExact("Delete").boundsInRoot.center)
                scene.settle()

                assertNull(scene.findContaining("Pending orders"))
                assertNotNull(scene.findContaining("Revenue last 30 days"))
                assertEquals(listOf("q1"), harness.service.deletedIds)
                assertEquals(
                    listOf("q2"),
                    harness.viewModel.savedQueries.queries.value.map { it.id },
                )
            }
        } finally {
            harness.viewModel.close()
        }
    }

    @Test
    fun cancelingDeleteLeavesSavedQueriesUnchanged() {
        val harness = HomeScreenHarness()
        try {
            withHomeScreen(harness.viewModel) { scene ->
                scene.clickActionInTag("saved-query-q1", "Delete saved query")
                scene.settle()
                scene.click(scene.requireExact("Cancel").boundsInRoot.center)
                scene.settle()

                assertNull(scene.findExact("Delete saved query?"))
                assertNotNull(scene.findContaining("Pending orders"))
                assertNotNull(scene.findContaining("Revenue last 30 days"))
                assertTrue(harness.service.deletedIds.isEmpty())
            }
        } finally {
            harness.viewModel.close()
        }
    }

    @Test
    fun failedSavedQueryDeleteShowsErrorBannerAndKeepsQuery() {
        val harness = HomeScreenHarness()
        harness.service.failDelete = true
        try {
            withHomeScreen(harness.viewModel) { scene ->
                scene.clickActionInTag("saved-query-q1", "Delete saved query")
                scene.settle()
                scene.click(scene.requireExact("Delete").boundsInRoot.center)
                scene.settle()

                assertNull(scene.findExact("Delete saved query?"))
                assertNotNull(scene.findContaining("Pending orders"))
                assertNotNull(scene.findContaining("saved query delete failed"))
                assertTrue(harness.service.deletedIds.isEmpty())
            }
        } finally {
            harness.viewModel.close()
        }
    }

    @Test
    fun clickingSavedQueryNameOpensIt() {
        val harness = HomeScreenHarness()
        var opened: SavedQuery? = null
        try {
            withHomeScreen(harness.viewModel, onOpenSavedQuery = { opened = it }) { scene ->
                scene.click(scene.requireContaining("Pending orders").boundsInRoot.center)
                scene.settle()
                assertEquals("q1", opened?.id)
                assertTrue(harness.service.deletedIds.isEmpty())
            }
        } finally {
            harness.viewModel.close()
        }
    }

    @Test
    fun savedQueryConnectionNameUpdatesReactivelyWhenConnectionsChange() {
        val harness = HomeScreenHarness()
        try {
            withHomeScreen(harness.viewModel) { scene ->
                assertNotNull(scene.findContaining("Local MySQL · 1 table"))

                harness.service.connections =
                    listOf(homeConnection.copy(name = "Production Replica"))
                harness.viewModel.connections.refresh()
                scene.settle()

                assertNull(scene.findContaining("Local MySQL · 1 table"))
                assertNotNull(scene.findContaining("Production Replica · 1 table"))
            }
        } finally {
            harness.viewModel.close()
        }
    }

    @Test
    fun savedQueriesSupportThreeLineTitlesWithoutOverlap() {
        val longTitleOne =
            "Quarterly regional order volume breakdown across enterprise North America and EMEA accounts for annual compliance audit review"
        val longTitleThree =
            "Year over year cohort retention and net revenue expansion summary across global enterprise customer segments for annual board compliance reporting and executive forecasting"
        val harness =
            HomeScreenHarness(
                queries =
                    mutableListOf(
                        SavedQuery("q1", longTitleOne, "c1", sampleQuerySpec(), "1"),
                        SavedQuery("q2", "Short query", "c1", sampleQuerySpec(), "2"),
                        SavedQuery("q3", longTitleThree, "c1", sampleQuerySpec(), "3"),
                    ),
            )
        try {
            withHomeScreen(harness.viewModel, width = 1000, height = 900) { scene ->
                val row1 = scene.requireByTag("saved-query-q1")
                val row2 = scene.requireByTag("saved-query-q2")
                val row3 = scene.requireByTag("saved-query-q3")
                assertTrue(row1.isInsideWindow(1000, 900))
                assertTrue(row2.isInsideWindow(1000, 900))
                assertTrue(row3.isInsideWindow(1000, 900))
                assertEquals(3, scene.nodesLabeled("Delete saved query").size)
                assertTrue(
                    row1.boundsInRoot.bottom <= row2.boundsInRoot.top + 1f,
                    "Row 1 overlapped row 2: ${row1.boundsInRoot} vs ${row2.boundsInRoot}",
                )
                assertTrue(
                    row2.boundsInRoot.bottom <= row3.boundsInRoot.top + 1f,
                    "Row 2 overlapped row 3: ${row2.boundsInRoot} vs ${row3.boundsInRoot}",
                )
                assertTrue(
                    row3.boundsInRoot.height > row2.boundsInRoot.height + 16f,
                    "Multi-line title row should expand taller than single-line row: ${row3.boundsInRoot} vs ${row2.boundsInRoot}",
                )
                scene.assertNoHorizontalOverflow(1000)
            }
        } finally {
            harness.viewModel.close()
        }
    }

    @Test
    fun wideLayoutSplitsConnectionsLeftOfActivityWithoutOverflow() {
        val harness = HomeScreenHarness()
        try {
            withHomeScreen(
                harness.viewModel,
                width = 1000,
                height = 900,
                activeConnectionId = "c1",
            ) { scene ->
                val connRow = scene.requireByTag("home-connection-c1")
                val savedRow = scene.requireByTag("saved-query-q1")
                assertTrue(
                    connRow.boundsInRoot.right <= savedRow.boundsInRoot.left + 1f,
                    "Connections pane should sit left of Activity pane: ${connRow.boundsInRoot} vs ${savedRow.boundsInRoot}",
                )
                assertTrue(connRow.isInsideWindow(1000, 900))
                assertTrue(savedRow.isInsideWindow(1000, 900))
                scene.assertNoHorizontalOverflow(1000)
            }
        } finally {
            harness.viewModel.close()
        }
    }

    @Test
    fun narrowLayoutStacksConnectionsAboveActivityWithoutHorizontalOverflow() {
        val history =
            listOf(
                HistoryEntry(
                    id = "h1",
                    connectionId = "c1",
                    connectionName = "Local MySQL",
                    spec = sampleQuerySpec(),
                    rowCount = 42,
                    warnings = emptyList(),
                    timestamp = "1719410000",
                ),
            )
        val harness =
            HomeScreenHarness(
                queries =
                    mutableListOf(
                        SavedQuery("q1", "First saved query", "c1", sampleQuerySpec(), "1"),
                        SavedQuery("q2", "Second saved query", "c1", sampleQuerySpec(), "2"),
                        SavedQuery("q3", "Third saved query", "c1", sampleQuerySpec(), "3"),
                    ),
                history = history,
                settings = Settings(defaultConnectionId = "c1"),
            )
        try {
            withHomeScreen(
                harness.viewModel,
                width = 600,
                height = 900,
                activeConnectionId = "c1",
                reachability = DatabaseReachability.Connected,
            ) { scene ->
                val connRow = scene.requireByTag("home-connection-c1")
                val card1 = scene.requireByTag("saved-query-q1")
                val card2 = scene.requireByTag("saved-query-q2")
                val card3 = scene.requireByTag("saved-query-q3")
                val historyRow = scene.requireByTag("home-history-h1")
                assertTrue(connRow.boundsInRoot.bottom <= card1.boundsInRoot.top + 1f)
                assertTrue(card1.boundsInRoot.bottom <= card2.boundsInRoot.top + 1f)
                assertTrue(card2.boundsInRoot.bottom <= card3.boundsInRoot.top + 1f)
                assertTrue(card3.boundsInRoot.bottom <= historyRow.boundsInRoot.top + 1f)
                assertTrue(card3.isInsideWindow(600, 900))
                assertTrue(historyRow.isInsideWindow(600, 900))
                assertEquals(3, scene.nodesLabeled("Delete saved query").size)
                scene.assertNoHorizontalOverflow(600)
            }
        } finally {
            harness.viewModel.close()
        }
    }

    @Test
    fun queryRestoreErrorBannerDisplaysAndDismisses() {
        val harness = HomeScreenHarness()
        try {
            harness.viewModel.restoreQueryForConnection("missing", sampleQuerySpec())
            withHomeScreen(harness.viewModel) { scene ->
                assertNotNull(scene.findContaining("Could not restore query"))
                scene.click(scene.requireExact("Dismiss").boundsInRoot.center)
                scene.settle()

                assertNull(harness.viewModel.queryRestoreError.value)
                assertNull(scene.findContaining("Could not restore query"))
            }
        } finally {
            harness.viewModel.close()
        }
    }

    @Test
    fun guardrailStripReflectsActiveConnectionSettingsAndOpensSettings() {
        assertEquals("Cautious", homeRiskGateLabel(QueryRiskGate.Cautious))
        assertEquals("Standard", homeRiskGateLabel(QueryRiskGate.Standard))
        assertEquals("Flexible", homeRiskGateLabel(QueryRiskGate.Flexible))
        assertEquals("Off", homeRiskGateLabel(QueryRiskGate.Disabled))
        assertEquals("Unknown", connectionName(listOf(homeConnection), "missing"))

        val inactiveHarness = HomeScreenHarness()
        try {
            withHomeScreen(inactiveHarness.viewModel, activeConnectionId = null) { scene ->
                val strip = scene.requireByTag("home-guardrail-strip")
                assertNotNull(strip)
                assertNotNull(scene.findExact("No active connection"))
                assertNotNull(scene.findExact("Read-only"))
                assertNotNull(scene.findExact("10s timeout"))
                assertNotNull(scene.findExact("Standard"))
            }
        } finally {
            inactiveHarness.viewModel.close()
        }

        val activeHarness =
            HomeScreenHarness(
                settings =
                    Settings(
                        queryTimeoutSeconds = 25,
                        queryRiskGate = QueryRiskGate.Disabled,
                    ),
            )
        var settingsOpened = 0
        var reachability by mutableStateOf(DatabaseReachability.Disconnected)
        try {
            withHomeScreen(
                activeHarness.viewModel,
                activeConnectionId = "c1",
                reachabilityProvider = { reachability },
                onOpenSettings = { settingsOpened++ },
            ) { scene ->
                assertNotNull(scene.findExact("Local MySQL · Not connected"))
                assertNotNull(scene.findExact("25s timeout"))
                assertNotNull(scene.findExact("Off"))

                reachability = DatabaseReachability.Checking
                scene.settle()
                assertNotNull(scene.findExact("Local MySQL · Checking…"))

                reachability = DatabaseReachability.Connected
                scene.settle()
                assertNotNull(scene.findExact("Local MySQL · Connected"))

                scene.click(scene.requireExact("Settings").boundsInRoot.center)
                scene.settle()
                assertEquals(1, settingsOpened)
            }
        } finally {
            activeHarness.viewModel.close()
        }
    }

    @Test
    fun connectionsPaneShowsLaunchActionsOnlyOnActiveRow() {
        val harness =
            HomeScreenHarness(
                connections = listOf(homeConnection, secondaryConnection),
                settings = Settings(defaultConnectionId = "c2"),
            )
        val selections = mutableListOf<Pair<String, AppRoute?>>()
        val navigated = mutableListOf<AppRoute>()
        var newConnClicks = 0
        try {
            withHomeScreen(
                harness.viewModel,
                activeConnectionId = null,
                onNavigate = { navigated += it },
                onNewConnection = { newConnClicks++ },
                onSelectConnection = { conn, route -> selections += conn.id to route },
            ) { scene ->
                assertNotNull(scene.findExact("Select a database or pick up a query."))
                assertNotNull(scene.findExact("CONNECTIONS"))
                assertNotNull(scene.findExact("(2)"))
                assertNotNull(scene.findExact("Manage"))
                val c1Label = scene.requireByTag("home-connection-c1").label()
                val c2Label = scene.requireByTag("home-connection-c2").label()
                assertTrue(c1Label.contains("MY"))
                assertTrue(c1Label.contains("MySQL · safedb_test · localhost:3306"))
                assertTrue(!c1Label.contains("Default"))
                assertTrue(c2Label.contains("PG"))
                assertTrue(c2Label.contains("PostgreSQL · acme_prod · replica.internal:5432"))
                assertTrue(c2Label.contains("Default"))
                assertNotNull(
                    scene.findExact("Select a connection to launch Builder, SQL, or Map."),
                )
                assertEquals(
                    2,
                    scene.allSemanticsNodes(useUnmergedTree = true).count {
                        it.label() == "Select"
                    },
                )
                assertTrue(scene.nodesLabeled("Builder").isEmpty())
                assertTrue(scene.nodesLabeled("SQL").isEmpty())
                assertTrue(scene.nodesLabeled("Map").isEmpty())

                scene.click(scene.requireExact("Manage").boundsInRoot.center)
                scene.settle()
                assertEquals(listOf(AppRoute.Connections), navigated)

                scene.click(scene.requireExact("+ New Connection").boundsInRoot.center)
                scene.settle()
                assertEquals(1, newConnClicks)

                scene.click(scene.requireByTag("home-connection-c2").boundsInRoot.center)
                scene.settle()
                assertEquals(listOf<Pair<String, AppRoute?>>("c2" to null), selections)
            }

            selections.clear()
            withHomeScreen(
                harness.viewModel,
                activeConnectionId = "c1",
                reachability = DatabaseReachability.Connected,
                onSelectConnection = { conn, route -> selections += conn.id to route },
            ) { scene ->
                assertNotNull(scene.findExact("MySQL · safedb_test"))
                assertNull(scene.findExact("Select a connection to launch Builder, SQL, or Map."))
                assertTrue(scene.requireByTag("home-connection-c1").label().contains("Active"))
                assertTrue(!scene.requireByTag("home-connection-c2").label().contains("Active"))
                assertEquals(
                    1,
                    scene.allSemanticsNodes(useUnmergedTree = true).count {
                        it.label() == "Select"
                    },
                )
                assertEquals(1, scene.nodesLabeled("Builder").size)
                assertEquals(1, scene.nodesLabeled("SQL").size)
                assertEquals(1, scene.nodesLabeled("Map").size)

                scene.clickActionInTag("home-connection-c1", "Builder")
                scene.settle()
                scene.clickActionInTag("home-connection-c1", "SQL")
                scene.settle()
                scene.clickActionInTag("home-connection-c1", "Map")
                scene.settle()
                assertEquals(
                    listOf<Pair<String, AppRoute?>>(
                        "c1" to AppRoute.Builder,
                        "c1" to AppRoute.Sql,
                        "c1" to AppRoute.Map,
                    ),
                    selections,
                )
            }
        } finally {
            harness.viewModel.close()
        }
    }

    @Test
    fun emptyConnectionsStateShowsNewConnectionCta() {
        val harness = HomeScreenHarness(connections = emptyList(), queries = mutableListOf())
        var newConnClicks = 0
        try {
            withHomeScreen(harness.viewModel, onNewConnection = { newConnClicks++ }) { scene ->
                assertNotNull(scene.findExact("Connect a database to begin exploring safely."))
                assertNull(scene.findExact("Manage"))
                assertNotNull(scene.findExact("No databases connected"))
                assertNotNull(
                    scene.findExact(
                        "Connect a database first, then build or write your first read-only query.",
                    ),
                )
                assertNull(scene.findExact("Build a Query"))
                assertNull(scene.findExact("SQL Editor"))

                assertEquals(1, scene.nodesLabeled("+ New Connection").size)
                scene.click(scene.requireExact("+ New Connection").boundsInRoot.center)
                scene.settle()
                assertEquals(1, newConnClicks)
            }
        } finally {
            harness.viewModel.close()
        }
    }

    @Test
    fun recentRunsDisplaysCappedEntriesReopensAndNavigatesToHistory() {
        val entries =
            (1..10).map { i ->
                HistoryEntry(
                    id = "h$i",
                    connectionId = "c1",
                    connectionName = "Local MySQL",
                    spec = sampleQuerySpec(),
                    rowCount = if (i == 2) 0 else 80 + i,
                    warnings = emptyList(),
                    error = if (i == 2) "Join on non-indexed column rejected" else null,
                    timestamp = (1_719_410_000L - i * 60L).toString(),
                )
            }
        val harness = HomeScreenHarness(queries = mutableListOf(), history = entries)
        var reopened: HistoryEntry? = null
        var navigatedTo: AppRoute? = null
        try {
            withHomeScreen(
                harness.viewModel,
                onOpenHistoryEntry = { reopened = it },
                onNavigate = { navigatedTo = it },
            ) { scene ->
                assertNull(scene.findExact("SAVED QUERIES"))
                assertNull(scene.findExact("No queries yet"))
                assertNotNull(scene.findExact("RECENT RUNS"))
                assertNotNull(scene.findExact("(8)"))
                assertNotNull(scene.findByTag("home-history-h1"))
                assertNotNull(scene.findByTag("home-history-h8"))
                assertNull(scene.findByTag("home-history-h9"))
                assertNull(scene.findByTag("home-history-h10"))
                assertNotNull(scene.findContaining("81 rows"))
                assertNotNull(scene.findContaining("failed"))
                assertNotNull(scene.findContaining("Join on non-indexed column rejected"))
                assertNotNull(scene.findContaining("orders · limit 100"))

                scene.click(scene.requireByTag("home-history-h1").boundsInRoot.center)
                scene.settle()
                assertEquals("h1", reopened?.id)

                scene.click(scene.requireExact("View all").boundsInRoot.center)
                scene.settle()
                assertEquals(AppRoute.History, navigatedTo)
            }
        } finally {
            harness.viewModel.close()
        }
    }
}

private class HomeScreenHarness(
    queries: MutableList<SavedQuery> =
        mutableListOf(
            SavedQuery("q1", "Pending orders", "c1", sampleQuerySpec(), "1"),
            SavedQuery("q2", "Revenue last 30 days", "c1", sampleQuerySpec(), "2"),
        ),
    connections: List<ConnectionDef> = listOf(homeConnection),
    history: List<HistoryEntry> = emptyList(),
    settings: Settings = Settings(),
    connectionsGate: CompletableDeferred<List<ConnectionDef>>? = null,
) {
    val service = HomeScreenService(queries, connections, history, settings, connectionsGate)
    val viewModel = AppViewModel(service, Dispatchers.Unconfined, Dispatchers.Unconfined)
}

private class HomeScreenService(
    private val queries: MutableList<SavedQuery>,
    var connections: List<ConnectionDef>,
    private val history: List<HistoryEntry>,
    private val settings: Settings,
    private val connectionsGate: CompletableDeferred<List<ConnectionDef>>? = null,
) : FakeSafeDbServiceSupport() {
    val deletedIds = mutableListOf<String>()
    var failDelete: Boolean = false

    override suspend fun listConnections() = connectionsGate?.await() ?: connections

    override suspend fun listSavedQueries() = queries.toList()

    override suspend fun listHistory() = history

    override suspend fun getSettings() = settings

    override suspend fun deleteSavedQuery(id: String) {
        if (failDelete) {
            error("saved query delete failed")
        }
        deletedIds += id
        queries.removeAll { it.id == id }
    }
}

private fun withHomeScreen(
    viewModel: AppViewModel,
    width: Int = 1000,
    height: Int = 900,
    activeConnectionId: String? = null,
    reachability: DatabaseReachability = DatabaseReachability.Disconnected,
    reachabilityProvider: () -> DatabaseReachability = { reachability },
    queryRestoreError: String? = null,
    onNavigate: (AppRoute) -> Unit = {},
    onNewConnection: () -> Unit = {},
    onSelectConnection: (ConnectionDef, AppRoute?) -> Unit = { _, _ -> },
    onOpenSavedQuery: (SavedQuery) -> Unit = {},
    onOpenHistoryEntry: (HistoryEntry) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    body: (ImageComposeScene) -> Unit,
) {
    withComposeScene(
        width = width,
        height = height,
        content = {
            SafeDbTheme(isDark = false) {
                HomeScreen(
                    viewModel = viewModel,
                    onNavigate = onNavigate,
                    onNewConnection = onNewConnection,
                    onOpenSavedQuery = onOpenSavedQuery,
                    activeConnectionId = activeConnectionId,
                    reachability = reachabilityProvider(),
                    onSelectConnection = onSelectConnection,
                    onOpenHistoryEntry = onOpenHistoryEntry,
                    onOpenSettings = onOpenSettings,
                    queryRestoreError = queryRestoreError,
                )
            }
        },
        body = body,
    )
}

private val homeConnection =
    ConnectionDef(
        id = "c1",
        name = "Local MySQL",
        dialect = Dialect.MySql,
        host = "localhost",
        port = 3306,
        database = "safedb_test",
        username = "root",
    )

private val secondaryConnection =
    ConnectionDef(
        id = "c2",
        name = "Production Replica",
        dialect = Dialect.Postgres,
        host = "replica.internal",
        port = 5432,
        database = "acme_prod",
        username = "readonly",
    )

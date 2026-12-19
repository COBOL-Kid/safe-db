package com.safedb.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.safedb.APP_DEFAULT_WINDOW_HEIGHT_DP
import com.safedb.APP_DEFAULT_WINDOW_WIDTH_DP
import com.safedb.APP_MIN_WINDOW_HEIGHT_PX
import com.safedb.APP_MIN_WINDOW_WIDTH_PX
import com.safedb.AppRoute
import com.safedb.AppState
import com.safedb.SchemaSelectionIntent
import com.safedb.SchemaSelectionSource
import com.safedb.model.ColumnInfo
import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.QueryResult
import com.safedb.model.ResultCell
import com.safedb.model.ResultColumn
import com.safedb.model.Schema
import com.safedb.model.TableInfo
import com.safedb.service.FakeSafeDbServiceSupport
import com.safedb.service.QueryRunRequest
import com.safedb.ui.theme.SafeDbTheme
import com.safedb.viewmodel.AppViewModel
import com.safedb.viewmodel.queryRunResult
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalComposeUiApi::class, ExperimentalCoroutinesApi::class)
class SqlChromeLayoutTest {
    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun sqlHeaderRunStaysReadableAtTheMinimumWindow() {
        listOf(true, false).forEach { sidebarExpanded ->
            withSqlChrome(
                width = APP_MIN_WINDOW_WIDTH_PX,
                height = APP_MIN_WINDOW_HEIGHT_PX,
                sidebarExpanded = sidebarExpanded,
            ) { scene ->
                val run = scene.requireExact("Run")
                val connection = scene.requireExact("Local Postgres")
                val schema = scene.requireExact("public")
                assertTrue(
                    run.boundsInRoot.width >= 40f && run.boundsInRoot.height <= 48f,
                    "Run stacked at sidebarExpanded=$sidebarExpanded: ${run.boundsInRoot}",
                )
                assertTrue(
                    connection.boundsInRoot.width >= 90f && connection.boundsInRoot.height <= 48f,
                    "connection stacked at sidebarExpanded=$sidebarExpanded: ${connection.boundsInRoot}",
                )
                assertTrue(
                    schema.boundsInRoot.height <= 48f,
                    "schema stacked at sidebarExpanded=$sidebarExpanded: ${schema.boundsInRoot}",
                )
                assertNotNull(scene.findExact("SQL"))
                assertNotNull(scene.findContaining("safedb_gui_test"))
                assertTrue(
                    run.boundsInRoot.bottom < APP_MIN_WINDOW_HEIGHT_PX * 0.45f,
                    "header consumed the editor at sidebarExpanded=$sidebarExpanded: ${run.boundsInRoot}",
                )
            }
        }
    }

    @Test
    fun sqlHeaderRunStaysReadableAtDefaultWidth() {
        listOf(true, false).forEach { sidebarExpanded ->
            withSqlChrome(
                width = APP_DEFAULT_WINDOW_WIDTH_DP,
                height = APP_DEFAULT_WINDOW_HEIGHT_DP,
                sidebarExpanded = sidebarExpanded,
            ) { scene ->
                val run = scene.requireExact("Run")
                assertTrue(
                    run.boundsInRoot.width >= 40f && run.boundsInRoot.height <= 48f,
                    "Run stacked at default width sidebarExpanded=$sidebarExpanded: ${run.boundsInRoot}",
                )
                assertNotNull(scene.findExact("Local Postgres"))
                assertNotNull(scene.findExact("public"))
            }
        }
    }

    @Test
    fun runAtMinimumWidthStillExecutesASqlQuery() {
        var ran = false
        withSqlChrome(
            width = APP_MIN_WINDOW_WIDTH_PX,
            height = APP_MIN_WINDOW_HEIGHT_PX,
            sidebarExpanded = true,
            service = SqlChromeService(onRun = { ran = true }),
        ) { scene ->
            scene.click(scene.requireExact("Run").boundsInRoot.center)
            scene.settle()
            assertTrue(ran, "Run did not execute the SQL query")
            assertNotNull(scene.findContaining("15 rows"))
        }
    }

    @Test
    fun sqlRouteWithoutConnectionShowsChooseDatabaseEmptyState() {
        val service = FakeSafeDbServiceSupport()
        val viewModel = AppViewModel(service, Dispatchers.Unconfined, Dispatchers.Unconfined)
        val appState = AppState()
        try {
            appState.navigate(AppRoute.Sql)
            withComposeScene(
                width = 1000,
                height = 900,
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
                assertNotNull(scene.findExact("Choose a database to query"))
                assertNotNull(scene.findExact("Open Connections"))
                assertNull(
                    scene.findExact("Select a saved connection to write a SELECT against it."),
                )
                assertNull(
                    scene.findExact(
                        "Write a SELECT; it runs through the same limits and risk checks",
                    ),
                )
            }
        } finally {
            viewModel.close()
        }
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun completionPopupDismissesOnOutsideClicksWithoutStealingInsideOrPopupClicks() {
        var ran = false
        val service = SqlChromeService(onRun = { ran = true })
        val viewModel = AppViewModel(service, Dispatchers.Unconfined, Dispatchers.Unconfined)
        val appState = AppState()
        try {
            val selection = SchemaSelectionIntent("public", SchemaSelectionSource.User)
            appState.setActiveConnection("c-pg", selection)
            appState.navigate(AppRoute.Sql)
            viewModel.schema.load("c-pg", selection = selection) { loaded ->
                if (loaded) {
                    viewModel.sqlEditor.onTextChanged(
                        TextFieldValue("SELECT id FROM ", TextRange(15)),
                    )
                }
            }
            withComposeScene(
                width = 1000,
                height = 700,
                content = {
                    SafeDbTheme(isDark = false) {
                        val activeConnectionId by appState.activeConnectionId.collectAsState()
                        val connections by viewModel.connections.connections.collectAsState()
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
                scene.settle()
                val editor = scene.requireContaining("SELECT id FROM ")
                editor.config[SemanticsActions.RequestFocus].action!!.invoke()
                scene.settle()
                scene.sendKeyEvent(
                    KeyEvent(Key.Spacebar, KeyEventType.KeyDown, isCtrlPressed = true),
                )
                scene.settle()
                assertNotNull(scene.findContaining("T, customers"))

                // Clicking inside empty space to the right of "SELECT id FROM " keeps the caret at
                // index 15 and does not falsely trigger outside-press dismissal across the Sidebar.
                val editorBounds = scene.requireContaining("SELECT id FROM ").boundsInRoot
                scene.click(Offset(editorBounds.right - 20f, editorBounds.top + 20f))
                scene.settle()
                assertNotNull(scene.findContaining("T, customers"))

                // Clicking non-focusable empty results area dismisses popup.
                scene.click(scene.requireExact("No results yet").boundsInRoot.center)
                scene.settle()
                assertNull(scene.findContaining("T, customers"))

                // Re-open and click non-focusable header title -> dismisses popup.
                editor.config[SemanticsActions.RequestFocus].action!!.invoke()
                scene.settle()
                scene.sendKeyEvent(
                    KeyEvent(Key.Spacebar, KeyEventType.KeyDown, isCtrlPressed = true),
                )
                scene.settle()
                assertNotNull(scene.findContaining("T, customers"))
                scene.click(scene.requireExact("SQL").boundsInRoot.center)
                scene.settle()
                assertNull(scene.findContaining("T, customers"))

                // Re-open and click popup item -> inserts "customers" and closes popup.
                editor.config[SemanticsActions.RequestFocus].action!!.invoke()
                scene.settle()
                scene.sendKeyEvent(
                    KeyEvent(Key.Spacebar, KeyEventType.KeyDown, isCtrlPressed = true),
                )
                scene.settle()
                scene.click(scene.requireContaining("T, customers").boundsInRoot.center)
                scene.settle()
                assertEquals("SELECT id FROM customers", viewModel.sqlEditor.text.text)
                assertNull(scene.findContaining("T, customers"))

                // Re-open with valid SQL and click Run -> fires on the very first click.
                editor.config[SemanticsActions.RequestFocus].action!!.invoke()
                scene.settle()
                scene.sendKeyEvent(
                    KeyEvent(Key.Spacebar, KeyEventType.KeyDown, isCtrlPressed = true),
                )
                scene.settle()
                assertNotNull(scene.findContaining("T, customers"))
                scene.click(scene.requireExact("Run").boundsInRoot.center)
                scene.settle()
                assertTrue(ran, "Run button should fire on first click while popup is open")
                assertNull(scene.findContaining("T, customers"))
            }
        } finally {
            viewModel.close()
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun withSqlChrome(
    width: Int,
    height: Int,
    sidebarExpanded: Boolean,
    service: SqlChromeService = SqlChromeService(),
    body: (ImageComposeScene) -> Unit,
) {
    val viewModel = AppViewModel(service, Dispatchers.Unconfined, Dispatchers.Unconfined)
    val appState = AppState()
    try {
        val selection = SchemaSelectionIntent("public", SchemaSelectionSource.User)
        appState.setActiveConnection("c-pg", selection)
        appState.navigate(AppRoute.Sql)
        viewModel.schema.load("c-pg", selection = selection) { loaded ->
            if (loaded) {
                viewModel.sqlEditor.onTextChanged(
                    TextFieldValue("SELECT id, full_name FROM customers LIMIT 5"),
                )
            }
        }
        withComposeScene(
            width = width,
            height = height,
            content = {
                SafeDbTheme(isDark = false) {
                    val activeConnectionId by appState.activeConnectionId.collectAsState()
                    val connections by viewModel.connections.connections.collectAsState()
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
                        sidebarCollapsed = !sidebarExpanded,
                        onSidebarCollapsedChange = {},
                    )
                }
            },
            body = body,
        )
    } finally {
        viewModel.close()
    }
}

private class SqlChromeService(private val onRun: () -> Unit = {}) : FakeSafeDbServiceSupport() {
    override suspend fun listConnections() = listOf(localPostgres)

    override suspend fun getSchema(connectionId: String) = Schema(listOf(customersTable))

    override suspend fun runQuery(request: QueryRunRequest) =
        queryRunResult(
                QueryResult(
                    columns =
                        listOf(ResultColumn("id", "bigint"), ResultColumn("full_name", "varchar")),
                    rows =
                        listOf(
                            listOf(ResultCell.IntegerCell(1L), ResultCell.text("alice")),
                            listOf(ResultCell.IntegerCell(2L), ResultCell.text("bob")),
                        ),
                    rowCount = 15,
                    truncated = false,
                    warnings = emptyList(),
                ),
            )
            .also { onRun() }
}

private val localPostgres =
    ConnectionDef(
        id = "c-pg",
        name = "Local Postgres",
        dialect = Dialect.Postgres,
        host = "localhost",
        port = 5432,
        database = "safedb_gui_test",
        username = "safedb",
    )

private val customersTable =
    TableInfo(
        schema = "public",
        name = "customers",
        columns =
            listOf(
                ColumnInfo("id", "bigint", nullable = false, isIndexed = true),
                ColumnInfo("full_name", "varchar", nullable = true),
            ),
        indexes = emptyList(),
    )

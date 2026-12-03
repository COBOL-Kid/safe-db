package com.safedb.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsNode
import com.safedb.SchemaSelectionIntent
import com.safedb.SchemaSelectionSource
import com.safedb.model.ColumnInfo
import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.ForeignKeyInfo
import com.safedb.model.Schema
import com.safedb.model.TableInfo
import com.safedb.service.FakeSafeDbServiceSupport
import com.safedb.ui.theme.SafeDbTheme
import com.safedb.viewmodel.SchemaMapViewModel
import com.safedb.viewmodel.SchemaViewModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

@OptIn(ExperimentalComposeUiApi::class)
class SchemaMapScreenTest {
    @Test
    fun searchResultsShowAllMatchesScrollableWithEllipsisAndSingularLabel() {
        val tables =
            listOf(
                mapTable("a_very_long_table_name_for_map_search_ellipsis_check"),
                mapTable("alpha_id_table"),
                mapTable("beta_id_table"),
                mapTable("gamma_id_table"),
                mapTable("delta_id_table"),
                mapTable("epsilon_id_table"),
                mapTable("eta_id_table"),
                mapTable("zeta_id_table"),
            )
        withSchemaMapScene(tables, width = 1000, height = 700) { scene, mapViewModel ->
            mapViewModel.query = "alpha_id_table"
            scene.settle()
            assertNotNull(scene.findExact("1 matching table"))

            mapViewModel.query = "id"
            scene.settle()
            assertNotNull(scene.findExact("8 matching tables"))

            tables.forEach { table ->
                assertNotNull(
                    scene.findContaining(table.name),
                    "expected match row for ${table.name}",
                )
            }

            val searchCard = scene.requireExact("8 matching tables").parent!!
            val longRow =
                searchCard.allDescendants().first {
                    it.label().contains("a_very_long_table_name_for_map_search_ellipsis_check")
                }
            assertTrue(
                longRow.boundsInRoot.width <= 244f + 0.5f,
                "long match row exceeded card width: ${longRow.boundsInRoot}",
            )
            assertTrue(
                longRow.boundsInRoot.height in 16f..48f,
                "long match row wrapped excessively or was hidden: ${longRow.boundsInRoot}",
            )

            val lastRowBefore =
                searchCard.allDescendants().first { it.label().contains("zeta_id_table") }
            assertEquals(
                0f,
                lastRowBefore.boundsInRoot.height,
                "8th match should be clipped below the 240dp scroll viewport before scrolling",
            )

            val scrollTarget = longRow.boundsInRoot.center
            repeat(12) {
                scene.sendPointerEvent(
                    PointerEventType.Scroll,
                    scrollTarget,
                    scrollDelta = Offset(0f, 8f),
                )
                scene.settle()
            }

            val searchCardAfter = scene.requireExact("8 matching tables").parent!!
            val zetaNodes =
                searchCardAfter.allDescendants().filter { it.label().contains("zeta_id_table") }
            val lastRowAfter = zetaNodes.firstOrNull { it.boundsInRoot.height > 0f }
            assertNotNull(
                lastRowAfter,
                "8th match was not scrolled into view: zetaNodes=${zetaNodes.map { it.boundsInRoot }}, " +
                    "scrollTarget=$scrollTarget, searchCardAfter=${searchCardAfter.boundsInRoot}",
            )

            val panBeforeFocus = mapViewModel.pan
            scene.click(lastRowAfter.boundsInRoot.center)
            scene.settle()
            assertNotEquals(panBeforeFocus, mapViewModel.pan)
        }
    }

    @Test
    fun draggingOuterTableCardAtFitZoomDoesNotShiftSiblingCards() {
        val tables =
            listOf(
                mapTable("t_left"),
                mapTable("t_mid", fkTo = "t_left"),
                mapTable("t_right", fkTo = "t_mid"),
            )
        withSchemaMapScene(tables, width = 960, height = 600) { scene, mapViewModel ->
            val midBefore = scene.requireExact("Move t_mid table").boundsInRoot
            val panBefore = mapViewModel.pan
            val rightStart = scene.requireExact("Move t_right table").boundsInRoot.center

            scene.sendPointerEvent(PointerEventType.Move, rightStart)
            scene.settle()
            scene.sendPointerEvent(
                PointerEventType.Press,
                rightStart,
                button = PointerButton.Primary,
                buttons = PointerButtons(isPrimaryPressed = true),
            )
            scene.settle()
            listOf(30f, 60f, 90f, 120f).forEach { dx ->
                scene.sendPointerEvent(
                    PointerEventType.Move,
                    rightStart + Offset(dx, 0f),
                    buttons = PointerButtons(isPrimaryPressed = true),
                )
                scene.settle()
            }
            scene.sendPointerEvent(
                PointerEventType.Release,
                rightStart + Offset(120f, 0f),
                button = PointerButton.Primary,
            )
            scene.settle()

            assertTrue(
                mapViewModel.offsetFor("public.t_right").x > 50f,
                "expected t_right to move right, got ${mapViewModel.offsetFor("public.t_right")}",
            )
            val midAfter = scene.requireExact("Move t_mid table").boundsInRoot
            assertEquals(midBefore.left, midAfter.left, 0.5f)
            assertEquals(midBefore.top, midAfter.top, 0.5f)
            assertEquals(panBefore, mapViewModel.pan)
        }
    }

    @Test
    fun initialFitAndFitButtonPadTopAndBottomAwayFromZoomControlsAndLegend() {
        val tables =
            listOf(
                mapTable("accounts"),
                mapTable("customers", fkTo = "accounts"),
                mapTable("orders", fkTo = "customers"),
                mapTable("order_items", fkTo = "orders"),
                mapTable("invoices", fkTo = "orders"),
                mapTable("payments", fkTo = "invoices"),
                mapTable("shipments", fkTo = "orders"),
                mapTable("returns", fkTo = "shipments"),
            )
        withSchemaMapScene(tables, width = 960, height = 600) { scene, _ ->
            fun assertClearOfChrome() {
                val zoomControls = scene.requireExact("Fit map to screen").boundsInRoot
                val legend =
                    scene.requireContaining("Hover icons and lines for details").boundsInRoot
                val canvasTop = zoomControls.top - 12f
                tables.forEach { table ->
                    val header = scene.requireExact("Move ${table.name} table").boundsInRoot
                    assertFalse(
                        rectsOverlap(header, zoomControls),
                        "${table.name} header $header overlapped zoom controls $zoomControls",
                    )
                    assertFalse(
                        rectsOverlap(header, legend),
                        "${table.name} header $header overlapped legend $legend",
                    )
                    assertTrue(
                        header.top >= canvasTop + 62f - 1f,
                        "${table.name} header $header entered 62dp top reserve (canvasTop=$canvasTop)",
                    )
                }
            }

            assertClearOfChrome()

            scene.click(scene.requireExact("Fit map to screen").boundsInRoot.center)
            scene.settle()
            assertClearOfChrome()

            scene.click(scene.requireExact("Reset layout").boundsInRoot.center)
            scene.settle()
            assertClearOfChrome()
        }
    }
}

private fun mapTable(name: String, fkTo: String? = null): TableInfo =
    TableInfo(
        schema = "public",
        name = name,
        columns =
            listOfNotNull(
                ColumnInfo("id", "bigint", nullable = false, isIndexed = true),
                fkTo?.let { ColumnInfo("${it}_id", "bigint", nullable = false, isIndexed = true) },
            ),
        indexes = emptyList(),
        foreignKeys =
            fkTo?.let {
                listOf(
                    ForeignKeyInfo(
                        name = "${name}_${it}_fk",
                        columns = listOf("${it}_id"),
                        referencedSchema = "public",
                        referencedTable = it,
                        referencedColumns = listOf("id"),
                    ),
                )
            } ?: emptyList(),
    )

private fun withSchemaMapScene(
    tables: List<TableInfo>,
    width: Int,
    height: Int,
    body: (androidx.compose.ui.ImageComposeScene, SchemaMapViewModel) -> Unit,
) {
    val connection =
        ConnectionDef(
            id = "c-map",
            name = "Map DB",
            dialect = Dialect.Postgres,
            host = "localhost",
            port = 5432,
            database = "safedb_map",
            username = "safedb",
        )
    val service =
        object : FakeSafeDbServiceSupport() {
            override suspend fun listConnections() = listOf(connection)

            override suspend fun getSchema(connectionId: String) = Schema(tables)
        }
    val scope = CoroutineScope(Dispatchers.Unconfined)
    val schemaViewModel = SchemaViewModel(service, scope)
    val mapViewModel = SchemaMapViewModel()
    val selection = SchemaSelectionIntent("public", SchemaSelectionSource.User)
    schemaViewModel.load(connection.id, selection = selection)

    withComposeScene(
        width = width,
        height = height,
        content = {
            SafeDbTheme(isDark = false) {
                SchemaMapScreen(
                    connection = connection,
                    connections = listOf(connection),
                    mapViewModel = mapViewModel,
                    schemaViewModel = schemaViewModel,
                    schemaSelection = selection,
                    schemaHistoryError = null,
                    onConnectionSelected = {},
                    onSchemaSelected = {},
                    onUnavailableSchemaSelection = {},
                    onDismissSchemaHistoryError = {},
                    onRetry = {},
                    onOpenConnections = {},
                )
            }
        },
    ) { scene ->
        scene.settle()
        body(scene, mapViewModel)
    }
}

private fun SemanticsNode.allDescendants(): List<SemanticsNode> = buildList {
    add(this@allDescendants)
    for (child in children) addAll(child.allDescendants())
}

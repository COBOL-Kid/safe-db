package com.safedb.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.safedb.canvas.CANVAS_HEADER_HEIGHT
import com.safedb.canvas.CANVAS_RESIZE_FOOTER_HEIGHT
import com.safedb.canvas.CanvasPoint
import com.safedb.canvas.CanvasTableLike
import com.safedb.canvas.routeJoinEdge
import com.safedb.canvas.tableBounds
import com.safedb.model.ColumnInfo
import com.safedb.model.FilterLiteral
import com.safedb.model.FilterOp
import com.safedb.model.FilterSpec
import com.safedb.model.FilterValue
import com.safedb.model.ForeignKeyInfo
import com.safedb.model.LiteralKind
import com.safedb.model.Schema
import com.safedb.model.TableInfo
import com.safedb.service.FakeSafeDbServiceSupport
import com.safedb.ui.theme.SafeDbTheme
import com.safedb.viewmodel.CanvasTable
import com.safedb.viewmodel.QueryViewModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

@OptIn(ExperimentalComposeUiApi::class)
class CanvasInteractionTest {
    @Test
    fun horizontalScrollbarDragWinsOverUnderlyingSuggestedJoin() {
        val viewModel = suggestedJoinViewModel()
        viewModel.moveTable("t0", 0f, 360f)
        viewModel.moveTable("t1", 360f, 360f)

        ImageComposeScene(width = 800, height = 500, density = Density(1f)) {
                SafeDbTheme(isDark = false) { Canvas(viewModel) }
            }
            .use { scene ->
                scene.render(0L)
                scene.drag(Offset(250f, 431f), Offset(330f, 431f))
                scene.render(100_000_000L)
            }

        assertTrue(viewModel.canvasViewport.pan.x < 0f)
        assertEquals(0f, viewModel.canvasViewport.pan.y)
        assertTrue(viewModel.joins.isEmpty())
    }

    @Test
    fun verticalScrollbarDragWinsOverUnderlyingSuggestedJoin() {
        val viewModel = suggestedJoinViewModel()
        viewModel.moveTable("t0", 540f, 0f)
        viewModel.moveTable("t1", 540f, 300f)

        ImageComposeScene(width = 800, height = 500, density = Density(1f)) {
                SafeDbTheme(isDark = false) { Canvas(viewModel) }
            }
            .use { scene ->
                scene.render(0L)
                scene.drag(Offset(796f, 80f), Offset(796f, 160f))
                scene.render(100_000_000L)
            }

        assertEquals(0f, viewModel.canvasViewport.pan.x)
        assertTrue(viewModel.canvasViewport.pan.y < 0f)
        assertTrue(viewModel.joins.isEmpty())
    }

    @Test
    fun clickingIndexedColumnsCreatesAJoin() {
        val viewModel =
            QueryViewModel(CanvasInteractionService, CoroutineScope(Dispatchers.Unconfined))
        viewModel.addTable(indexedTable("orders", "customer_id"))
        viewModel.addTable(indexedTable("customers", "id"))
        viewModel.moveTable("t1", 360f, 0f)

        ImageComposeScene(width = 800, height = 500, density = Density(1f)) {
                SafeDbTheme(isDark = false) { Canvas(viewModel) }
            }
            .use { scene ->
                scene.render(0L)
                scene.click(
                    scene
                        .requireExact(joinActionDescription("customer_id", selectingTarget = false))
                        .boundsInRoot
                        .center,
                )
                scene.render(100_000_000L)
                scene.click(
                    scene
                        .requireExact(joinActionDescription("id", selectingTarget = true))
                        .boundsInRoot
                        .center,
                )
                scene.render(200_000_000L)
            }

        assertEquals(1, viewModel.joins.size)
        assertEquals(Offset.Zero, viewModel.canvasViewport.pan)
        assertEquals("customer_id", viewModel.joins.single().leftColumn)
        assertEquals("id", viewModel.joins.single().rightColumn)
    }

    @Test
    fun tableCardScrollbarDragScrollsColumns() {
        val viewModel =
            QueryViewModel(CanvasInteractionService, CoroutineScope(Dispatchers.Unconfined))
        viewModel.addTable(wideTable("orders", columnCount = 16))
        val canvasTable = viewModel.canvasTables.single()
        val fieldScrollState = ScrollState(0)

        ImageComposeScene(width = 300, height = 280, density = Density(1f)) {
                SafeDbTheme(isDark = false) {
                    TableCard(
                        canvasTable = canvasTable,
                        queryViewModel = viewModel,
                        fieldScrollState = fieldScrollState,
                        onStartDrag = {},
                        onDragTable = {},
                        onStartJoin = {},
                        onDragJoin = {},
                        onJoinClick = {},
                        onJoinTargetClick = { _, _ -> },
                        onStartResize = {},
                        onResizeTable = {},
                        onEndGesture = {},
                    )
                }
            }
            .use { scene ->
                scene.render(0L)
                assertTrue(fieldScrollState.maxValue > 0)
                assertEquals(0, fieldScrollState.value)
                val scrollbar = scrollbarCenter(canvasTable)
                scene.drag(scrollbar, scrollbar + Offset(0f, 40f))
                scene.render(100_000_000L)
            }

        assertTrue(fieldScrollState.value > 0)
    }

    @Test
    fun clickingIndexedColumnsCreatesAJoinWhenZoomed() {
        val viewModel =
            QueryViewModel(CanvasInteractionService, CoroutineScope(Dispatchers.Unconfined))
        viewModel.addTable(indexedTable("orders", "customer_id"))
        viewModel.addTable(indexedTable("customers", "id"))
        viewModel.moveTable("t1", 360f, 0f)
        viewModel.canvasViewport.setZoom(0.5f)

        ImageComposeScene(width = 800, height = 500, density = Density(1f)) {
                SafeDbTheme(isDark = false) { Canvas(viewModel) }
            }
            .use { scene ->
                scene.render(0L)
                scene.click(
                    scene
                        .requireExact(joinActionDescription("customer_id", selectingTarget = false))
                        .boundsInRoot
                        .center,
                )
                scene.render(100_000_000L)
                scene.click(
                    scene
                        .requireExact(joinActionDescription("id", selectingTarget = true))
                        .boundsInRoot
                        .center,
                )
                scene.render(200_000_000L)
            }

        assertEquals(1, viewModel.joins.size)
        assertEquals(Offset.Zero, viewModel.canvasViewport.pan)
    }

    @Test
    fun clickingSuggestedRelationshipCreatesAJoin() {
        val viewModel =
            QueryViewModel(CanvasInteractionService, CoroutineScope(Dispatchers.Unconfined))
        viewModel.addTable(
            indexedTable(
                "orders",
                "customer_id",
                referencedTable = "customers",
                referencedColumn = "id",
            ),
        )
        viewModel.addTable(indexedTable("customers", "id"))
        viewModel.moveTable("t1", 360f, 0f)
        val tables =
            viewModel.canvasTables.map { table ->
                CanvasTableLike(
                    alias = table.alias,
                    x = table.x,
                    y = table.y,
                    width = table.width,
                    height = table.height,
                    tableInfo = table.tableInfo,
                )
            }
        val edge =
            checkNotNull(
                routeJoinEdge(
                    tables[0],
                    "customer_id",
                    tables[1],
                    "id",
                    allTables = tables,
                ),
            )
        val segment =
            edge.points
                .zipWithNext()
                .filter { (start, end) ->
                    val midpoint =
                        CanvasPoint(
                            (start.x + end.x) / 2f,
                            (start.y + end.y) / 2f,
                        )
                    midpoint.x >= 0f &&
                        midpoint.y >= 0f &&
                        tables.none { tableBounds(it).contains(midpoint) }
                }
                .maxBy { (start, end) ->
                    (end.x - start.x) * (end.x - start.x) + (end.y - start.y) * (end.y - start.y)
                }
        val click =
            Offset(
                (segment.first.x + segment.second.x) / 2f,
                (segment.first.y + segment.second.y) / 2f,
            )

        ImageComposeScene(width = 800, height = 500, density = Density(1f)) {
                SafeDbTheme(isDark = false) { Canvas(viewModel) }
            }
            .use { scene ->
                scene.render(0L)
                scene.clickWithMotion(click.x, click.y)
                scene.render(100_000_000L)
            }

        assertEquals(1, viewModel.joins.size)
        assertEquals(Offset.Zero, viewModel.canvasViewport.pan)
    }

    @Test
    fun clickingSuggestedRelationshipCreatesAJoinAtRetinaDensityWithBuilderInset() {
        val density = Density(2f)
        val inset = 96.dp
        val insetPx = with(density) { inset.toPx() }
        val viewModel =
            QueryViewModel(CanvasInteractionService, CoroutineScope(Dispatchers.Unconfined))
        viewModel.addTable(
            indexedTable(
                "order_items",
                "order_id",
                referencedTable = "orders",
                referencedColumn = "id",
            ),
        )
        viewModel.addTable(indexedTable("orders", "id"))
        viewModel.moveTable("t0", 15f, 5f)
        viewModel.moveTable("t1", 763f, -74f)
        val tables =
            viewModel.canvasTables.map { table ->
                CanvasTableLike(
                    alias = table.alias,
                    x = table.x,
                    y = table.y,
                    width = with(density) { table.width.dp.toPx() },
                    height = with(density) { table.height.dp.toPx() },
                    layoutScale = density.density,
                    tableInfo = table.tableInfo,
                )
            }
        val edge =
            checkNotNull(
                routeJoinEdge(
                    tables[0],
                    "order_id",
                    tables[1],
                    "id",
                    allTables = tables,
                ),
            )
        val segment =
            edge.points
                .zipWithNext()
                .filter { (start, end) ->
                    val midpoint = CanvasPoint((start.x + end.x) / 2f, (start.y + end.y) / 2f)
                    midpoint.x in 0f..1324f &&
                        midpoint.y + insetPx in 0f..760f &&
                        tables.none { tableBounds(it).contains(midpoint) }
                }
                .maxBy { (start, end) ->
                    (end.x - start.x) * (end.x - start.x) + (end.y - start.y) * (end.y - start.y)
                }
        val click =
            Offset(
                (segment.first.x + segment.second.x) / 2f,
                (segment.first.y + segment.second.y) / 2f + insetPx,
            )

        ImageComposeScene(width = 1324, height = 760, density = density) {
                SafeDbTheme(isDark = false) { Canvas(viewModel, contentTopInset = inset) }
            }
            .use { scene ->
                scene.render(0L)
                scene.clickWithMotion(click.x, click.y)
                scene.render(100_000_000L)
            }

        assertEquals(1, viewModel.joins.size)
        assertEquals(Offset.Zero, viewModel.canvasViewport.pan)
    }

    @Test
    fun clickingSuggestedRelationshipCreatesAJoinAfterTableMovesPostComposition() {
        val viewModel =
            QueryViewModel(CanvasInteractionService, CoroutineScope(Dispatchers.Unconfined))
        viewModel.addTable(
            indexedTable(
                "orders",
                "customer_id",
                referencedTable = "customers",
                referencedColumn = "id",
            ),
        )
        viewModel.addTable(indexedTable("customers", "id"))

        ImageComposeScene(width = 900, height = 600, density = Density(1f)) {
                SafeDbTheme(isDark = false) { Canvas(viewModel) }
            }
            .use { scene ->
                scene.render(0L)
                // Tables start overlapped (default cascade); drag-apart happens after the
                // canvas is already composed, exactly like a real user arranging tables.
                viewModel.moveTable("t1", 420f, 60f)
                scene.render(100_000_000L)

                val tables =
                    viewModel.canvasTables.map { table ->
                        CanvasTableLike(
                            alias = table.alias,
                            x = table.x,
                            y = table.y,
                            width = table.width,
                            height = table.height,
                            tableInfo = table.tableInfo,
                        )
                    }
                val edge =
                    checkNotNull(
                        routeJoinEdge(
                            tables[0],
                            "customer_id",
                            tables[1],
                            "id",
                            allTables = tables,
                        ),
                    )
                val segment =
                    edge.points
                        .zipWithNext()
                        .filter { (start, end) ->
                            val midpoint =
                                CanvasPoint((start.x + end.x) / 2f, (start.y + end.y) / 2f)
                            midpoint.x >= 0f &&
                                midpoint.y >= 0f &&
                                tables.none { tableBounds(it).contains(midpoint) }
                        }
                        .maxBy { (start, end) ->
                            (end.x - start.x) * (end.x - start.x) +
                                (end.y - start.y) * (end.y - start.y)
                        }
                val click =
                    Offset(
                        (segment.first.x + segment.second.x) / 2f,
                        (segment.first.y + segment.second.y) / 2f,
                    )
                scene.clickWithMotion(click.x, click.y)
                scene.render(200_000_000L)
            }

        assertEquals(1, viewModel.joins.size)
        assertEquals("customer_id", viewModel.joins.single().leftColumn)
        assertEquals("id", viewModel.joins.single().rightColumn)
    }

    @Test
    fun clickingSuggestedRelationshipStillCreatesAJoinWhenPointerDriftsOffTheLine() {
        val viewModel =
            QueryViewModel(CanvasInteractionService, CoroutineScope(Dispatchers.Unconfined))
        viewModel.addTable(
            indexedTable(
                "orders",
                "customer_id",
                referencedTable = "customers",
                referencedColumn = "id",
            ),
        )
        viewModel.addTable(indexedTable("customers", "id"))
        viewModel.moveTable("t1", 360f, 0f)
        val tables =
            viewModel.canvasTables.map { table ->
                CanvasTableLike(
                    alias = table.alias,
                    x = table.x,
                    y = table.y,
                    width = table.width,
                    height = table.height,
                    tableInfo = table.tableInfo,
                )
            }
        val edge =
            checkNotNull(
                routeJoinEdge(
                    tables[0],
                    "customer_id",
                    tables[1],
                    "id",
                    allTables = tables,
                ),
            )
        val segment =
            edge.points
                .zipWithNext()
                .filter { (start, end) ->
                    val midpoint =
                        CanvasPoint(
                            (start.x + end.x) / 2f,
                            (start.y + end.y) / 2f,
                        )
                    midpoint.x >= 0f &&
                        midpoint.y >= 0f &&
                        tables.none { tableBounds(it).contains(midpoint) }
                }
                .maxBy { (start, end) ->
                    (end.x - start.x) * (end.x - start.x) + (end.y - start.y) * (end.y - start.y)
                }
        val down =
            Offset(
                (segment.first.x + segment.second.x) / 2f,
                (segment.first.y + segment.second.y) / 2f,
            )
        val up = Offset(down.x, down.y + 80f)

        ImageComposeScene(width = 800, height = 500, density = Density(1f)) {
                SafeDbTheme(isDark = false) { Canvas(viewModel) }
            }
            .use { scene ->
                scene.render(0L)
                scene.sendPointerEvent(
                    PointerEventType.Press,
                    down,
                    button = PointerButton.Primary,
                )
                scene.sendPointerEvent(
                    PointerEventType.Move,
                    up,
                    buttons = PointerButtons(isPrimaryPressed = true),
                )
                scene.sendPointerEvent(PointerEventType.Release, up, button = PointerButton.Primary)
                scene.render(100_000_000L)
            }

        assertEquals(1, viewModel.joins.size)
        assertEquals(Offset.Zero, viewModel.canvasViewport.pan)
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun escapeCancelsArmedClickToJoin() {
        val viewModel =
            QueryViewModel(CanvasInteractionService, CoroutineScope(Dispatchers.Unconfined))
        viewModel.addTable(indexedTable("orders", "customer_id"))
        viewModel.addTable(indexedTable("customers", "id"))
        viewModel.moveTable("t1", 360f, 0f)

        ImageComposeScene(width = 800, height = 500, density = Density(1f)) {
                SafeDbTheme(isDark = false) { Canvas(viewModel) }
            }
            .use { scene ->
                scene.render(0L)
                scene.click(
                    scene
                        .requireExact(joinActionDescription("customer_id", selectingTarget = false))
                        .boundsInRoot
                        .center,
                )
                scene.render(100_000_000L)
                scene.requireExact(joinActionDescription("id", selectingTarget = true))

                scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyDown))
                scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyUp))
                scene.render(200_000_000L)

                scene.requireExact(joinActionDescription("id", selectingTarget = false))
            }

        assertTrue(viewModel.joins.isEmpty())
    }

    @Test
    fun clickingEmptyCanvasCancelsArmedClickToJoinWhileClickingTargetCompletesIt() {
        onUiThread {
            val viewModel =
                QueryViewModel(CanvasInteractionService, CoroutineScope(Dispatchers.Unconfined))
            viewModel.addTable(indexedTable("orders", "customer_id"))
            viewModel.addTable(indexedTable("customers", "id"))
            viewModel.moveTable("t1", 360f, 0f)

            ImageComposeScene(width = 800, height = 500, density = Density(1f)) {
                    SafeDbTheme(isDark = false) { Canvas(viewModel) }
                }
                .use { scene ->
                    scene.render(0L)
                    scene.click(
                        scene
                            .requireExact(
                                joinActionDescription("customer_id", selectingTarget = false),
                            )
                            .boundsInRoot
                            .center,
                    )
                    scene.render(100_000_000L)
                    scene.requireExact(joinActionDescription("id", selectingTarget = true))

                    // Click empty canvas space well below both tables.
                    scene.click(700f, 380f)
                    scene.render(200_000_000L)
                    scene.requireExact(joinActionDescription("id", selectingTarget = false))
                    assertTrue(viewModel.joins.isEmpty())

                    // Re-arm and click target column to verify target click still completes join.
                    scene.click(
                        scene
                            .requireExact(
                                joinActionDescription("customer_id", selectingTarget = false),
                            )
                            .boundsInRoot
                            .center,
                    )
                    scene.render(300_000_000L)
                    scene.click(
                        scene
                            .requireExact(joinActionDescription("id", selectingTarget = true))
                            .boundsInRoot
                            .center,
                    )
                    scene.render(400_000_000L)
                }

            assertEquals(1, viewModel.joins.size)
            assertEquals("customer_id", viewModel.joins.single().leftColumn)
            assertEquals("id", viewModel.joins.single().rightColumn)
        }
    }

    @Test
    fun draggingRightToLeftBetweenIndexedColumnsCreatesAJoin() {
        val viewModel =
            QueryViewModel(CanvasInteractionService, CoroutineScope(Dispatchers.Unconfined))
        viewModel.addTable(indexedTable("orders", "customer_id"))
        viewModel.addTable(indexedTable("customers", "id"))
        viewModel.moveTable("t0", 0f, 0f)
        viewModel.moveTable("t1", 360f, 0f)

        ImageComposeScene(width = 800, height = 500, density = Density(1f)) {
                SafeDbTheme(isDark = false) { Canvas(viewModel) }
            }
            .use { scene ->
                scene.render(0L)
                val source =
                    scene
                        .requireExact(joinActionDescription("id", selectingTarget = false))
                        .boundsInRoot
                        .center
                val target =
                    scene
                        .requireExact(joinActionDescription("customer_id", selectingTarget = false))
                        .boundsInRoot
                        .center
                scene.drag(source, target)
                scene.render(100_000_000L)
            }

        assertEquals(1, viewModel.joins.size)
        assertEquals("t1", viewModel.joins.single().leftAlias)
        assertEquals("id", viewModel.joins.single().leftColumn)
        assertEquals("t0", viewModel.joins.single().rightAlias)
        assertEquals("customer_id", viewModel.joins.single().rightColumn)
    }

    @Test
    fun draggingVerticallyBetweenIndexedColumnsCreatesAJoin() {
        val viewModel =
            QueryViewModel(CanvasInteractionService, CoroutineScope(Dispatchers.Unconfined))
        viewModel.addTable(indexedTable("orders", "customer_id"))
        viewModel.addTable(indexedTable("customers", "id"))
        viewModel.moveTable("t0", 0f, 0f)
        viewModel.moveTable("t1", 0f, 280f)

        ImageComposeScene(width = 800, height = 600, density = Density(1f)) {
                SafeDbTheme(isDark = false) { Canvas(viewModel) }
            }
            .use { scene ->
                scene.render(0L)
                val source =
                    scene
                        .requireExact(joinActionDescription("customer_id", selectingTarget = false))
                        .boundsInRoot
                        .center
                val target =
                    scene
                        .requireExact(joinActionDescription("id", selectingTarget = false))
                        .boundsInRoot
                        .center
                scene.drag(source, target)
                scene.render(100_000_000L)
            }

        assertEquals(1, viewModel.joins.size)
        assertEquals("customer_id", viewModel.joins.single().leftColumn)
        assertEquals("id", viewModel.joins.single().rightColumn)
    }

    @Test
    fun draggingBetweenIndexedColumnsCreatesAJoinWhenZoomedAndPanned() {
        val viewModel =
            QueryViewModel(CanvasInteractionService, CoroutineScope(Dispatchers.Unconfined))
        viewModel.addTable(indexedTable("orders", "customer_id"))
        viewModel.addTable(indexedTable("customers", "id"))
        viewModel.moveTable("t0", 0f, 0f)
        viewModel.moveTable("t1", 360f, 0f)
        viewModel.canvasViewport.setZoom(0.75f)
        viewModel.canvasViewport.updatePan(Offset(40f, 30f))

        ImageComposeScene(width = 800, height = 500, density = Density(1f)) {
                SafeDbTheme(isDark = false) { Canvas(viewModel) }
            }
            .use { scene ->
                scene.render(0L)
                val source =
                    scene
                        .requireExact(joinActionDescription("id", selectingTarget = false))
                        .boundsInRoot
                        .center
                val target =
                    scene
                        .requireExact(joinActionDescription("customer_id", selectingTarget = false))
                        .boundsInRoot
                        .center
                scene.drag(source, target)
                scene.render(100_000_000L)
            }

        assertEquals(1, viewModel.joins.size)
        assertEquals("id", viewModel.joins.single().leftColumn)
        assertEquals("customer_id", viewModel.joins.single().rightColumn)
    }

    @Test
    fun draggingJoinToEmptyCanvasCancelsWithoutCreatingJoin() {
        val viewModel =
            QueryViewModel(CanvasInteractionService, CoroutineScope(Dispatchers.Unconfined))
        viewModel.addTable(indexedTable("orders", "customer_id"))
        viewModel.addTable(indexedTable("customers", "id"))
        viewModel.moveTable("t0", 0f, 0f)
        viewModel.moveTable("t1", 360f, 0f)

        ImageComposeScene(width = 800, height = 500, density = Density(1f)) {
                SafeDbTheme(isDark = false) { Canvas(viewModel) }
            }
            .use { scene ->
                scene.render(0L)
                val source =
                    scene
                        .requireExact(joinActionDescription("customer_id", selectingTarget = false))
                        .boundsInRoot
                        .center
                scene.drag(source, Offset(700f, 380f))
                scene.render(100_000_000L)
                scene.requireExact(joinActionDescription("id", selectingTarget = false))
            }

        assertTrue(viewModel.joins.isEmpty())
    }

    @Test
    fun narrowFooterTruncatesSummaryPillWithoutOverlappingZoomControls() {
        val viewModel =
            QueryViewModel(CanvasInteractionService, CoroutineScope(Dispatchers.Unconfined))
        viewModel.addTable(wideTable("orders", columnCount = 6))
        viewModel.addTable(wideTable("customers", columnCount = 6))
        viewModel.toggleAllColumns("t0")
        viewModel.toggleAllColumns("t1")
        viewModel.addFilter(
            FilterSpec(
                id = "f-1",
                tableAlias = "t0",
                column = "col_0",
                op = FilterOp.Eq,
                value = FilterValue.Single(FilterLiteral(LiteralKind.Text, "abc")),
            ),
        )

        ImageComposeScene(width = 439, height = 500, density = Density(1f)) {
                SafeDbTheme(isDark = false) { Canvas(viewModel) }
            }
            .use { scene ->
                scene.render(0L)
                val summary = scene.requireContaining("2 tables")
                val zoomOut = scene.requireExact("Zoom out")
                val resetView = scene.requireExact("Reset view")
                assertFalse(
                    rectsOverlap(summary.boundsInRoot, zoomOut.boundsInRoot),
                    "summary ${summary.boundsInRoot} overlapped zoomOut ${zoomOut.boundsInRoot}",
                )
                assertTrue(
                    summary.boundsInRoot.right <= zoomOut.boundsInRoot.left + 0.5f,
                    "summary ${summary.boundsInRoot} extended into zoom controls ${zoomOut.boundsInRoot}",
                )
                assertTrue(
                    summary.boundsInRoot.height <= 36f,
                    "summary wrapped vertically: ${summary.boundsInRoot}",
                )
                assertTrue(
                    resetView.boundsInRoot.right <= 439f + 0.5f,
                    "zoom controls overflowed narrow canvas: ${resetView.boundsInRoot}",
                )
            }
    }

    @Test
    fun resizingTableDividesPointerDeltaByDisplayDensity() {
        val viewModel =
            QueryViewModel(CanvasInteractionService, CoroutineScope(Dispatchers.Unconfined)).apply {
                addTable(indexedTable("orders", "customer_id"))
            }
        val initial = viewModel.canvasTables.single()
        val initialWidth = initial.width
        val initialHeight = initial.height

        ImageComposeScene(width = 900, height = 700, density = Density(2f)) {
                SafeDbTheme(isDark = false) { Canvas(viewModel) }
            }
            .use { scene ->
                scene.render(0L)
                val resizeHandle = scene.requireExact("Resize table")
                val start = resizeHandle.boundsInRoot.center
                scene.drag(start, start + Offset(40f, 20f))
                scene.render(40_000_000L)
            }

        val updated = viewModel.canvasTables.single()
        assertEquals(initialWidth + 20f, updated.width, 1.5f)
        assertEquals(initialHeight + 10f, updated.height, 1.5f)
    }
}

private fun suggestedJoinViewModel(): QueryViewModel =
    QueryViewModel(CanvasInteractionService, CoroutineScope(Dispatchers.Unconfined)).apply {
        addTable(
            indexedTable(
                "orders",
                "customer_id",
                referencedTable = "customers",
                referencedColumn = "id",
            ),
        )
        addTable(indexedTable("customers", "id"))
    }

@OptIn(ExperimentalComposeUiApi::class)
private fun ImageComposeScene.click(x: Float, y: Float) {
    val position = Offset(x, y)
    sendPointerEvent(PointerEventType.Press, position, button = PointerButton.Primary)
    sendPointerEvent(PointerEventType.Release, position, button = PointerButton.Primary)
}

@OptIn(ExperimentalComposeUiApi::class)
private fun ImageComposeScene.clickWithMotion(x: Float, y: Float) {
    val down = Offset(x, y)
    val up = Offset(x + 1f, y)
    sendPointerEvent(PointerEventType.Press, down, button = PointerButton.Primary)
    sendPointerEvent(
        PointerEventType.Move,
        up,
        buttons = PointerButtons(isPrimaryPressed = true),
    )
    sendPointerEvent(PointerEventType.Release, up, button = PointerButton.Primary)
}

@OptIn(ExperimentalComposeUiApi::class)
private fun ImageComposeScene.drag(from: Offset, to: Offset) {
    sendPointerEvent(PointerEventType.Move, from)
    render(5_000_000L)
    sendPointerEvent(
        PointerEventType.Press,
        from,
        button = PointerButton.Primary,
        buttons = PointerButtons(isPrimaryPressed = true),
    )
    render(10_000_000L)
    val midpoint = (from + to) / 2f
    sendPointerEvent(
        PointerEventType.Move,
        midpoint,
        buttons = PointerButtons(isPrimaryPressed = true),
    )
    render(20_000_000L)
    sendPointerEvent(
        PointerEventType.Move,
        to,
        buttons = PointerButtons(isPrimaryPressed = true),
    )
    render(30_000_000L)
    sendPointerEvent(PointerEventType.Release, to, button = PointerButton.Primary)
}

// The scrollbar test composes TableCard directly, so the card's screen origin is (0, 0) instead
// of its canvas position. Its vertical scrollbar sits just inside the body's right edge.
private fun scrollbarCenter(table: CanvasTable): Offset {
    val bodyHeight =
        (table.height - CANVAS_HEADER_HEIGHT - CANVAS_RESIZE_FOOTER_HEIGHT).coerceAtLeast(64f)
    return Offset(x = table.width - 4f, y = CANVAS_HEADER_HEIGHT + bodyHeight / 2f)
}

private fun wideTable(name: String, columnCount: Int): TableInfo =
    TableInfo(
        schema = "public",
        name = name,
        columns =
            (0 until columnCount).map { index ->
                ColumnInfo(
                    name = "col_$index",
                    dataType = "text",
                    nullable = true,
                )
            },
        indexes = emptyList(),
    )

private fun indexedTable(
    name: String,
    column: String,
    referencedTable: String? = null,
    referencedColumn: String? = null,
): TableInfo =
    TableInfo(
        schema = "public",
        name = name,
        columns =
            listOf(
                ColumnInfo(
                    name = column,
                    dataType = "bigint",
                    nullable = false,
                    isIndexed = true,
                    joinEligible = true,
                ),
            ),
        indexes = emptyList(),
        foreignKeys =
            if (referencedTable != null && referencedColumn != null) {
                listOf(
                    ForeignKeyInfo(
                        name = "${name}_${column}_fkey",
                        columns = listOf(column),
                        referencedSchema = "public",
                        referencedTable = referencedTable,
                        referencedColumns = listOf(referencedColumn),
                    ),
                )
            } else {
                emptyList()
            },
    )

private object CanvasInteractionService : FakeSafeDbServiceSupport() {
    override suspend fun getSchema(connectionId: String) = Schema(emptyList())
}

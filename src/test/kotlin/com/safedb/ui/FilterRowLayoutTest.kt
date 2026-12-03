package com.safedb.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import com.safedb.model.ColumnInfo
import com.safedb.model.FilterGroup
import com.safedb.model.FilterLiteral
import com.safedb.model.FilterNode
import com.safedb.model.FilterOp
import com.safedb.model.FilterSpec
import com.safedb.model.FilterValue
import com.safedb.model.GroupConnector
import com.safedb.model.LiteralKind
import com.safedb.model.TableInfo
import com.safedb.query.hasIncompleteFilterValues
import com.safedb.service.FakeSafeDbServiceSupport
import com.safedb.ui.theme.SafeDbTheme
import com.safedb.viewmodel.QueryViewModel
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

class FilterRowLayoutTest {
    @Test
    fun timestampFilterValueIsFullyVisibleAtDefaultAndNarrowWidths() {
        assertTimestampValueReadable(sceneWidth = 720)
        assertTimestampValueReadable(sceneWidth = 360)
    }

    @Test
    fun customersTableAndInListStayReadableAtOverlayWidths() {
        listOf(407, 463, 720).forEach { sceneWidth ->
            withFilterRow(customersTable, customersInListFilter, sceneWidth) { scene ->
                val customers = scene.requireContaining("customers")
                val alice = scene.requireContaining("alice")
                val bob = scene.requireContaining("bob")
                val carol = scene.requireContaining("carol")
                assertTrue(
                    customers.boundsInRoot.left >= -0.5f,
                    "table chip clipped on the left at ${sceneWidth}px: ${customers.boundsInRoot}",
                )
                assertTrue(
                    customers.boundsInRoot.width >= 56f,
                    "table name was only ${customers.boundsInRoot.width}px at ${sceneWidth}px",
                )
                for (value in listOf(alice, bob, carol)) {
                    assertTrue(
                        value.boundsInRoot.left >= -0.5f,
                        "list value clipped on the left at ${sceneWidth}px: ${value.boundsInRoot}",
                    )
                    assertTrue(
                        value.boundsInRoot.right <= sceneWidth + 0.5f,
                        "list value overflowed ${sceneWidth}px: ${value.boundsInRoot}",
                    )
                }
                if (sceneWidth <= 463) {
                    val tops = listOf(alice, bob, carol).map { it.boundsInRoot.top }.distinct()
                    assertTrue(
                        tops.size > 1 || alice.boundsInRoot.top > customers.boundsInRoot.top,
                        "IN-list did not wrap at ${sceneWidth}px: " +
                            "customers=${customers.boundsInRoot}, " +
                            "values=${listOf(alice, bob, carol).map { it.boundsInRoot }}",
                    )
                }
                scene.assertNoHorizontalOverflow(sceneWidth)
            }
        }
    }

    @Test
    fun inListFilterWrapsAtNarrowWidth() {
        withFilterRow(ordersTable, customerIdInListFilter, 360) { scene ->
            val values =
                (1..4).map { index ->
                    scene.requireContaining("Filter value $index for customer_id")
                }
            val tops = values.map { it.boundsInRoot.top }.distinct()
            assertTrue(
                tops.size > 1,
                "list values did not wrap: tops=$tops, " + "all=${values.map { it.boundsInRoot }}",
            )
            assertTrue(
                values.all { it.boundsInRoot.right <= 360f + 0.5f },
                "list values overflowed: ${values.map { it.boundsInRoot }}",
            )
            values.forEachIndexed { index, value ->
                val remove = scene.requireContaining("Remove value ${index + 1} for customer_id")
                // The 28dp button is centered against the 30dp input, so compare centers
                // rather than raw tops to prove they share one row.
                assertEquals(
                    value.boundsInRoot.center.y,
                    remove.boundsInRoot.center.y,
                    0.5f,
                    "remove button ${index + 1} split from its input: " +
                        "remove=${remove.boundsInRoot} input=${value.boundsInRoot}",
                )
            }
        }
    }

    @Test
    fun betweenOperatorLabelFitsBesideTheDropdownArrow() {
        listOf(360, 720).forEach { sceneWidth ->
            withFilterRow(ordersTable, betweenFilter, sceneWidth) { scene ->
                val between = scene.requireContaining("BETWEEN")
                assertTrue(
                    between.boundsInRoot.width >= BETWEEN_OP_LABEL_MIN_WIDTH_PX,
                    "BETWEEN was truncated to ${between.boundsInRoot.width}px at ${sceneWidth}px",
                )
            }
        }
    }

    @Test
    fun betweenTimestampValuesStayReadableAndGrouped() {
        listOf(360, 407, 720).forEach { sceneWidth ->
            withFilterRow(ordersTable, betweenFilter, sceneWidth) { scene ->
                val from = scene.requireContaining("Filter value from order_date")
                val to = scene.requireContaining("Filter value to order_date")
                val and = scene.requireExact("and")
                assertNotNull(scene.findContaining("2025-07-01 00:00:00"))
                assertNotNull(scene.findContaining("2025-07-31 23:59:59"))
                assertTrue(
                    from.boundsInRoot.width >= TIMESTAMP_FIELD_MIN_WIDTH_PX,
                    "from field was ${from.boundsInRoot.width}px at ${sceneWidth}px",
                )
                assertTrue(
                    to.boundsInRoot.width >= TIMESTAMP_FIELD_MIN_WIDTH_PX,
                    "to field was ${to.boundsInRoot.width}px at ${sceneWidth}px",
                )
                assertBetweenRelationship(from, and, to)
                if (sceneWidth >= 407) {
                    assertEquals(
                        from.boundsInRoot.top,
                        to.boundsInRoot.top,
                        0.5f,
                        "pair inputs split at ${sceneWidth}px: from=${from.boundsInRoot} " +
                            "to=${to.boundsInRoot}",
                    )
                }
                scene.assertNoHorizontalOverflow(sceneWidth)
            }
        }
    }

    private fun assertTimestampValueReadable(sceneWidth: Int) {
        withFilterRow(ordersTable, timestampFilter, sceneWidth, height = 120) { scene ->
            val value = scene.requireContaining("Filter value for order_date")
            val table = scene.requireContaining("Table:")
            if (sceneWidth == 720) {
                assertTrue(
                    abs(value.boundsInRoot.top - table.boundsInRoot.top) <= 0.5f,
                    "value top=${value.boundsInRoot.top}, table top=${table.boundsInRoot.top}",
                )
            } else {
                assertTrue(
                    value.boundsInRoot.top > table.boundsInRoot.top,
                    "value top=${value.boundsInRoot.top} did not wrap below " +
                        "table top=${table.boundsInRoot.top}",
                )
            }
            assertNotNull(scene.findContaining("2025-07-03 09:12:00"))
            // "2025-07-03 09:12:00" at 12sp monospace needs ~168px after the inner padding.
            assertTrue(
                value.boundsInRoot.width >= TIMESTAMP_FIELD_MIN_WIDTH_PX,
                "timestamp field was ${value.boundsInRoot.width}px at ${sceneWidth}px",
            )
            scene.assertNoHorizontalOverflow(sceneWidth)
        }
    }

    @Test
    fun filterListChipWidthsAndFilterNodeCountingBehaveAsExpected() {
        assertTrue(
            filterListValueWidthDp(LiteralKind.Text) > filterListValueWidthDp(LiteralKind.Int),
        )
        assertEquals(
            FILTER_SINGLE_VALUE_WIDTH_DP,
            filterListValueWidthDp(LiteralKind.DateTime),
        )
        val nested =
            FilterGroup(
                id = "g0",
                connector = GroupConnector.And,
                children =
                    listOf(
                        FilterNode.Leaf(customerIdInListFilter),
                        FilterNode.Group(
                            FilterGroup(
                                id = "g1",
                                connector = GroupConnector.Or,
                                children = listOf(FilterNode.Leaf(betweenFilter)),
                            ),
                        ),
                    ),
            )
        assertEquals(3, countFilterNodes(nested))
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun rapidCommaSeparatedInListInputSplitsWithoutSwallowingCommaOrReversingDigits() {
        val initialFilter =
            FilterSpec(
                id = "f-rapid-in",
                tableAlias = "t0",
                column = "customer_id",
                op = FilterOp.In,
                value = FilterValue.ListValue(listOf(FilterLiteral(LiteralKind.Int, ""))),
            )
        val viewModel = filterRowViewModel(ordersTable, initialFilter)

        withComposeScene(
            width = 720,
            height = 220,
            content = {
                val leaf = (viewModel.filters.children.single() as FilterNode.Leaf).spec
                SafeDbTheme(isDark = false) {
                    Box(Modifier.fillMaxWidth()) {
                        FilterRow(
                            queryViewModel = viewModel,
                            filter = leaf,
                            path = listOf(0),
                        )
                    }
                }
            },
        ) { scene ->
            fun inputField(index: Int) =
                scene.requireContaining("Filter value $index for customer_id").let { container ->
                    scene.allSemanticsNodes().first { node ->
                        SemanticsActions.SetText in node.config &&
                            node.boundsInRoot.left >= container.boundsInRoot.left - 1f &&
                            node.boundsInRoot.right <= container.boundsInRoot.right + 1f &&
                            node.boundsInRoot.top >= container.boundsInRoot.top - 1f &&
                            node.boundsInRoot.bottom <= container.boundsInRoot.bottom + 1f
                    }
                }

            inputField(1).config[SemanticsActions.RequestFocus].action!!.invoke()
            scene.settle()

            // Type "1," then immediately "2" before settling focus onto the newly created chip 2.
            inputField(1).config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("1,"))
            inputField(1).config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("12"))
            scene.settle()
            scene.settle()

            // Chip 2 now has focus with caret at the end of "2".
            val chip2 = inputField(2)
            assertEquals(TextRange(1), chip2.config[SemanticsProperties.TextSelectionRange])

            // Typing "," at the caret appends after "2" (not ",2") and opens chip 3.
            chip2.config[SemanticsActions.InsertTextAtCursor].action!!.invoke(AnnotatedString(","))
            scene.settle()

            inputField(3)
                .config[SemanticsActions.InsertTextAtCursor]
                .action!!
                .invoke(AnnotatedString("3"))
            scene.settle()

            val literals =
                ((viewModel.filters.children.single() as FilterNode.Leaf).spec.value
                        as FilterValue.ListValue)
                    .literals
                    .map { it.text }
            assertEquals(listOf("1", "2", "3"), literals)
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun addValueButtonFocusesNewChipAndCommaTypingDoesNotLeaveEmptyChip() {
        val numericFilter =
            FilterSpec(
                id = "f-add-num",
                tableAlias = "t0",
                column = "customer_id",
                op = FilterOp.In,
                value = FilterValue.ListValue(listOf(FilterLiteral(LiteralKind.Int, "5"))),
            )
        val numericVm = filterRowViewModel(ordersTable, numericFilter)

        withComposeScene(
            width = 720,
            height = 220,
            content = {
                val leaf = (numericVm.filters.children.single() as FilterNode.Leaf).spec
                SafeDbTheme(isDark = false) {
                    Box(Modifier.fillMaxWidth()) {
                        FilterRow(
                            queryViewModel = numericVm,
                            filter = leaf,
                            path = listOf(0),
                        )
                    }
                }
            },
        ) { scene ->
            fun inputField(index: Int) =
                scene.requireContaining("Filter value $index for customer_id").let { container ->
                    scene.allSemanticsNodes().first { node ->
                        SemanticsActions.SetText in node.config &&
                            node.boundsInRoot.left >= container.boundsInRoot.left - 1f &&
                            node.boundsInRoot.right <= container.boundsInRoot.right + 1f &&
                            node.boundsInRoot.top >= container.boundsInRoot.top - 1f &&
                            node.boundsInRoot.bottom <= container.boundsInRoot.bottom + 1f
                    }
                }

            fun listTexts() =
                ((numericVm.filters.children.single() as FilterNode.Leaf).spec.value
                        as FilterValue.ListValue)
                    .literals
                    .map { it.text }

            // Clicking "+" appends chip 2 and focuses it immediately.
            scene.click(scene.requireContaining("Add value").boundsInRoot.center)
            scene.settle()
            scene.settle()

            val chip2 = inputField(2)
            assertEquals(true, chip2.config[SemanticsProperties.Focused])

            // Typing ",6,7" into the newly focused chip yields ["5", "6", "7"] with no empty chip.
            for (ch in listOf(",", "6", ",", "7")) {
                val focusedField =
                    scene.allSemanticsNodes().first { node ->
                        SemanticsActions.InsertTextAtCursor in node.config &&
                            node.config[SemanticsProperties.Focused]
                    }
                focusedField.config[SemanticsActions.InsertTextAtCursor]
                    .action!!
                    .invoke(AnnotatedString(ch))
                scene.settle()
            }
            assertEquals(listOf("5", "6", "7"), listTexts())
            assertFalse(hasIncompleteFilterValues(numericVm.spec))

            // Clicking "+" again, then returning to chip 3 ("7") and typing ",8,9" reuses the
            // trailing blank chip rather than leaving one behind.
            scene.click(scene.requireContaining("Add value").boundsInRoot.center)
            scene.settle()
            assertEquals(listOf("5", "6", "7", ""), listTexts())

            val chip3 = inputField(3)
            chip3.config[SemanticsActions.RequestFocus].action!!.invoke()
            scene.settle()
            chip3.config[SemanticsActions.SetSelection].action!!.invoke(1, 1, false)
            scene.settle()

            for (ch in listOf(",", "8", ",", "9")) {
                val focusedField =
                    scene.allSemanticsNodes().first { node ->
                        SemanticsActions.InsertTextAtCursor in node.config &&
                            node.config[SemanticsProperties.Focused]
                    }
                focusedField.config[SemanticsActions.InsertTextAtCursor]
                    .action!!
                    .invoke(AnnotatedString(ch))
                scene.settle()
            }
            assertEquals(listOf("5", "6", "7", "8", "9"), listTexts())
            assertFalse(hasIncompleteFilterValues(numericVm.spec))
        }

        // Clicking "+" on a Text IN filter also focuses the newly added chip.
        val textFilter =
            FilterSpec(
                id = "f-add-text",
                tableAlias = "t0",
                column = "full_name",
                op = FilterOp.In,
                value = FilterValue.ListValue(listOf(FilterLiteral(LiteralKind.Text, "alice"))),
            )
        val textVm = filterRowViewModel(customersTable, textFilter)
        withComposeScene(
            width = 720,
            height = 220,
            content = {
                val leaf = (textVm.filters.children.single() as FilterNode.Leaf).spec
                SafeDbTheme(isDark = false) {
                    Box(Modifier.fillMaxWidth()) {
                        FilterRow(
                            queryViewModel = textVm,
                            filter = leaf,
                            path = listOf(0),
                        )
                    }
                }
            },
        ) { scene ->
            scene.click(scene.requireContaining("Add value").boundsInRoot.center)
            scene.settle()
            scene.settle()

            val container2 = scene.requireContaining("Filter value 2 for full_name")
            val chip2 =
                scene.allSemanticsNodes().first { node ->
                    SemanticsActions.SetText in node.config &&
                        node.boundsInRoot.left >= container2.boundsInRoot.left - 1f &&
                        node.boundsInRoot.right <= container2.boundsInRoot.right + 1f &&
                        node.boundsInRoot.top >= container2.boundsInRoot.top - 1f &&
                        node.boundsInRoot.bottom <= container2.boundsInRoot.bottom + 1f
                }
            assertEquals(true, chip2.config[SemanticsProperties.Focused])
        }
    }

    @Test
    fun removingEarlierInListItemPreservesRemainingItemsAndFocusEditsWithStableKeys() {
        val viewModel = filterRowViewModel(customersTable, customersInListFilter)
        withComposeScene(
            width = 720,
            height = 220,
            content = {
                SafeDbTheme(isDark = false) {
                    val leaf = (viewModel.filters.children.single() as FilterNode.Leaf).spec
                    Box(Modifier.fillMaxWidth()) {
                        FilterRow(
                            queryViewModel = viewModel,
                            filter = leaf,
                            path = listOf(0),
                        )
                    }
                }
            },
        ) { scene ->
            fun inputField(index: Int) =
                scene.requireContaining("Filter value $index for full_name").let { container ->
                    scene.allSemanticsNodes().first { node ->
                        SemanticsActions.SetText in node.config &&
                            node.boundsInRoot.left >= container.boundsInRoot.left - 1f &&
                            node.boundsInRoot.right <= container.boundsInRoot.right + 1f &&
                            node.boundsInRoot.top >= container.boundsInRoot.top - 1f &&
                            node.boundsInRoot.bottom <= container.boundsInRoot.bottom + 1f
                    }
                }

            // Remove the first value ("alice"), then edit the new first value ("bob") -> "bobby".
            scene.click(scene.requireExact("Remove value 1 for full_name").boundsInRoot.center)
            scene.settle()

            val firstRemaining = inputField(1)
            firstRemaining.config[SemanticsActions.RequestFocus].action!!.invoke()
            scene.settle()
            firstRemaining.config[SemanticsActions.SetText]
                .action!!
                .invoke(
                    AnnotatedString("bobby"),
                )
            scene.settle()

            val literals =
                ((viewModel.filters.children.single() as FilterNode.Leaf).spec.value
                        as FilterValue.ListValue)
                    .literals
                    .map { it.text }
            assertEquals(listOf("bobby", "carol"), literals)
        }
    }
}

private val ordersTable =
    TableInfo(
        schema = "public",
        name = "orders",
        columns =
            listOf(
                ColumnInfo("order_date", "timestamp", nullable = true),
                ColumnInfo("customer_id", "bigint", nullable = false, isIndexed = true),
            ),
        indexes = emptyList(),
    )

private val customersTable =
    TableInfo(
        schema = "public",
        name = "customers",
        columns =
            listOf(
                ColumnInfo("id", "bigint", nullable = false, isIndexed = true),
                ColumnInfo("full_name", "varchar", nullable = true),
                ColumnInfo("created_at", "timestamp", nullable = false),
            ),
        indexes = emptyList(),
    )

private val timestampFilter =
    FilterSpec(
        id = "f-ts",
        tableAlias = "t0",
        column = "order_date",
        op = FilterOp.Gte,
        value = FilterValue.Single(FilterLiteral(LiteralKind.DateTime, "2025-07-03 09:12:00")),
    )

private val customersInListFilter =
    FilterSpec(
        id = "f-in-names",
        tableAlias = "t0",
        column = "full_name",
        op = FilterOp.In,
        value =
            FilterValue.ListValue(
                listOf(
                    FilterLiteral(LiteralKind.Text, "alice"),
                    FilterLiteral(LiteralKind.Text, "bob"),
                    FilterLiteral(LiteralKind.Text, "carol"),
                ),
            ),
    )

private val customerIdInListFilter =
    FilterSpec(
        id = "f-in",
        tableAlias = "t0",
        column = "customer_id",
        op = FilterOp.In,
        value =
            FilterValue.ListValue(
                listOf(
                    FilterLiteral(LiteralKind.Int, "1"),
                    FilterLiteral(LiteralKind.Int, "2"),
                    FilterLiteral(LiteralKind.Int, "3"),
                    FilterLiteral(LiteralKind.Int, "4"),
                ),
            ),
    )

private val betweenFilter =
    FilterSpec(
        id = "f-between",
        tableAlias = "t0",
        column = "order_date",
        op = FilterOp.Between,
        value =
            FilterValue.Pair(
                FilterLiteral(LiteralKind.DateTime, "2025-07-01 00:00:00"),
                FilterLiteral(LiteralKind.DateTime, "2025-07-31 23:59:59"),
            ),
    )

@OptIn(ExperimentalComposeUiApi::class)
private fun withFilterRow(
    table: TableInfo,
    filter: FilterSpec,
    sceneWidth: Int,
    height: Int = 220,
    body: (ImageComposeScene) -> Unit,
) {
    val queryViewModel = filterRowViewModel(table, filter)
    val leaf = (queryViewModel.filters.children.single() as FilterNode.Leaf).spec
    withComposeScene(
        width = sceneWidth,
        height = height,
        content = {
            SafeDbTheme(isDark = false) {
                Box(Modifier.fillMaxWidth()) {
                    FilterRow(
                        queryViewModel = queryViewModel,
                        filter = leaf,
                        path = listOf(0),
                    )
                }
            }
        },
        body = body,
    )
}

private fun filterRowViewModel(table: TableInfo, filter: FilterSpec): QueryViewModel {
    val viewModel =
        QueryViewModel(
            object : FakeSafeDbServiceSupport() {},
            CoroutineScope(Dispatchers.Unconfined),
        )
    viewModel.addTable(table)
    viewModel.addFilter(filter)
    return viewModel
}

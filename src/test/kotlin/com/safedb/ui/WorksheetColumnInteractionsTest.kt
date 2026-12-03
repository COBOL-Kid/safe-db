package com.safedb.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import com.safedb.explore.PivotGrouping
import com.safedb.explore.SortDir
import com.safedb.explore.WorksheetAggregateFn
import com.safedb.explore.WorksheetCalculation
import com.safedb.explore.WorksheetColumnLayout
import com.safedb.explore.WorksheetConfig
import com.safedb.explore.WorksheetFilter
import com.safedb.explore.WorksheetFilterOp
import com.safedb.explore.WorksheetGroup
import com.safedb.explore.WorksheetSort
import com.safedb.explore.WorksheetValueRef
import com.safedb.explore.applyWorksheet
import com.safedb.explore.removeWorksheetCalculation
import com.safedb.model.QueryResult
import com.safedb.model.ResultCell
import com.safedb.model.ResultColumn
import com.safedb.ui.theme.SafeDbTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorksheetColumnInteractionsTest {
    private val a = WorksheetValueRef.Column("a")
    private val hidden = WorksheetValueRef.Column("hidden")
    private val b = WorksheetValueRef.Column("b")
    private val calculation = WorksheetValueRef.Calculation("calculation")
    private val layout =
        listOf(
            WorksheetColumnLayout(a),
            WorksheetColumnLayout(hidden, visible = false),
            WorksheetColumnLayout(b),
            WorksheetColumnLayout(calculation),
        )

    @Test
    fun headerArrowsMoveOneVisibleColumnWhileHiddenSlotStaysFixed() {
        val right = moveVisibleWorksheetColumn(layout, fromVisibleIndex = 0, toVisibleIndex = 1)
        assertEquals(listOf(b, hidden, a, calculation), right.map { it.ref })
        assertFalse(right[1].visible)

        val left = moveVisibleWorksheetColumn(right, fromVisibleIndex = 1, toVisibleIndex = 0)
        assertEquals(layout, left)

        assertEquals(
            layout,
            moveVisibleWorksheetColumn(layout, fromVisibleIndex = 0, toVisibleIndex = -1),
        )
        assertEquals(
            layout,
            moveVisibleWorksheetColumn(layout, fromVisibleIndex = 2, toVisibleIndex = 3),
        )
    }

    @Test
    fun eyeActionHidesSourceAndCalculatedColumnsWithoutChangingOrder() {
        val sourceHidden = setWorksheetColumnVisibility(layout, b, visible = false)
        val calculationHidden =
            setWorksheetColumnVisibility(sourceHidden, calculation, visible = false)

        assertEquals(layout.map { it.ref }, calculationHidden.map { it.ref })
        assertFalse(calculationHidden.first { it.ref == b }.visible)
        assertFalse(calculationHidden.first { it.ref == calculation }.visible)
    }

    @Test
    fun worksheetFilterSummaryCoversOperators() {
        assertEquals(
            "col_int = 5",
            worksheetFilterSummary(
                WorksheetFilter("f1", "col_int", op = WorksheetFilterOp.Equals, value = "5"),
                "col_int",
            ),
        )
        assertEquals(
            "status contains ship",
            worksheetFilterSummary(
                WorksheetFilter("f2", "status", op = WorksheetFilterOp.Contains, value = "ship"),
                "status",
            ),
        )
        assertEquals(
            "col_int: 1–10",
            worksheetFilterSummary(
                WorksheetFilter(
                    "f3",
                    "col_int",
                    op = WorksheetFilterOp.Between,
                    value = "1",
                    secondValue = "10",
                ),
                "col_int",
            ),
        )
        assertEquals(
            "col_bool: 2 selected",
            worksheetFilterSummary(
                WorksheetFilter(
                    "f4",
                    "col_bool",
                    op = WorksheetFilterOp.Members,
                    includedKeys = setOf("true", "false"),
                ),
                "col_bool",
            ),
        )
        assertEquals(
            "col_bool: all values",
            worksheetFilterSummary(
                WorksheetFilter(
                    "f4_all",
                    "col_bool",
                    op = WorksheetFilterOp.Members,
                    includedKeys = emptySet(),
                ),
                "col_bool",
            ),
        )
        assertEquals(
            "col_null is null",
            worksheetFilterSummary(
                WorksheetFilter("f5", "col_null", op = WorksheetFilterOp.IsNull),
                "col_null",
            ),
        )
    }

    @Test
    fun isWorksheetFilterValidCoversAllOperators() {
        assertFalse(isWorksheetFilterValid(WorksheetFilterOp.Members, "", "", emptySet()))
        assertTrue(isWorksheetFilterValid(WorksheetFilterOp.Members, "", "", setOf("a")))

        assertTrue(isWorksheetFilterValid(WorksheetFilterOp.IsNull, "", "", emptySet()))
        assertTrue(isWorksheetFilterValid(WorksheetFilterOp.IsNotNull, "", "", emptySet()))

        assertFalse(isWorksheetFilterValid(WorksheetFilterOp.Between, "", "10", emptySet()))
        assertFalse(isWorksheetFilterValid(WorksheetFilterOp.Between, "1", "   ", emptySet()))
        assertTrue(isWorksheetFilterValid(WorksheetFilterOp.Between, "1", "10", emptySet()))

        listOf(
                WorksheetFilterOp.Equals,
                WorksheetFilterOp.NotEquals,
                WorksheetFilterOp.Contains,
                WorksheetFilterOp.StartsWith,
                WorksheetFilterOp.EndsWith,
                WorksheetFilterOp.GreaterThan,
                WorksheetFilterOp.GreaterThanOrEqual,
                WorksheetFilterOp.LessThan,
                WorksheetFilterOp.LessThanOrEqual,
            )
            .forEach { op ->
                assertFalse(isWorksheetFilterValid(op, "   ", "", emptySet()), "$op blank")
                assertTrue(isWorksheetFilterValid(op, "val", "", emptySet()), "$op non-blank")
            }
    }

    @Test
    fun worksheetFilterDialogHandlesMissingColumnNullMemberLabelAndValidation() {
        val sampleWithoutStale =
            QueryResult(
                columns = listOf(ResultColumn("status", "varchar")),
                rows = listOf(listOf(ResultCell.Null), listOf(ResultCell.text("open"))),
                rowCount = 2,
                truncated = false,
                warnings = emptyList(),
            )
        var removed = false
        var dismissed = false
        var saved: WorksheetFilter? = null

        withComposeScene(
            width = 720,
            height = 600,
            content = {
                SafeDbTheme(isDark = false) {
                    WorksheetFilterDialog(
                        column = "deleted_col",
                        dataType = "varchar",
                        existing =
                            WorksheetFilter(
                                id = "f_stale",
                                column = "deleted_col",
                                label = "Deleted Column",
                                op = WorksheetFilterOp.Equals,
                                value = "x",
                            ),
                        sample = sampleWithoutStale,
                        onSave = { saved = it },
                        onRemove = { removed = true },
                        onDismiss = { dismissed = true },
                    )
                }
            },
        ) { scene ->
            assertNotNull(scene.findContaining("Filter Deleted Column"))
            assertNotNull(scene.findContaining("This column is no longer in the current sample"))
            assertTrue(SemanticsProperties.Disabled in scene.requireExact("Apply").config)
            scene.click(scene.requireExact("Remove").boundsInRoot.center)
            scene.settle()
            assertTrue(removed)
            scene.click(scene.requireExact("Cancel").boundsInRoot.center)
            scene.settle()
            assertTrue(dismissed)
            assertNull(saved)
        }

        withComposeScene(
            width = 720,
            height = 600,
            content = {
                SafeDbTheme(isDark = false) {
                    WorksheetFilterDialog(
                        column = "status",
                        dataType = "varchar",
                        existing = null,
                        sample = sampleWithoutStale,
                        onSave = { saved = it },
                        onRemove = null,
                        onDismiss = {},
                    )
                }
            },
        ) { scene ->
            assertTrue(SemanticsProperties.Disabled in scene.requireExact("Apply").config)
            scene.click(scene.requireExact("Members").boundsInRoot.center)
            scene.settle()
            assertTrue(SemanticsProperties.Disabled in scene.requireExact("Apply").config)
            val blankRow = scene.requireExact("(blank)")
            scene.click(blankRow.boundsInRoot.center)
            scene.settle()
            assertFalse(SemanticsProperties.Disabled in scene.requireExact("Apply").config)
            scene.click(scene.requireExact("Apply").boundsInRoot.center)
            scene.settle()
            assertEquals(setOf("<null>"), saved?.includedKeys)
        }

        var numericSaved: WorksheetFilter? = null
        val numericSample =
            QueryResult(
                columns = listOf(ResultColumn("amount", "decimal")),
                rows = listOf(listOf(ResultCell.integer(10))),
                rowCount = 1,
                truncated = false,
                warnings = emptyList(),
            )
        withComposeScene(
            width = 720,
            height = 600,
            content = {
                SafeDbTheme(isDark = false) {
                    WorksheetFilterDialog(
                        column = "amount",
                        dataType = "decimal",
                        existing = null,
                        sample = numericSample,
                        onSave = { numericSaved = it },
                        onRemove = null,
                        onDismiss = {},
                    )
                }
            },
        ) { scene ->
            scene.click(scene.requireExact("Between").boundsInRoot.center)
            scene.settle()
            assertTrue(SemanticsProperties.Disabled in scene.requireExact("Apply").config)
            scene
                .requireContaining("Value")
                .config[SemanticsActions.SetText]
                .action!!
                .invoke(
                    AnnotatedString("5"),
                )
            scene.settle()
            assertTrue(SemanticsProperties.Disabled in scene.requireExact("Apply").config)
            scene
                .requireContaining("Upper value")
                .config[SemanticsActions.SetText]
                .action!!
                .invoke(
                    AnnotatedString("15"),
                )
            scene.settle()
            scene.click(scene.requireExact("Apply").boundsInRoot.center)
            scene.settle()
            assertEquals(WorksheetFilterOp.Between, numericSaved?.op)
            assertEquals("5", numericSaved?.value)
            assertEquals("15", numericSaved?.secondValue)
        }
    }

    @Test
    fun worksheetGroupDialogPreservesStartAndTrimsNumberBinInputsOnSave() {
        var saved: WorksheetGroup? = null
        val existing =
            WorksheetGroup(
                id = "g1",
                column = "amount",
                label = "amount",
                grouping = PivotGrouping.NumberBin(size = "10", start = " 5 "),
            )

        withComposeScene(
            width = 720,
            height = 560,
            content = {
                SafeDbTheme(isDark = false) {
                    WorksheetGroupDialog(
                        column = "amount",
                        displayLabel = "amount",
                        dataType = "decimal",
                        existing = existing,
                        onSave = { saved = it },
                        onRemove = null,
                        onDismiss = {},
                    )
                }
            },
        ) { scene ->
            scene.click(scene.requireExact("Exact values").boundsInRoot.center)
            scene.settle()
            scene.click(scene.requireExact("Number bins").boundsInRoot.center)
            scene.settle()
            scene
                .requireContaining("Bin size")
                .config[SemanticsActions.SetText]
                .action!!
                .invoke(
                    AnnotatedString(" 25 "),
                )
            scene.settle()
            scene.click(scene.requireExact("Apply").boundsInRoot.center)
            scene.settle()
        }

        assertEquals(PivotGrouping.NumberBin(size = "25", start = "5"), saved?.grouping)
    }

    @Test
    fun removeWorksheetCalculationPrunesSortsAndColumnLayoutAndExploreWorksheetRemovesOnClick() {
        val calc1 = WorksheetCalculation.RowFormula("c1", "Double", "[col_int] * 2")
        val calc2 = WorksheetCalculation.Aggregate("c2", "Sum", WorksheetAggregateFn.Sum, "col_int")
        val initial =
            WorksheetConfig(
                calculations = listOf(calc1, calc2),
                sorts =
                    listOf(
                        WorksheetSort(WorksheetValueRef.Calculation("c1"), SortDir.Asc),
                        WorksheetSort(WorksheetValueRef.Column("col_int"), SortDir.Desc),
                        WorksheetSort(WorksheetValueRef.Calculation("c2"), SortDir.Asc),
                    ),
                columnLayout =
                    listOf(
                        WorksheetColumnLayout(WorksheetValueRef.Column("col_int")),
                        WorksheetColumnLayout(WorksheetValueRef.Calculation("c1")),
                        WorksheetColumnLayout(WorksheetValueRef.Calculation("c2")),
                    ),
            )

        val pruned = removeWorksheetCalculation(initial, calc1)
        assertEquals(listOf(calc2), pruned.calculations)
        assertEquals(
            listOf(
                WorksheetValueRef.Column("col_int"),
                WorksheetValueRef.Calculation("c2"),
            ),
            pruned.sorts.map { it.target },
        )
        assertEquals(
            listOf(
                WorksheetValueRef.Column("col_int"),
                WorksheetValueRef.Calculation("c2"),
            ),
            pruned.columnLayout.map { it.ref },
        )

        val sample =
            QueryResult(
                columns = listOf(ResultColumn("col_int", "int4")),
                rows = listOf(listOf(ResultCell.IntegerCell(5))),
                rowCount = 1,
                truncated = false,
                warnings = emptyList(),
            )
        var config =
            WorksheetConfig(
                calculations = listOf(calc1),
                sorts =
                    listOf(
                        WorksheetSort(WorksheetValueRef.Calculation("c1"), SortDir.Asc),
                        WorksheetSort(WorksheetValueRef.Column("col_int"), SortDir.Desc),
                    ),
            )
        val preview = applyWorksheet(sample, config)
        withComposeScene(
            width = 1000,
            height = 600,
            content = {
                SafeDbTheme(isDark = false) {
                    ExploreWorksheet(
                        sample = sample,
                        config = config,
                        preview = preview,
                        onConfigChange = { config = it },
                        onColumnLayoutChange = {},
                        onToggleGroup = {},
                        configReplacementRevision = 0,
                        railVisible = true,
                        onRailVisibilityChange = {},
                    )
                }
            },
        ) { scene ->
            scene.click(scene.requireExact("Remove Double").boundsInRoot.center)
            scene.settle()
            assertTrue(config.calculations.isEmpty())
            assertEquals(
                listOf(WorksheetValueRef.Column("col_int")),
                config.sorts.map { it.target },
            )
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun worksheetRendersActiveFilterChipAndHeaderIconAndRemovesFilterOnClose() {
        val sample =
            QueryResult(
                columns = listOf(ResultColumn("col_int", "int4")),
                rows = listOf(listOf(ResultCell.IntegerCell(5)), listOf(ResultCell.IntegerCell(7))),
                rowCount = 2,
                truncated = false,
                warnings = emptyList(),
            )
        var config =
            WorksheetConfig(
                filters =
                    listOf(
                        WorksheetFilter(
                            id = "f1",
                            column = "col_int",
                            op = WorksheetFilterOp.Equals,
                            value = "5",
                        ),
                    ),
            )
        val preview = applyWorksheet(sample, config)
        withComposeScene(
            width = 900,
            height = 480,
            content = {
                SafeDbTheme(isDark = false) {
                    ExploreWorksheet(
                        sample = sample,
                        config = config,
                        preview = preview,
                        onConfigChange = { config = it },
                        onColumnLayoutChange = {},
                        onToggleGroup = {},
                        configReplacementRevision = 0,
                        railVisible = false,
                        onRailVisibilityChange = {},
                    )
                }
            },
        ) { scene ->
            assertNotNull(scene.findContaining("col_int = 5"))
            assertNotNull(scene.findContaining("Edit filter on col_int"))
            val removeButton = scene.requireContaining("Remove filter on col_int")
            scene.click(removeButton.boundsInRoot.center)
            scene.settle()
            assertTrue(config.filters.isEmpty())
        }
    }
}

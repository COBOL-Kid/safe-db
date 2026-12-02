package com.safedb.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import com.safedb.explore.WorksheetColumnLayout
import com.safedb.explore.WorksheetConfig
import com.safedb.explore.WorksheetFilter
import com.safedb.explore.WorksheetFilterOp
import com.safedb.explore.WorksheetValueRef
import com.safedb.explore.applyWorksheet
import com.safedb.model.QueryResult
import com.safedb.model.ResultCell
import com.safedb.model.ResultColumn
import com.safedb.ui.theme.SafeDbTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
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
            "col_null is null",
            worksheetFilterSummary(
                WorksheetFilter("f5", "col_null", op = WorksheetFilterOp.IsNull),
                "col_null",
            ),
        )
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

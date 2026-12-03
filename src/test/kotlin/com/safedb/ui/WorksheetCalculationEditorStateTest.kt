package com.safedb.ui

import com.safedb.explore.NumberFormatKind
import com.safedb.explore.PivotNumberFormat
import com.safedb.explore.WorksheetAggregateFn
import com.safedb.explore.WorksheetCalculation
import com.safedb.explore.WorksheetConfig
import com.safedb.explore.WorksheetGrain
import com.safedb.explore.WorksheetGroup
import com.safedb.explore.WorksheetValueRef
import com.safedb.explore.WorksheetWindowFn
import com.safedb.explore.displayColumnLabels
import com.safedb.model.QueryResult
import com.safedb.model.ResultColumn
import com.safedb.model.TableRef
import com.safedb.ui.theme.SafeDbTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class WorksheetCalculationEditorStateTest {
    @Test
    fun removedCalculationSourceIsClearedUntilTheUserChoosesAgain() {
        val reconciled =
            reconcileWorksheetCalculationEditorSelection(
                WorksheetCalculationEditorSelection(
                    source = "deleted_calculation",
                    groupColumn = "status",
                    grain = WorksheetGrain.GroupRows,
                ),
                sourceOptions = listOf("amount", "active_calculation"),
                groupColumns = listOf("status"),
            )

        assertEquals("", reconciled.source)
        assertEquals("status", reconciled.groupColumn)
        assertEquals(WorksheetGrain.GroupRows, reconciled.grain)
    }

    @Test
    fun removingLastGroupClearsGroupTargetAndReturnsToDetailGrain() {
        val reconciled =
            reconcileWorksheetCalculationEditorSelection(
                WorksheetCalculationEditorSelection(
                    source = "amount",
                    groupColumn = "status",
                    grain = WorksheetGrain.GroupRows,
                ),
                sourceOptions = listOf("amount"),
                groupColumns = emptyList(),
            )

        assertEquals("amount", reconciled.source)
        assertEquals("", reconciled.groupColumn)
        assertEquals(WorksheetGrain.DetailRows, reconciled.grain)
    }

    @Test
    fun calculationSummaryUsesTableQualifiedLabelsForAggregates() {
        val tables =
            listOf(
                TableRef("safedb_test", "orders", "t0"),
                TableRef("safedb_test", "customers", "t1"),
            )
        val columns =
            listOf(
                ResultColumn("t0__id", "int"),
                ResultColumn("t1__id", "int"),
            )
        val labels = displayColumnLabels(columns, tables)

        assertEquals(
            "Sum · orders.id",
            calculationSummary(
                WorksheetCalculation.Aggregate(
                    "a1",
                    "Order Ids",
                    WorksheetAggregateFn.Sum,
                    "t0__id",
                ),
                columnLabels = labels,
                tables = tables,
            ),
        )
        assertEquals(
            "Count · rows",
            calculationSummary(
                WorksheetCalculation.Aggregate("a2", "Rows", WorksheetAggregateFn.Count, null),
                columnLabels = labels,
                tables = tables,
            ),
        )
    }

    @Test
    fun windowRestartColumnsHandleGrandTotalGroupRowsDetailRowsAndUnknownGroups() {
        val groups = listOf("region", "status", "tier")

        assertEquals(emptyList(), windowRestartColumns(groups, "", WorksheetGrain.DetailRows))
        assertEquals(emptyList(), windowRestartColumns(groups, "", WorksheetGrain.GroupRows))
        assertEquals(
            emptyList(),
            windowRestartColumns(groups, "missing", WorksheetGrain.DetailRows),
        )

        assertEquals(emptyList(), windowRestartColumns(groups, "region", WorksheetGrain.GroupRows))
        assertEquals(
            listOf("region"),
            windowRestartColumns(groups, "status", WorksheetGrain.GroupRows),
        )
        assertEquals(
            listOf("region"),
            windowRestartColumns(groups, "region", WorksheetGrain.DetailRows),
        )
        assertEquals(
            listOf("region", "status"),
            windowRestartColumns(groups, "status", WorksheetGrain.DetailRows),
        )
    }

    @Test
    fun initialCalculationSourceAndGroupColumnPreserveGrandTotalAndCountRowsOnEdit() {
        val groups = listOf("region", "status")

        assertEquals("", initialCalculationSource(null, ""))
        assertEquals("amount", initialCalculationSource(null, "amount"))
        assertEquals("status", initialCalculationGroupColumn(null, groups))

        val countRowsGrandTotal =
            WorksheetCalculation.Aggregate(
                id = "c1",
                label = "Rows",
                fn = WorksheetAggregateFn.Count,
                sourceColumn = null,
                groupColumn = null,
            )
        assertEquals("", initialCalculationSource(countRowsGrandTotal, "amount"))
        assertEquals("", initialCalculationGroupColumn(countRowsGrandTotal, groups))

        val windowGrandTotal =
            WorksheetCalculation.Window(
                id = "w1",
                label = "Running",
                fn = WorksheetWindowFn.RunningTotal,
                source = WorksheetValueRef.Column("amount"),
                grain = WorksheetGrain.GroupRows,
                groupColumn = null,
            )
        assertEquals("amount", initialCalculationSource(windowGrandTotal, "qty"))
        assertEquals("", initialCalculationGroupColumn(windowGrandTotal, groups))

        val groupFormulaGrandTotal =
            WorksheetCalculation.GroupFormula(
                id = "gf1",
                label = "Margin",
                formula = "[c1] * 2",
                groupColumn = null,
            )
        assertEquals("", initialCalculationGroupColumn(groupFormulaGrandTotal, groups))
    }

    @Test
    fun windowSourceCalculationOptionsExcludeSelfTransitiveDependentsAndSurviveExistingCycles() {
        val agg1 =
            WorksheetCalculation.Aggregate(
                id = "agg1",
                label = "Total",
                fn = WorksheetAggregateFn.Sum,
                sourceColumn = "amount",
            )
        val gf1 =
            WorksheetCalculation.GroupFormula(
                id = "gf1",
                label = "Margin",
                formula = "[Total] * 2",
            )
        val w1 =
            WorksheetCalculation.Window(
                id = "w1",
                label = "W1",
                fn = WorksheetWindowFn.RunningTotal,
                source = WorksheetValueRef.Column("amount"),
            )
        val w2 =
            WorksheetCalculation.Window(
                id = "w2",
                label = "W2",
                fn = WorksheetWindowFn.RankDescending,
                source = WorksheetValueRef.Calculation("w1"),
            )
        val w3 =
            WorksheetCalculation.Window(
                id = "w3",
                label = "W3",
                fn = WorksheetWindowFn.PercentOfTotal,
                source = WorksheetValueRef.Calculation("w2"),
            )
        val rf1 = WorksheetCalculation.RowFormula("rf1", "Net", "[amount] - 1")
        val rf2 = WorksheetCalculation.RowFormula("rf2", "Double Net", "[Net] * 2")
        val cycA =
            WorksheetCalculation.Window(
                id = "cycA",
                label = "CycA",
                fn = WorksheetWindowFn.RunningTotal,
                source = WorksheetValueRef.Calculation("cycB"),
            )
        val cycB =
            WorksheetCalculation.Window(
                id = "cycB",
                label = "CycB",
                fn = WorksheetWindowFn.RunningTotal,
                source = WorksheetValueRef.Calculation("cycA"),
            )

        val w1Options =
            windowSourceCalculationOptions(
                listOf(agg1, gf1, w1, w2, w3, rf1, rf2, cycA, cycB),
                "w1",
            )
        assertEquals(listOf("agg1", "gf1", "rf1", "rf2", "cycA", "cycB"), w1Options)

        val agg1Options = windowSourceCalculationOptions(listOf(agg1, gf1, w1, rf1, rf2), "agg1")
        assertEquals(listOf("w1", "rf1", "rf2"), agg1Options)

        val rf1Options = windowSourceCalculationOptions(listOf(agg1, gf1, rf1, rf2), "rf1")
        assertEquals(listOf("agg1", "gf1"), rf1Options)
    }

    @Test
    fun reopeningCountRowsGrandTotalAggregatePreservesNullSourceAndNullGroupOnApply() {
        val sample =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("status", "varchar"),
                        ResultColumn("amount", "decimal"),
                    ),
                rows = emptyList(),
                rowCount = 0,
                truncated = false,
                warnings = emptyList(),
            )
        val existing =
            WorksheetCalculation.Aggregate(
                id = "agg_rows",
                label = "Row count",
                fn = WorksheetAggregateFn.Count,
                sourceColumn = null,
                groupColumn = null,
            )
        val config =
            WorksheetConfig(
                groups = listOf(WorksheetGroup("g1", "status")),
                calculations = listOf(existing),
            )
        var saved: WorksheetCalculation? = null

        withComposeScene(
            width = 480,
            height = 760,
            content = {
                SafeDbTheme(isDark = false) {
                    WorksheetCalculationEditor(
                        sample = sample,
                        config = config,
                        existing = existing,
                        onSave = { calc, _ -> saved = calc },
                        onCancel = {},
                    )
                }
            },
        ) { scene ->
            val apply = scene.requireExact("Apply")
            scene.click(apply.boundsInRoot.center)
            scene.settle()
        }

        val updated = saved as? WorksheetCalculation.Aggregate
        assertNotNull(updated)
        assertEquals(WorksheetAggregateFn.Count, updated.fn)
        assertNull(updated.sourceColumn)
        assertNull(updated.groupColumn)
    }

    @Test
    fun windowSourceCalculationOptionsFilterByGrainAndEditorPreservesNumberFormatDetails() {
        val rf = WorksheetCalculation.RowFormula("rf1", "Net", "[amount] - 1")
        val agg =
            WorksheetCalculation.Aggregate(
                "agg1",
                "Sum amount",
                WorksheetAggregateFn.Sum,
                "amount",
            )
        val gf = WorksheetCalculation.GroupFormula("gf1", "Double sum", "[Sum amount] * 2")
        val wDetail =
            WorksheetCalculation.Window(
                id = "w_det",
                label = "Detail win",
                fn = WorksheetWindowFn.RunningTotal,
                source = WorksheetValueRef.Column("amount"),
                grain = WorksheetGrain.DetailRows,
            )
        val wGroup =
            WorksheetCalculation.Window(
                id = "w_grp",
                label = "Group win",
                fn = WorksheetWindowFn.RunningTotal,
                source = WorksheetValueRef.Calculation("agg1"),
                grain = WorksheetGrain.GroupRows,
            )
        val all = listOf(rf, agg, gf, wDetail, wGroup)

        assertEquals(
            listOf("rf1", "w_det"),
            windowSourceCalculationOptions(all, "target", WorksheetGrain.DetailRows),
        )
        assertEquals(
            listOf("agg1", "gf1", "w_grp"),
            windowSourceCalculationOptions(all, "target", WorksheetGrain.GroupRows),
        )

        val customFormat =
            PivotNumberFormat(
                kind = NumberFormatKind.Currency,
                decimals = 3,
                thousandsSeparator = false,
                currencyCode = "EUR",
            )
        val existing =
            WorksheetCalculation.RowFormula(
                id = "rf_fmt",
                label = "Net EUR",
                formula = "[amount] * 2",
                numberFormat = customFormat,
            )
        val sample =
            QueryResult(
                columns = listOf(ResultColumn("amount", "decimal")),
                rows = emptyList(),
                rowCount = 0,
                truncated = false,
                warnings = emptyList(),
            )
        var saved: WorksheetCalculation? = null
        withComposeScene(
            width = 480,
            height = 760,
            content = {
                SafeDbTheme(isDark = false) {
                    WorksheetCalculationEditor(
                        sample = sample,
                        config = WorksheetConfig(calculations = listOf(existing)),
                        existing = existing,
                        onSave = { calc, _ -> saved = calc },
                        onCancel = {},
                    )
                }
            },
        ) { scene ->
            scene.click(scene.requireExact("Apply").boundsInRoot.center)
            scene.settle()
        }

        val updated = assertNotNull(saved)
        assertEquals(customFormat, updated.numberFormat)
    }
}

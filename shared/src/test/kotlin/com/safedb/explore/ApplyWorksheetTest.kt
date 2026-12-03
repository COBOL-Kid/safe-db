package com.safedb.explore

import com.safedb.model.QueryResult
import com.safedb.model.ResultCell
import com.safedb.model.ResultColumn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ApplyWorksheetTest {
    @Test
    fun textSortsRemainCaseInsensitiveForRowsAndGroups() {
        val mixedCase =
            QueryResult(
                columns = listOf(ResultColumn("name", "varchar")),
                rows =
                    listOf(
                        listOf(ResultCell.text("Banana")),
                        listOf(ResultCell.text("apple")),
                    ),
                rowCount = 2,
                truncated = false,
                warnings = emptyList(),
            )
        val sort = WorksheetSort(WorksheetValueRef.Column("name"), SortDir.Asc)

        val rows = applyWorksheet(mixedCase, WorksheetConfig(sorts = listOf(sort)))
        val groups =
            applyWorksheet(
                mixedCase,
                WorksheetConfig(
                    groups = listOf(WorksheetGroup("name-group", "name")),
                    sorts = listOf(sort),
                ),
            )

        assertEquals(listOf("apple", "Banana"), rows.detailValues("name"))
        assertEquals(
            listOf("name: apple", "name: Banana"),
            groups.rows.filter { it.kind == WorksheetRowKind.Group }.map { it.label },
        )
    }

    @Test
    fun nullSortsBeforeEmptyText() {
        val nullAndEmpty =
            QueryResult(
                columns = listOf(ResultColumn("name", "varchar")),
                rows =
                    listOf(
                        listOf(ResultCell.text("")),
                        listOf(ResultCell.Null),
                    ),
                rowCount = 2,
                truncated = false,
                warnings = emptyList(),
            )

        val preview =
            applyWorksheet(
                nullAndEmpty,
                WorksheetConfig(
                    sorts = listOf(WorksheetSort(WorksheetValueRef.Column("name"), SortDir.Asc)),
                ),
            )
        val values =
            preview.rows
                .filter { it.kind == WorksheetRowKind.Detail }
                .map { it.cells.single().value }

        assertTrue(values[0] is ResultCell.Null)
        assertEquals("", (values[1] as ResultCell.TextCell).value.text)
    }

    @Test
    fun filtersAndStableMultiSortSourceRows() {
        val preview =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    filters =
                        listOf(
                            WorksheetFilter(
                                "f",
                                "region",
                                op = WorksheetFilterOp.Equals,
                                value = "East",
                            ),
                        ),
                    sorts =
                        listOf(
                            WorksheetSort(WorksheetValueRef.Column("amount"), SortDir.Desc),
                            WorksheetSort(WorksheetValueRef.Column("name"), SortDir.Asc),
                        ),
                ),
            )

        assertEquals(listOf("Bravo", "Acme"), preview.detailValues("name"))
    }

    @Test
    fun numericEqualityIgnoresEquivalentDecimalFormatting() {
        val equals =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    filters =
                        listOf(
                            WorksheetFilter(
                                "f",
                                "amount",
                                op = WorksheetFilterOp.Equals,
                                value = "10.00",
                            ),
                        ),
                ),
            )
        val notEquals =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    filters =
                        listOf(
                            WorksheetFilter(
                                "f",
                                "amount",
                                op = WorksheetFilterOp.NotEquals,
                                value = "20.0",
                            ),
                        ),
                ),
            )

        assertEquals(listOf("Acme"), equals.detailValues("name"))
        assertEquals(listOf("Acme"), notEquals.detailValues("name"))
    }

    @Test
    fun numericTextFiltersAndSortUseExactDecimalsWithoutCoercingTextEquality() {
        val smaller = "9007199254740993.000000000000000001"
        val larger = "9007199254740993.000000000000000002"
        val big = 1L shl 53
        val sample =
            QueryResult.fromRows(
                listOf(
                    ResultColumn("amount", "NUMBER"),
                    ResultColumn("code", "varchar"),
                    ResultColumn("id", "bigint"),
                ),
                listOf("146.97", larger, smaller, "001", "1", "bad").mapIndexed { index, text ->
                    listOf(
                        ResultCell.text(text),
                        ResultCell.text(text),
                        ResultCell.integer(big + index),
                    )
                },
            )
        fun matched(
            op: WorksheetFilterOp,
            value: String,
            secondValue: String? = null,
            column: String = "amount",
        ): List<Int> =
            sample.filteredIndexes(
                WorksheetFilter("f", column, op = op, value = value, secondValue = secondValue),
            )

        assertEquals(listOf(0), matched(WorksheetFilterOp.Equals, "146.970"))
        assertEquals(listOf(2), matched(WorksheetFilterOp.Equals, "${smaller}0"))
        assertEquals(listOf(0, 1, 3, 4, 5), matched(WorksheetFilterOp.NotEquals, "${smaller}0"))
        assertEquals(listOf(2), matched(WorksheetFilterOp.Between, smaller, "${smaller}0"))
        assertEquals(listOf(1), matched(WorksheetFilterOp.GreaterThan, smaller))
        assertEquals(emptyList(), matched(WorksheetFilterOp.LessThan, "bad"))
        assertEquals(emptyList(), matched(WorksheetFilterOp.Between, "0", "bad"))
        assertEquals(listOf(4), matched(WorksheetFilterOp.Equals, "1", column = "code"))
        assertEquals(
            listOf(0, 1, 2, 3, 5),
            matched(WorksheetFilterOp.NotEquals, "1", column = "code"),
        )
        assertEquals(listOf(1, 5), matched(WorksheetFilterOp.GreaterThan, smaller, column = "code"))
        assertEquals(listOf(1), matched(WorksheetFilterOp.Equals, "${big + 1}.00", column = "id"))
        assertEquals(emptyList(), matched(WorksheetFilterOp.LessThan, "bad", column = "id"))

        val sorted =
            applyWorksheet(
                sample,
                WorksheetConfig(sorts = listOf(WorksheetSort(WorksheetValueRef.Column("amount")))),
            )
        assertEquals(listOf(5, 3, 4, 0, 2, 1), sorted.rows.map { it.sourceRowIndex })
    }

    @Test
    fun nonFiniteNumbersSortAndFilterWithoutTreatingTextAsNumeric() {
        val values =
            listOf(Double.POSITIVE_INFINITY, 2.0, Double.NaN, Double.NEGATIVE_INFINITY, 10.0)
        val sample =
            QueryResult.fromRows(
                listOf(
                    ResultColumn("float", "float8"),
                    ResultColumn("decimal", "numeric"),
                    ResultColumn("text", "varchar"),
                ),
                values.map {
                    listOf(
                        ResultCell.float(it),
                        ResultCell.text(it.toString()),
                        ResultCell.text(it.toString()),
                    )
                } + listOf(List(3) { ResultCell.Null }),
            )
        fun sorted(column: String, direction: SortDir, grouped: Boolean = false): List<Int> =
            applyWorksheet(
                    sample,
                    WorksheetConfig(
                        sorts = listOf(WorksheetSort(WorksheetValueRef.Column(column), direction)),
                        groups = if (grouped) listOf(WorksheetGroup("g", column)) else emptyList(),
                    ),
                )
                .rows
                .mapNotNull { it.sourceRowIndex }

        for (column in listOf("float", "decimal")) {
            assertEquals(listOf(2, 5, 3, 1, 4, 0), sorted(column, SortDir.Asc))
            assertEquals(listOf(0, 4, 1, 3, 2, 5), sorted(column, SortDir.Desc))
            assertEquals(listOf(2, 5, 3, 1, 4, 0), sorted(column, SortDir.Asc, grouped = true))

            fun matched(op: WorksheetFilterOp, value: String): List<Int> =
                sample.filteredIndexes(WorksheetFilter("f", column, op = op, value = value))

            assertEquals(listOf(0), matched(WorksheetFilterOp.GreaterThan, "10"))
            assertEquals(listOf(0), matched(WorksheetFilterOp.Equals, "+Infinity"))
            assertEquals(emptyList(), matched(WorksheetFilterOp.GreaterThanOrEqual, "NaN"))
            assertEquals(emptyList(), matched(WorksheetFilterOp.Equals, "NaN"))

            val calculations =
                listOf(WorksheetAggregateFn.Minimum, WorksheetAggregateFn.Maximum).map {
                    WorksheetCalculation.Aggregate(it.name, it.name, it, column)
                }
            val extrema =
                applyWorksheet(sample, WorksheetConfig(calculations = calculations))
                    .rows
                    .last()
                    .cells
                    .takeLast(2)
                    .map { it.value }
            val index = sample.columns.indexOfFirst { it.name == column }
            assertEquals(listOf(sample.rows[3][index], sample.rows[0][index]), extrema)
        }
        assertEquals(listOf(5, 3, 4, 1, 0, 2), sorted("text", SortDir.Asc))
    }

    @Test
    fun nestedGroupsCollapseAndAggregateAtSelectedLevel() {
        val aggregate =
            WorksheetCalculation.Aggregate(
                id = "sum",
                label = "Revenue",
                fn = WorksheetAggregateFn.Sum,
                sourceColumn = "amount",
                groupColumn = "region",
            )
        val base =
            WorksheetConfig(
                groups =
                    listOf(
                        WorksheetGroup("g1", "region"),
                        WorksheetGroup(
                            "g2",
                            "day",
                            grouping = PivotGrouping.Date(DateGroupUnit.Month),
                        ),
                    ),
                calculations = listOf(aggregate),
            )
        val preview = applyWorksheet(sample(), base)
        val east =
            preview.rows.first { it.kind == WorksheetRowKind.Group && it.label == "region: East" }

        assertEquals(2, preview.rows.count { it.kind == WorksheetRowKind.Group && it.depth == 0 })
        assertEquals(30.0, (east.cells.last().value as ResultCell.FloatCell).value)

        val collapsed =
            applyWorksheet(sample(), base.copy(collapsedGroupPaths = setOf(east.pathKey)))
        assertTrue(
            collapsed.rows.none { it.kind == WorksheetRowKind.Detail && it.pathKey == "row:0" },
        )
    }

    @Test
    fun numericBinsAndMemberFiltersUseTypedBuckets() {
        val preview =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    groups =
                        listOf(
                            WorksheetGroup(
                                "amount-bin",
                                "amount",
                                grouping = PivotGrouping.NumberBin("10"),
                            ),
                        ),
                    filters =
                        listOf(
                            WorksheetFilter(
                                "region-filter",
                                "region",
                                op = WorksheetFilterOp.Members,
                                includedKeys = setOf("East"),
                            ),
                        ),
                ),
            )

        assertEquals(
            listOf("amount: 10 – 20", "amount: 20 – 30"),
            preview.rows.filter { it.kind == WorksheetRowKind.Group }.map { it.label },
        )
        assertEquals(2, preview.rows.count { it.kind == WorksheetRowKind.Detail })
    }

    @Test
    fun memberFiltersMatchDocumentedCellValuesAndInternalKeys() {
        val sample =
            QueryResult(
                columns = listOf(ResultColumn("event", "varchar"), ResultColumn("n", "int")),
                rows =
                    listOf(
                        listOf(ResultCell.text("view"), ResultCell.IntegerCell(1)),
                        listOf(ResultCell.text("click"), ResultCell.IntegerCell(2)),
                    ),
                rowCount = 2,
                truncated = false,
                warnings = emptyList(),
            )

        fun matched(keys: Set<String>, column: String = "event"): Int =
            applyWorksheet(
                    sample,
                    WorksheetConfig(
                        filters =
                            listOf(
                                WorksheetFilter(
                                    "members",
                                    column,
                                    op = WorksheetFilterOp.Members,
                                    includedKeys = keys,
                                ),
                            ),
                    ),
                )
                .rows
                .count { it.kind == WorksheetRowKind.Detail }

        assertEquals(1, matched(setOf("view")))
        assertEquals(1, matched(setOf("1"), column = "n"))
        assertEquals(1, matched(setOf(pivotCellKey(ResultCell.text("click")))))
        assertEquals(2, matched(setOf("view", "click")))
    }

    @Test
    fun groupedDateAndNumericBucketSortsUseTypedBucketOrder() {
        val dateSample =
            QueryResult(
                columns = listOf(ResultColumn("day", "date"), ResultColumn("amount", "decimal")),
                rows =
                    listOf(
                        listOf(ResultCell.text("2026-04-01"), ResultCell.FloatCell(10.0)),
                        listOf(ResultCell.text("2026-01-01"), ResultCell.FloatCell(2.0)),
                        listOf(ResultCell.text("2026-02-01"), ResultCell.FloatCell(20.0)),
                    ),
                rowCount = 3,
                truncated = false,
                warnings = emptyList(),
            )
        val monthPreview =
            applyWorksheet(
                dateSample,
                WorksheetConfig(
                    groups =
                        listOf(
                            WorksheetGroup(
                                "month",
                                "day",
                                grouping = PivotGrouping.Date(DateGroupUnit.Month),
                            ),
                        ),
                    sorts = listOf(WorksheetSort(WorksheetValueRef.Column("day"))),
                ),
            )
        val binPreview =
            applyWorksheet(
                dateSample,
                WorksheetConfig(
                    groups =
                        listOf(
                            WorksheetGroup(
                                "amount-bin",
                                "amount",
                                grouping = PivotGrouping.NumberBin("2"),
                            ),
                        ),
                    sorts = listOf(WorksheetSort(WorksheetValueRef.Column("amount"))),
                ),
            )

        assertEquals(
            listOf("day: Jan 2026", "day: Feb 2026", "day: Apr 2026"),
            monthPreview.rows.filter { it.kind == WorksheetRowKind.Group }.map { it.label },
        )
        assertEquals(
            listOf("amount: 2 – 4", "amount: 10 – 12", "amount: 20 – 22"),
            binPreview.rows.filter { it.kind == WorksheetRowKind.Group }.map { it.label },
        )
    }

    @Test
    fun rowFormulaSupportsFieldsNullsAndErrors() {
        val preview =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    calculations =
                        listOf(
                            WorksheetCalculation.RowFormula("net", "Net", "[amount] - [discount]"),
                            WorksheetCalculation.RowFormula("bad", "Bad", "[amount] / 0"),
                        ),
                ),
            )
        val first = preview.rows.first()

        assertEquals(
            8.0,
            (first.cells[first.cells.lastIndex - 1].value as ResultCell.FloatCell).value,
        )
        assertEquals("Division by zero", first.cells.last().error)
        assertTrue(
            preview.rows[2].cells[preview.rows[2].cells.lastIndex - 1].value is ResultCell.Null,
        )
        assertEquals(sample().rowCount, preview.calculationErrorCount)
    }

    @Test
    fun aggregateAndGroupFormulaComposeByCalculationId() {
        val preview =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    groups = listOf(WorksheetGroup("g", "region")),
                    calculations =
                        listOf(
                            WorksheetCalculation.Aggregate(
                                "sum",
                                "Revenue",
                                WorksheetAggregateFn.Sum,
                                "amount",
                                "region",
                            ),
                            WorksheetCalculation.Aggregate(
                                "count",
                                "Orders",
                                WorksheetAggregateFn.Count,
                                groupColumn = "region",
                            ),
                            WorksheetCalculation.GroupFormula(
                                "avg",
                                "Average",
                                "[sum] / [count]",
                                "region",
                            ),
                        ),
                ),
            )
        val east =
            preview.rows.first { it.kind == WorksheetRowKind.Group && it.label == "region: East" }

        assertEquals(15.0, (east.cells.last().value as ResultCell.FloatCell).value)
    }

    @Test
    fun allAggregateFunctionsHandleDuplicates() {
        val calculations =
            listOf(
                WorksheetCalculation.Aggregate(
                    "count",
                    "Count",
                    WorksheetAggregateFn.Count,
                    "amount",
                ),
                WorksheetCalculation.Aggregate(
                    "distinct",
                    "Distinct",
                    WorksheetAggregateFn.CountDistinct,
                    "amount",
                ),
                WorksheetCalculation.Aggregate("sum", "Sum", WorksheetAggregateFn.Sum, "amount"),
                WorksheetCalculation.Aggregate(
                    "average",
                    "Average",
                    WorksheetAggregateFn.Average,
                    "amount",
                ),
                WorksheetCalculation.Aggregate(
                    "minimum",
                    "Minimum",
                    WorksheetAggregateFn.Minimum,
                    "amount",
                ),
                WorksheetCalculation.Aggregate(
                    "maximum",
                    "Maximum",
                    WorksheetAggregateFn.Maximum,
                    "amount",
                ),
            )
        val total =
            applyWorksheet(sample(), WorksheetConfig(calculations = calculations)).rows.last()

        assertEquals(3L, (total.cells[5].value as ResultCell.IntegerCell).value)
        assertEquals(2L, (total.cells[6].value as ResultCell.IntegerCell).value)
        assertEquals(50.0, (total.cells[7].value as ResultCell.FloatCell).value)
        assertEquals(10.0, (total.cells[9].value as ResultCell.FloatCell).value)
        assertEquals(20.0, (total.cells[10].value as ResultCell.FloatCell).value)
    }

    @Test
    fun runningTotalAndPreviousValueUseVisibleSortAndPartition() {
        val preview =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    sorts = listOf(WorksheetSort(WorksheetValueRef.Column("day"))),
                    calculations =
                        listOf(
                            WorksheetCalculation.Window(
                                id = "running",
                                label = "Running",
                                fn = WorksheetWindowFn.RunningTotal,
                                source = WorksheetValueRef.Column("amount"),
                                restartColumns = listOf("region"),
                            ),
                            WorksheetCalculation.Window(
                                id = "previous",
                                label = "Previous",
                                fn = WorksheetWindowFn.PreviousValue,
                                source = WorksheetValueRef.Column("amount"),
                                restartColumns = listOf("region"),
                            ),
                        ),
                ),
            )
        val east =
            preview.rows.filter { row ->
                row.kind == WorksheetRowKind.Detail &&
                    (row.cells[1].value as? ResultCell.TextCell)?.value?.text == "East"
            }

        assertEquals(
            listOf(10.0, 30.0),
            east.map { (it.cells[it.cells.lastIndex - 1].value as ResultCell.FloatCell).value },
        )
        assertTrue(east.first().cells.last().value is ResultCell.Null)
        assertEquals(10.0, (east.last().cells.last().value as ResultCell.FloatCell).value)
    }

    @Test
    fun windowPartitionsKeepDelimiterValuesDistinct() {
        val sample =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("first", "varchar"),
                        ResultColumn("second", "varchar"),
                        ResultColumn("sequence", "int"),
                        ResultColumn("amount", "decimal"),
                    ),
                rows =
                    listOf(
                        listOf(
                            ResultCell.text("a|TextCell:b"),
                            ResultCell.text("c"),
                            ResultCell.IntegerCell(1),
                            ResultCell.FloatCell(10.0),
                        ),
                        listOf(
                            ResultCell.text("a"),
                            ResultCell.text("b|TextCell:c"),
                            ResultCell.IntegerCell(2),
                            ResultCell.FloatCell(20.0),
                        ),
                    ),
                rowCount = 2,
                truncated = false,
                warnings = emptyList(),
            )
        val preview =
            applyWorksheet(
                sample,
                WorksheetConfig(
                    sorts = listOf(WorksheetSort(WorksheetValueRef.Column("sequence"))),
                    calculations =
                        listOf(
                            WorksheetCalculation.Window(
                                id = "running",
                                label = "Running",
                                fn = WorksheetWindowFn.RunningTotal,
                                source = WorksheetValueRef.Column("amount"),
                                restartColumns = listOf("first", "second"),
                            ),
                        ),
                ),
            )

        assertEquals(
            listOf(10.0, 20.0),
            preview.rows.map { (it.cells.last().value as ResultCell.FloatCell).value },
        )
    }

    @Test
    fun runningAverageDifferenceAndAscendingRankWorkOnDetailRows() {
        val preview =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    sorts = listOf(WorksheetSort(WorksheetValueRef.Column("day"))),
                    calculations =
                        listOf(
                            WorksheetCalculation.Window(
                                "average",
                                "Running average",
                                WorksheetWindowFn.RunningAverage,
                                WorksheetValueRef.Column("amount"),
                            ),
                            WorksheetCalculation.Window(
                                "difference",
                                "Difference",
                                WorksheetWindowFn.DifferenceFromPrevious,
                                WorksheetValueRef.Column("amount"),
                            ),
                            WorksheetCalculation.Window(
                                "rank",
                                "Rank",
                                WorksheetWindowFn.RankAscending,
                                WorksheetValueRef.Column("amount"),
                            ),
                        ),
                ),
            )
        val rows = preview.rows.filter { it.kind == WorksheetRowKind.Detail }

        assertEquals(
            listOf(10.0, 15.0, 50.0 / 3.0),
            rows.map { (it.cells[it.cells.size - 3].value as ResultCell.FloatCell).value },
        )
        assertTrue(rows.first().cells[rows.first().cells.size - 2].value is ResultCell.Null)
        assertEquals(
            listOf(1.0, 2.0, 2.0),
            rows.map { (it.cells.last().value as ResultCell.FloatCell).value },
        )
    }

    @Test
    fun percentRankAndGroupWindowsAreDeterministic() {
        val preview =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    groups = listOf(WorksheetGroup("g", "region")),
                    sorts = listOf(WorksheetSort(WorksheetValueRef.Column("region"))),
                    calculations =
                        listOf(
                            WorksheetCalculation.Aggregate(
                                "sum",
                                "Revenue",
                                WorksheetAggregateFn.Sum,
                                "amount",
                                "region",
                            ),
                            WorksheetCalculation.Window(
                                "share",
                                "Share",
                                WorksheetWindowFn.PercentOfTotal,
                                WorksheetValueRef.Calculation("sum"),
                                WorksheetGrain.GroupRows,
                                "region",
                            ),
                            WorksheetCalculation.Window(
                                "rank",
                                "Rank",
                                WorksheetWindowFn.RankDescending,
                                WorksheetValueRef.Calculation("sum"),
                                WorksheetGrain.GroupRows,
                                "region",
                            ),
                        ),
                ),
            )
        val groups = preview.rows.filter { it.kind == WorksheetRowKind.Group }

        assertEquals(2, groups.size)
        assertEquals(
            0.6,
            (groups
                    .first { it.label == "region: East" }
                    .cells[groups.first().cells.lastIndex - 1]
                    .value as ResultCell.FloatCell)
                .value,
        )
        assertEquals(
            1.0,
            (groups.first { it.label == "region: East" }.cells.last().value as ResultCell.FloatCell)
                .value,
        )
    }

    @Test
    fun groupWindowUsesVisibleAggregateSortOrder() {
        val preview =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    groups = listOf(WorksheetGroup("g", "region")),
                    sorts =
                        listOf(WorksheetSort(WorksheetValueRef.Calculation("sum"), SortDir.Desc)),
                    calculations =
                        listOf(
                            WorksheetCalculation.Aggregate(
                                "sum",
                                "Revenue",
                                WorksheetAggregateFn.Sum,
                                "amount",
                                "region",
                            ),
                            WorksheetCalculation.Window(
                                "running",
                                "Running",
                                WorksheetWindowFn.RunningTotal,
                                WorksheetValueRef.Calculation("sum"),
                                WorksheetGrain.GroupRows,
                                "region",
                            ),
                        ),
                ),
            )
        val groups = preview.rows.filter { it.kind == WorksheetRowKind.Group }

        assertEquals(listOf("region: East", "region: West"), groups.map { it.label })
        assertEquals(
            listOf(30.0, 50.0),
            groups.map { (it.cells.last().value as ResultCell.FloatCell).value },
        )
    }

    @Test
    fun orderedWindowWithoutSortWarnsAndLeavesNulls() {
        val preview =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    calculations =
                        listOf(
                            WorksheetCalculation.Window(
                                "run",
                                "Running",
                                WorksheetWindowFn.RunningAverage,
                                WorksheetValueRef.Column("amount"),
                            ),
                        ),
                ),
            )

        assertTrue(preview.warnings.any { it.contains("needs a worksheet sort") })
        assertTrue(preview.rows.all { it.cells.last().value is ResultCell.Null })
    }

    @Test
    fun circularReferencesProduceWarning() {
        val preview =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    calculations =
                        listOf(
                            WorksheetCalculation.GroupFormula("a", "A", "[b] + 1"),
                            WorksheetCalculation.GroupFormula("b", "B", "[a] + 1"),
                        ),
                ),
            )

        assertTrue(preview.warnings.any { it.contains("circular") })
    }

    @Test
    fun querySampleWarningsAreNotCopiedIntoWorksheetPreview() {
        val preview =
            applyWorksheet(
                sample()
                    .copy(warnings = listOf("No columns selected — query will select all columns")),
                WorksheetConfig(),
            )

        assertEquals(emptyList(), preview.warnings)
    }

    @Test
    fun textFiltersAndMissingColumnsPreserveNullAndCaseInsensitiveSemantics() {
        val textFiltered =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    filters =
                        listOf(
                            WorksheetFilter(
                                "f-contains",
                                "name",
                                op = WorksheetFilterOp.Contains,
                                value = "RAV",
                            ),
                            WorksheetFilter(
                                "f-starts",
                                "region",
                                op = WorksheetFilterOp.StartsWith,
                                value = "ea",
                            ),
                            WorksheetFilter(
                                "f-ends",
                                "day",
                                op = WorksheetFilterOp.EndsWith,
                                value = "-02",
                            ),
                            WorksheetFilter(
                                "f-not-null",
                                "discount",
                                op = WorksheetFilterOp.IsNotNull,
                            ),
                        ),
                ),
            )
        assertEquals(listOf("Bravo"), textFiltered.detailValues("name"))

        val missingNull =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    filters =
                        listOf(
                            WorksheetFilter("f-missing", "missing", op = WorksheetFilterOp.IsNull),
                            WorksheetFilter(
                                "f-discount-null",
                                "discount",
                                op = WorksheetFilterOp.IsNull,
                            ),
                        ),
                ),
            )
        assertEquals(listOf("Cyan"), missingNull.detailValues("name"))
    }

    @Test
    fun formulaCyclesAreDetectedAcrossLabelReferences() {
        val rowCycle =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    calculations =
                        listOf(
                            WorksheetCalculation.RowFormula("r1", "First", "[Second] + 1"),
                            WorksheetCalculation.RowFormula("r2", "Second", "[First] + 1"),
                        ),
                ),
            )
        assertTrue("Calculated columns contain a circular reference" in rowCycle.warnings)

        val selfRowCycle =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    calculations =
                        listOf(
                            WorksheetCalculation.RowFormula("r1", "First", "[First] + 1"),
                        ),
                ),
            )
        assertTrue("Calculated columns contain a circular reference" in selfRowCycle.warnings)

        val groupCycle =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    groups = listOf(WorksheetGroup("g", "region")),
                    calculations =
                        listOf(
                            WorksheetCalculation.GroupFormula(
                                "g1",
                                "Alpha",
                                "[Beta] + 1",
                                "region",
                            ),
                            WorksheetCalculation.GroupFormula(
                                "g2",
                                "Beta",
                                "[Alpha] + 1",
                                "region",
                            ),
                        ),
                ),
            )
        assertTrue("Calculated columns contain a circular reference" in groupCycle.warnings)

        val duplicateLabelRowCycle =
            applyWorksheet(
                duplicateDisplaySample(),
                WorksheetConfig(
                    calculations =
                        listOf(
                            WorksheetCalculation.RowFormula("r1", "amount", "[Second] + 1"),
                            WorksheetCalculation.RowFormula("r2", "Second", "[amount] + 1"),
                        ),
                ),
            )
        assertTrue(
            "Calculated columns contain a circular reference" in duplicateLabelRowCycle.warnings,
        )

        val groupCycleMatchingRowId =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    groups = listOf(WorksheetGroup("g", "region")),
                    calculations =
                        listOf(
                            WorksheetCalculation.RowFormula("r1", "Row One", "[amount] * 2"),
                            WorksheetCalculation.GroupFormula(
                                "g1",
                                "r1",
                                "[Beta] + 1",
                                "region",
                            ),
                            WorksheetCalculation.GroupFormula(
                                "g2",
                                "Beta",
                                "[r1] + 1",
                                "region",
                            ),
                        ),
                ),
            )
        assertTrue(
            "Calculated columns contain a circular reference" in groupCycleMatchingRowId.warnings,
        )
    }

    @Test
    fun formulaTokensAvoidRawColumnCollisionsAndPrecedingFiltersAfterEditingIndex() {
        val prefixedSample =
            QueryResult(
                columns = listOf(ResultColumn("t0__amount", "decimal")),
                rows = listOf(listOf(ResultCell.FloatCell(10.0))),
                rowCount = 1,
                truncated = false,
                warnings = emptyList(),
            )
        val first = WorksheetCalculation.RowFormula("c1", "t0__amount", "[amount] * 2")
        val second = WorksheetCalculation.RowFormula("c2", "Later", "[c1] + 1")

        val tokens = worksheetFormulaTokens(prefixedSample.columns, listOf(first))
        assertEquals(listOf("amount" to "amount", "c1" to "t0__amount"), tokens)

        val sqlPrefixedSample =
            QueryResult(
                columns = listOf(ResultColumn("wide_rows__indexed_key", "int")),
                rows = listOf(listOf(ResultCell.IntegerCell(7))),
                rowCount = 1,
                truncated = false,
                warnings = emptyList(),
            )
        val sqlTables = listOf(com.safedb.model.TableRef("safedb_lab", "wide_rows", "wide_rows"))
        assertEquals(
            listOf("indexed_key" to "indexed_key"),
            worksheetFormulaTokens(sqlPrefixedSample.columns, emptyList(), sqlTables),
        )
        val sqlPreview =
            applyWorksheet(
                sqlPrefixedSample,
                WorksheetConfig(
                    calculations =
                        listOf(
                            WorksheetCalculation.RowFormula(
                                "s1",
                                "Doubled",
                                "[indexed_key] * 2",
                            ),
                            WorksheetCalculation.RowFormula(
                                "s2",
                                "Legacy",
                                "[wide_rows__indexed_key] * 2",
                            ),
                        ),
                ),
                tables = sqlTables,
            )
        assertEquals(0, sqlPreview.calculationErrorCount)
        assertEquals(14.0, (sqlPreview.rows.single().cells[1].value as ResultCell.FloatCell).value)
        assertEquals(14.0, (sqlPreview.rows.single().cells[2].value as ResultCell.FloatCell).value)

        val values =
            worksheetFormulaValues(
                sampleColumns = prefixedSample.columns,
                sourceValue = { java.math.BigDecimal.TEN },
                priorCalculations = listOf(first),
                calculationValue = { java.math.BigDecimal.valueOf(20) },
            )
        assertEquals(java.math.BigDecimal.TEN, values["t0__amount"])
        assertEquals(java.math.BigDecimal.valueOf(20), values["c1"])

        val calcs = listOf(first, second)
        assertEquals(emptyList(), precedingWorksheetCalculations(calcs, "c1"))
        assertEquals(listOf(first), precedingWorksheetCalculations(calcs, "c2"))
        assertEquals(calcs, precedingWorksheetCalculations(calcs, null))

        val calcNamedAmount = WorksheetCalculation.RowFormula("r1", "amount", "[t0__amount] * 2")
        assertEquals(
            listOf(
                "t0.amount" to "t0.amount",
                "t1.amount" to "t1.amount",
                "amount" to "amount",
            ),
            worksheetFormulaTokens(duplicateDisplaySample().columns, listOf(calcNamedAmount)),
        )
    }

    @Test
    fun joinedTableFormulaTokensDisambiguateDuplicateColumnsAndEvaluateBothQualifiedAndLegacyRefs() {
        val tables =
            listOf(
                com.safedb.model.TableRef("safedb_test", "orders", "t0"),
                com.safedb.model.TableRef("safedb_test", "customers", "t1"),
            )
        val joinedSample =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("t0__id", "int"),
                        ResultColumn("t1__id", "int"),
                        ResultColumn("t0__total", "decimal"),
                    ),
                rows =
                    listOf(
                        listOf(
                            ResultCell.IntegerCell(12),
                            ResultCell.IntegerCell(10),
                            ResultCell.FloatCell(97.64),
                        ),
                    ),
                rowCount = 1,
                truncated = false,
                warnings = emptyList(),
            )

        assertEquals(
            listOf(
                "orders.id" to "orders.id",
                "customers.id" to "customers.id",
                "total" to "total",
            ),
            worksheetFormulaTokens(joinedSample.columns, emptyList(), tables),
        )

        val preview =
            applyWorksheet(
                joinedSample,
                WorksheetConfig(
                    calculations =
                        listOf(
                            WorksheetCalculation.RowFormula(
                                "qualified",
                                "SumIds",
                                "[orders.id] + [customers.id]",
                            ),
                            WorksheetCalculation.RowFormula(
                                "legacy",
                                "LegacyIds",
                                "[t0__id] + [t1__id]",
                            ),
                        ),
                ),
                tables = tables,
            )
        assertEquals(0, preview.calculationErrorCount)
        assertEquals(22.0, (preview.rows.single().cells[3].value as ResultCell.FloatCell).value)
        assertEquals(22.0, (preview.rows.single().cells[4].value as ResultCell.FloatCell).value)

        // Ensure a display label matching another column's raw name does not alias it.
        val collidingSample =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("t0__id", "int"),
                        ResultColumn("id", "int"),
                    ),
                rows =
                    listOf(
                        listOf(ResultCell.IntegerCell(1), ResultCell.IntegerCell(99)),
                    ),
                rowCount = 1,
                truncated = false,
                warnings = emptyList(),
            )
        val singleTable = listOf(com.safedb.model.TableRef("safedb_test", "orders", "t0"))
        val values =
            worksheetFormulaValues(
                sampleColumns = collidingSample.columns,
                sourceValue = { col ->
                    if (col == "t0__id") java.math.BigDecimal.ONE
                    else java.math.BigDecimal.valueOf(99)
                },
                priorCalculations = emptyList(),
                calculationValue = { null },
                tables = singleTable,
            )
        assertEquals(java.math.BigDecimal.valueOf(99), values["id"])
        assertEquals(java.math.BigDecimal.ONE, values["orders.id"])
    }

    @Test
    fun chainedMultiRowFormulasResolveCollidingLabelsIdsAndIncrementalDuplicates() {
        val multiRowSample =
            duplicateDisplaySample()
                .copy(
                    rows =
                        listOf(
                            listOf(ResultCell.FloatCell(10.0), ResultCell.FloatCell(20.0)),
                            listOf(ResultCell.FloatCell(5.0), ResultCell.FloatCell(15.0)),
                        ),
                    rowCount = 2,
                )
        val preview =
            applyWorksheet(
                multiRowSample,
                WorksheetConfig(
                    calculations =
                        listOf(
                            WorksheetCalculation.RowFormula(
                                "r1",
                                "amount",
                                "[t0__amount] + [t1__amount]",
                            ),
                            WorksheetCalculation.RowFormula("r2", "t0__amount", "[amount] * 2"),
                            WorksheetCalculation.RowFormula(
                                "r3",
                                "Combined",
                                "[r2] + [t0__amount]",
                            ),
                            WorksheetCalculation.RowFormula("r4", "Combined", "[Combined] + 1"),
                            WorksheetCalculation.RowFormula("r5", "AfterDup", "[Combined] + 1"),
                            WorksheetCalculation.RowFormula("r6", "AfterDupById", "[r3] + [r4]"),
                        ),
                ),
            )

        assertEquals(emptyList(), preview.warnings)
        assertEquals(2, preview.calculationErrorCount)
        assertEquals(
            listOf(30.0, 20.0),
            preview.rows.map { (it.cells[2].value as ResultCell.FloatCell).value },
        )
        assertEquals(
            listOf(60.0, 40.0),
            preview.rows.map { (it.cells[3].value as ResultCell.FloatCell).value },
        )
        assertEquals(
            listOf(70.0, 45.0),
            preview.rows.map { (it.cells[4].value as ResultCell.FloatCell).value },
        )
        assertEquals(
            listOf(71.0, 46.0),
            preview.rows.map { (it.cells[5].value as ResultCell.FloatCell).value },
        )
        assertEquals(
            listOf("Unknown field 'Combined'", "Unknown field 'Combined'"),
            preview.rows.map { it.cells[6].error },
        )
        assertEquals(
            listOf(141.0, 91.0),
            preview.rows.map { (it.cells[7].value as ResultCell.FloatCell).value },
        )
    }

    @Test
    fun groupedSortByCalculationDoesNotInflateCalculationErrorCount() {
        val sampleWithZero =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("region", "varchar"),
                        ResultColumn("amount", "decimal"),
                        ResultColumn("denom", "decimal"),
                    ),
                rows =
                    listOf(
                        listOf(
                            ResultCell.text("East"),
                            ResultCell.FloatCell(10.0),
                            ResultCell.FloatCell(0.0),
                        ),
                        listOf(
                            ResultCell.text("West"),
                            ResultCell.FloatCell(20.0),
                            ResultCell.FloatCell(0.0),
                        ),
                        listOf(
                            ResultCell.text("North"),
                            ResultCell.FloatCell(30.0),
                            ResultCell.FloatCell(2.0),
                        ),
                        listOf(
                            ResultCell.text("South"),
                            ResultCell.FloatCell(40.0),
                            ResultCell.FloatCell(4.0),
                        ),
                    ),
                rowCount = 4,
                truncated = false,
                warnings = emptyList(),
            )
        val preview =
            applyWorksheet(
                sampleWithZero,
                WorksheetConfig(
                    groups = listOf(WorksheetGroup("g", "region")),
                    sorts =
                        listOf(WorksheetSort(WorksheetValueRef.Calculation("ratio"), SortDir.Desc)),
                    calculations =
                        listOf(
                            WorksheetCalculation.Aggregate(
                                "sum_amt",
                                "Sum Amt",
                                WorksheetAggregateFn.Sum,
                                "amount",
                                "region",
                            ),
                            WorksheetCalculation.Aggregate(
                                "sum_den",
                                "Sum Den",
                                WorksheetAggregateFn.Sum,
                                "denom",
                                "region",
                            ),
                            WorksheetCalculation.GroupFormula(
                                "ratio",
                                "Ratio",
                                "[sum_amt] / [sum_den]",
                                "region",
                            ),
                        ),
                ),
            )

        // Exactly 2 failing groups (East and West); GrandTotal is skipped because groupColumn ==
        // "region"
        // wait: GrandTotal runs GroupFormula unconditionally when entry.kind == GrandTotal, and
        // sum_den=6 != 0,
        // so only East and West fail -> exact count is 2 (not inflated by sort comparisons).
        assertEquals(2, preview.calculationErrorCount)

        // Verify valid calculation sort order (North=15.0, South=10.0, then nulls).
        val orderedGroupLabels =
            preview.rows.filter { it.kind == WorksheetRowKind.Group }.map { it.label }
        assertEquals(
            listOf("region: North", "region: South"),
            orderedGroupLabels.take(2),
        )
    }

    @Test
    fun windowForwardReferencesComputeInTopologicalOrderWhileCyclesStayNullWithWarning() {
        val forwardRefPreview =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    sorts = listOf(WorksheetSort(WorksheetValueRef.Column("day"))),
                    calculations =
                        listOf(
                            WorksheetCalculation.Window(
                                id = "w1",
                                label = "W1 Diff",
                                fn = WorksheetWindowFn.DifferenceFromPrevious,
                                source = WorksheetValueRef.Calculation("w2"),
                            ),
                            WorksheetCalculation.Window(
                                id = "w2",
                                label = "W2 Running",
                                fn = WorksheetWindowFn.RunningTotal,
                                source = WorksheetValueRef.Column("amount"),
                            ),
                        ),
                ),
            )
        assertTrue(forwardRefPreview.warnings.isEmpty())
        val w1Idx = forwardRefPreview.columns.indexOfFirst { it.calculationId == "w1" }
        val w2Idx = forwardRefPreview.columns.indexOfFirst { it.calculationId == "w2" }
        // Sorted by day: 2026-01-01 (Acme=10), 2026-01-01 (Cyan=20), 2026-01-02 (Bravo=20)
        // w2 = [10, 30, 50]; w1 = [Null, 20, 20]
        assertEquals(
            listOf(10.0, 30.0, 50.0),
            forwardRefPreview.rows.map { (it.cells[w2Idx].value as ResultCell.FloatCell).value },
        )
        assertTrue(forwardRefPreview.rows[0].cells[w1Idx].value is ResultCell.Null)
        assertEquals(
            20.0,
            (forwardRefPreview.rows[1].cells[w1Idx].value as ResultCell.FloatCell).value,
        )
        assertEquals(
            20.0,
            (forwardRefPreview.rows[2].cells[w1Idx].value as ResultCell.FloatCell).value,
        )

        // Cyclic window calculations warn and stay Null while non-cyclic window still computes.
        val cyclicPreview =
            applyWorksheet(
                sample(),
                WorksheetConfig(
                    sorts = listOf(WorksheetSort(WorksheetValueRef.Column("day"))),
                    calculations =
                        listOf(
                            WorksheetCalculation.Window(
                                id = "w1",
                                label = "W1",
                                fn = WorksheetWindowFn.RunningTotal,
                                source = WorksheetValueRef.Calculation("w2"),
                            ),
                            WorksheetCalculation.Window(
                                id = "w2",
                                label = "W2",
                                fn = WorksheetWindowFn.RunningTotal,
                                source = WorksheetValueRef.Calculation("w1"),
                            ),
                            WorksheetCalculation.Window(
                                id = "w0",
                                label = "W0",
                                fn = WorksheetWindowFn.RunningTotal,
                                source = WorksheetValueRef.Column("amount"),
                            ),
                        ),
                ),
            )
        assertTrue("Calculated columns contain a circular reference" in cyclicPreview.warnings)
        val cW1 = cyclicPreview.columns.indexOfFirst { it.calculationId == "w1" }
        val cW2 = cyclicPreview.columns.indexOfFirst { it.calculationId == "w2" }
        val cW0 = cyclicPreview.columns.indexOfFirst { it.calculationId == "w0" }
        assertTrue(cyclicPreview.rows.all { it.cells[cW1].value is ResultCell.Null })
        assertTrue(cyclicPreview.rows.all { it.cells[cW2].value is ResultCell.Null })
        assertEquals(
            listOf(10.0, 30.0, 50.0),
            cyclicPreview.rows.map { (it.cells[cW0].value as ResultCell.FloatCell).value },
        )
    }

    @Test
    fun multiLevelGroupRowsWindowWithNullGroupColumnPartitionsEachDepthSeparately() {
        val multiLevelBase =
            WorksheetConfig(
                groups =
                    listOf(
                        WorksheetGroup("g1", "region"),
                        WorksheetGroup("g2", "day"),
                    ),
                sorts = listOf(WorksheetSort(WorksheetValueRef.Column("day"))),
                calculations =
                    listOf(
                        WorksheetCalculation.Aggregate(
                            id = "sum",
                            label = "Sum",
                            fn = WorksheetAggregateFn.Sum,
                            sourceColumn = "amount",
                            groupColumn = null,
                        ),
                        WorksheetCalculation.Window(
                            id = "share",
                            label = "Share",
                            fn = WorksheetWindowFn.PercentOfTotal,
                            source = WorksheetValueRef.Calculation("sum"),
                            grain = WorksheetGrain.GroupRows,
                            groupColumn = null,
                            restartColumns = emptyList(),
                        ),
                    ),
            )
        val preview = applyWorksheet(sample(), multiLevelBase)
        val shareIdx = preview.columns.indexOfFirst { it.calculationId == "share" }
        val regionGroups =
            preview.rows.filter { it.kind == WorksheetRowKind.Group && it.depth == 0 }
        val dayGroups = preview.rows.filter { it.kind == WorksheetRowKind.Group && it.depth == 1 }

        // sample(): East=30 (day1=10, day2=20), West=20 (day1=20). Total=50.
        assertEquals(2, regionGroups.size)
        assertEquals(
            1.0,
            regionGroups.sumOf { (it.cells[shareIdx].value as ResultCell.FloatCell).value },
            0.0001,
        )
        assertEquals(3, dayGroups.size)
        assertEquals(
            1.0,
            dayGroups.sumOf { (it.cells[shareIdx].value as ResultCell.FloatCell).value },
            0.0001,
        )

        // With restartColumns = ["region"], East's parent group row must not mix into East's day
        // child groups.
        val restartedPreview =
            applyWorksheet(
                sample(),
                multiLevelBase.copy(
                    calculations =
                        listOf(
                            multiLevelBase.calculations[0],
                            (multiLevelBase.calculations[1] as WorksheetCalculation.Window).copy(
                                restartColumns = listOf("region"),
                            ),
                        ),
                ),
            )
        val rShareIdx = restartedPreview.columns.indexOfFirst { it.calculationId == "share" }
        val eastParent =
            restartedPreview.rows.single {
                it.kind == WorksheetRowKind.Group && it.label == "region: East"
            }
        val eastDays =
            restartedPreview.rows.filter {
                it.kind == WorksheetRowKind.Group &&
                    it.depth == 1 &&
                    it.pathKey.startsWith("${eastParent.pathKey}/")
            }
        assertEquals(1.0, (eastParent.cells[rShareIdx].value as ResultCell.FloatCell).value, 0.0001)
        assertEquals(
            1.0,
            eastDays.sumOf { (it.cells[rShareIdx].value as ResultCell.FloatCell).value },
            0.0001,
        )
    }

    private fun duplicateDisplaySample(): QueryResult =
        QueryResult(
            columns =
                listOf(
                    ResultColumn("t0__amount", "decimal"),
                    ResultColumn("t1__amount", "decimal"),
                ),
            rows = listOf(listOf(ResultCell.FloatCell(10.0), ResultCell.FloatCell(20.0))),
            rowCount = 1,
            truncated = false,
            warnings = emptyList(),
        )

    private fun WorksheetPreview.detailValues(column: String): List<String> {
        val index = columns.indexOfFirst { it.sourceColumn == column }
        return rows
            .filter { it.kind == WorksheetRowKind.Detail }
            .map { row -> (row.cells[index].value as ResultCell.TextCell).value.text }
    }

    private fun QueryResult.filteredIndexes(filter: WorksheetFilter): List<Int> =
        applyWorksheet(this, WorksheetConfig(filters = listOf(filter))).rows.mapNotNull {
            it.sourceRowIndex
        }

    private fun sample(): QueryResult =
        QueryResult(
            columns =
                listOf(
                    ResultColumn("name", "varchar"),
                    ResultColumn("region", "varchar"),
                    ResultColumn("day", "date"),
                    ResultColumn("amount", "decimal"),
                    ResultColumn("discount", "decimal"),
                ),
            rows =
                listOf(
                    listOf(
                        ResultCell.text("Acme"),
                        ResultCell.text("East"),
                        ResultCell.text("2026-01-01"),
                        ResultCell.FloatCell(10.0),
                        ResultCell.FloatCell(2.0),
                    ),
                    listOf(
                        ResultCell.text("Bravo"),
                        ResultCell.text("East"),
                        ResultCell.text("2026-01-02"),
                        ResultCell.FloatCell(20.0),
                        ResultCell.FloatCell(1.0),
                    ),
                    listOf(
                        ResultCell.text("Cyan"),
                        ResultCell.text("West"),
                        ResultCell.text("2026-01-01"),
                        ResultCell.FloatCell(20.0),
                        ResultCell.Null,
                    ),
                ),
            rowCount = 3,
            truncated = false,
            warnings = emptyList(),
        )
}

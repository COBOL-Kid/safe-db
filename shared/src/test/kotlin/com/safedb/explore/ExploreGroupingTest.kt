package com.safedb.explore

import com.safedb.model.QueryResult
import com.safedb.model.ResultCell
import com.safedb.model.ResultColumn
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ExploreGroupingTest {
    @Test
    fun everyDateUnitBucketsIdenticallyInAllThreeEngines() {
        val sample = sample("2026-01-15", "2026-05-20", "2027-01-15 09:30:00")
        DateGroupUnit.entries.forEach { unit ->
            val grouping = PivotGrouping.Date(unit)
            val pivot = pivotBuckets(sample, "day", grouping)
            val worksheet = worksheetBuckets(sample, "day", grouping)
            val chart = chartBuckets(sample, "day", grouping)

            assertEquals(pivot, chart, "$unit keys and labels disagreed between pivot and chart")
            assertEquals(
                pivot.map { it.second },
                worksheet.map { it.second },
                "$unit labels disagreed between pivot and worksheet",
            )
            if (unit != DateGroupUnit.IsoWeek) {
                assertEquals(
                    pivot.map { it.first },
                    worksheet.map { it.first },
                    "$unit keys disagreed between pivot and worksheet",
                )
            }
        }
    }

    @Test
    fun isoWeekKeysKeepThePerEngineShapeSavedInCollapsePaths() {
        val sample = sample("2026-01-15")
        val grouping = PivotGrouping.Date(DateGroupUnit.IsoWeek)

        assertEquals(listOf("2026-W3" to "2026-W03"), pivotBuckets(sample, "day", grouping))
        assertEquals(listOf("2026-W3" to "2026-W03"), chartBuckets(sample, "day", grouping))
        assertEquals(listOf("2026-W03" to "2026-W03"), worksheetBuckets(sample, "day", grouping))
    }

    @Test
    fun whitespacePaddedDatesGroupInsteadOfFallingBackToInvalidDate() {
        val sample = sample(" 2026-01-15 ", "2026-01-20\t")
        val grouping = PivotGrouping.Date(DateGroupUnit.Month)
        val expected = listOf("2026-01" to "Jan 2026")

        assertEquals(expected, pivotBuckets(sample, "day", grouping))
        assertEquals(expected, worksheetBuckets(sample, "day", grouping))
        assertEquals(expected, chartBuckets(sample, "day", grouping))
        listOf(
                pivotPreview(sample, "day", grouping).warnings,
                worksheetPreview(sample, "day", grouping).warnings,
                chartPreview(sample, "day", grouping).warnings,
            )
            .forEach { warnings ->
                assertTrue(warnings.none { it.contains("grouped as dates") }, "$warnings")
            }
    }

    @Test
    fun unparseableDatesStillFallBackToOneInvalidBucketWithAWarning() {
        val sample = sample("not a date")
        val grouping = PivotGrouping.Date(DateGroupUnit.Day)
        val expected = listOf("<invalid-date>" to "(invalid date)")

        assertEquals(expected, pivotBuckets(sample, "day", grouping))
        assertEquals(expected, worksheetBuckets(sample, "day", grouping))
        assertEquals(expected, chartBuckets(sample, "day", grouping))
        listOf(
                pivotPreview(sample, "day", grouping).warnings,
                worksheetPreview(sample, "day", grouping).warnings,
                chartPreview(sample, "day", grouping).warnings,
            )
            .forEach { warnings ->
                assertEquals(
                    listOf("Field contains values that could not be grouped as dates"),
                    warnings,
                )
            }
    }

    @Test
    fun numberBinsBucketIdenticallyInAllThreeEngines() {
        val sample = sample("2026-01-15", "2026-01-16", "2026-01-17")
        val grouping = PivotGrouping.NumberBin("15", start = "5")
        val expected = listOf("20:15" to "20 – 35", "5:15" to "5 – 20")

        assertEquals(expected, pivotBuckets(sample, "amount", grouping))
        assertEquals(expected, worksheetBuckets(sample, "amount", grouping))
        assertEquals(expected, chartBuckets(sample, "amount", grouping))
    }

    @Test
    fun numberBinsTrimWhitespaceInSizeAndStartAcrossAllThreeEngines() {
        val sample = sample("2026-01-15", "2026-01-16", "2026-01-17")
        val grouping = PivotGrouping.NumberBin(" 15 ", start = " 5 ")
        val expected = listOf("20:15" to "20 – 35", "5:15" to "5 – 20")

        assertEquals(expected, pivotBuckets(sample, "amount", grouping))
        assertEquals(expected, worksheetBuckets(sample, "amount", grouping))
        assertEquals(expected, chartBuckets(sample, "amount", grouping))
        assertTrue(pivotPreview(sample, "amount", grouping).warnings.isEmpty())
        assertTrue(worksheetPreview(sample, "amount", grouping).warnings.isEmpty())
        assertTrue(chartPreview(sample, "amount", grouping).warnings.isEmpty())

        val fractional =
            QueryResult(
                columns = listOf(ResultColumn("amount", "decimal")),
                rows =
                    listOf(
                        listOf(ResultCell.FloatCell(0.25)),
                        listOf(ResultCell.FloatCell(0.75)),
                    ),
                rowCount = 2,
                truncated = false,
                warnings = emptyList(),
            )
        val fracGrouping = PivotGrouping.NumberBin(" 0.5 ", start = " 0 ")
        val expectedFrac = listOf("0:0.5" to "0 – 0.5", "0.5:0.5" to "0.5 – 1")
        assertEquals(expectedFrac, pivotBuckets(fractional, "amount", fracGrouping))
        assertEquals(expectedFrac, worksheetBuckets(fractional, "amount", fracGrouping))
        assertEquals(expectedFrac, chartBuckets(fractional, "amount", fracGrouping))
        assertTrue(pivotPreview(fractional, "amount", fracGrouping).warnings.isEmpty())
        assertTrue(worksheetPreview(fractional, "amount", fracGrouping).warnings.isEmpty())
        assertTrue(chartPreview(fractional, "amount", fracGrouping).warnings.isEmpty())
    }

    @Test
    fun fractionalAndNegativeNumberBinsSortNumericallyInPivotAndChart() {
        val sample =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("x", "varchar"),
                        ResultColumn("amount", "decimal"),
                    ),
                rows =
                    listOf(-1.2, 0.2, 0.7, 25.68, 87.34, 146.97, 501.23).map { value ->
                        listOf(ResultCell.text("row"), ResultCell.FloatCell(value))
                    },
                rowCount = 7,
                truncated = false,
                warnings = emptyList(),
            )
        val bin = PivotGrouping.NumberBin("0.5")
        val expectedLabels =
            listOf(
                "-1.5 – -1",
                "0 – 0.5",
                "0.5 – 1",
                "25.5 – 26",
                "87 – 87.5",
                "146.5 – 147",
                "501 – 501.5",
            )

        val pivotRows =
            applyExplore(
                sample,
                ExploreConfig(
                    rowDimensions = listOf(PivotDimension("amount", "Amount", grouping = bin)),
                    showColumnTotals = false,
                ),
            )
        assertEquals(expectedLabels, pivotRows.layout.rowEntries.map { it.label })

        val pivotCols =
            applyExplore(
                sample,
                ExploreConfig(
                    columnDimensions = listOf(PivotDimension("amount", "Amount", grouping = bin)),
                    showRowTotals = false,
                    showColumnTotals = false,
                ),
            )
        assertEquals(expectedLabels, pivotCols.layout.columnLeaves.map { it.labels.single() })

        val chart =
            applyVisualization(
                sample,
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("x", "X"),
                    series = VisualizationField("amount", "Amount", grouping = bin),
                    values = listOf(VisualizationMeasure.countRows()),
                ),
            )
        assertEquals(expectedLabels, chart.series.map { it.label })
    }

    @Test
    fun compareExploreBucketsOrdersNullThenNumericThenTextTransitively() {
        val buckets =
            listOf(
                ExploreBucket("<null>", "(blank)", "(blank)", null, null),
                ExploreBucket(
                    "negInf",
                    "-Infinity",
                    "-Infinity",
                    null,
                    ResultNumber.fromCell(ResultCell.FloatCell(Double.NEGATIVE_INFINITY), false),
                ),
                ExploreBucket(
                    "negTen",
                    "-10",
                    "-10",
                    -10.0,
                    ResultNumber.finite(BigDecimal("-10")),
                ),
                ExploreBucket("two", "2", "2", 2.0, ResultNumber.finite(BigDecimal("2"))),
                ExploreBucket("ten", "10", "10", 10.0, ResultNumber.finite(BigDecimal("10"))),
                ExploreBucket(
                    "posInf",
                    "Infinity",
                    "Infinity",
                    null,
                    ResultNumber.fromCell(ResultCell.FloatCell(Double.POSITIVE_INFINITY), false),
                ),
                ExploreBucket("date", "Jan 2026", "2026-01", 202601.0, null),
                ExploreBucket("<invalid-date>", "(invalid date)", "9999", null, null),
                ExploreBucket("alpha", "alpha", "alpha", null, null),
                ExploreBucket("beta", "Beta", "Beta", null, null),
            )

        assertEquals(
            listOf(
                "<null>",
                "negInf",
                "negTen",
                "two",
                "ten",
                "posInf",
                "date",
                "<invalid-date>",
                "alpha",
                "beta",
            ),
            buckets
                .reversed()
                .sortedWith { l, r -> compareExploreBuckets(l, r, ignoreCase = true) }
                .map { it.key },
        )
        // With ignoreCase = false, uppercase 'B' in "Beta" precedes lowercase 'a' in "alpha" after
        // '9'.
        assertTrue(compareExploreBuckets(buckets[8], buckets[9], ignoreCase = false) > 0)
        assertTrue(compareExploreBuckets(buckets[8], buckets[9], ignoreCase = true) < 0)

        for (i in buckets.indices) {
            for (j in i until buckets.size) {
                for (k in j until buckets.size) {
                    val ij = compareExploreBuckets(buckets[i], buckets[j], ignoreCase = true)
                    val jk = compareExploreBuckets(buckets[j], buckets[k], ignoreCase = true)
                    val ik = compareExploreBuckets(buckets[i], buckets[k], ignoreCase = true)
                    assertTrue(ij <= 0 && jk <= 0 && ik <= 0, "Expected transitivity for $i,$j,$k")
                }
            }
        }
    }

    private fun pivotPreview(sample: QueryResult, column: String, grouping: PivotGrouping) =
        applyExplore(
            sample,
            ExploreConfig(
                rowDimensions =
                    listOf(PivotDimension(column, "Field", id = "field", grouping = grouping)),
                showColumnTotals = false,
            ),
        )

    private fun worksheetPreview(sample: QueryResult, column: String, grouping: PivotGrouping) =
        applyWorksheet(
            sample,
            WorksheetConfig(groups = listOf(WorksheetGroup("g", column, "Field", grouping))),
        )

    private fun chartPreview(sample: QueryResult, column: String, grouping: PivotGrouping) =
        applyVisualization(
            sample,
            VisualizationConfig(
                chartType = ChartType.Bar,
                x = VisualizationField(column, "Field", grouping),
                values = listOf(VisualizationMeasure.countRows()),
            ),
        )

    private fun pivotBuckets(sample: QueryResult, column: String, grouping: PivotGrouping) =
        pivotPreview(sample, column, grouping)
            .layout
            .rowEntries
            .map { it.pathKey to it.label }
            .sortedBy { it.second }

    private fun worksheetBuckets(sample: QueryResult, column: String, grouping: PivotGrouping) =
        worksheetPreview(sample, column, grouping)
            .rows
            .filter { it.kind == WorksheetRowKind.Group }
            .map { it.pathKey to it.label.orEmpty().removePrefix("Field: ") }
            .sortedBy { it.second }

    private fun chartBuckets(sample: QueryResult, column: String, grouping: PivotGrouping) =
        chartPreview(sample, column, grouping)
            .marks
            .map { it.xKey to it.xLabel }
            .sortedBy { it.second }

    private fun sample(vararg days: String) =
        QueryResult(
            columns = listOf(ResultColumn("day", "date"), ResultColumn("amount", "decimal")),
            rows =
                days.mapIndexed { index, day ->
                    listOf(ResultCell.text(day), ResultCell.IntegerCell((index + 1) * 10L))
                },
            rowCount = days.size,
            truncated = false,
            warnings = emptyList(),
        )
}

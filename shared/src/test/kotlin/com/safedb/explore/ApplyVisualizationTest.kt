package com.safedb.explore

import com.safedb.model.QueryResult
import com.safedb.model.ResultCell
import com.safedb.model.ResultColumn
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApplyVisualizationTest {
    @Test
    fun autoSelectsLineAndAggregatesWithLineage() {
        val preview =
            applyVisualization(
                sample(),
                VisualizationConfig(
                    x =
                        VisualizationField(
                            "created_at",
                            grouping = PivotGrouping.Date(DateGroupUnit.Month),
                        ),
                    values =
                        listOf(VisualizationMeasure("revenue", MeasureFn.Sum, "amount", "Revenue")),
                    sort = VisualizationSort(VisualizationSortTarget.Source, SortDir.Asc),
                ),
            )

        assertEquals(ChartType.Line, preview.chartType)
        assertEquals(listOf("Jan 2026", "Feb 2026"), preview.marks.map { it.xLabel })
        assertEquals(listOf(30.0, 60.0), preview.marks.map { it.y })
        assertEquals(listOf(0, 1), preview.marks.first().sourceRowIndices)
        assertTrue(preview.ready)
    }

    @Test
    fun barSupportsSeriesTopNAndMemberFilters() {
        val preview =
            applyVisualization(
                sample(),
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("status"),
                    values =
                        listOf(VisualizationMeasure("revenue", MeasureFn.Sum, "amount", "Revenue")),
                    series = VisualizationField("region"),
                    filters =
                        listOf(
                            PivotFilter.Members(
                                "region",
                                "region",
                                "Region",
                                setOf("West"),
                            ),
                        ),
                    topN = 10,
                ),
            )

        assertEquals(setOf("pending", "shipped"), preview.marks.map { it.xLabel }.toSet())
        assertTrue(preview.marks.all { it.seriesLabel == "West" })
        assertEquals(2, preview.marks.sumOf { it.sourceRowIndices.size })
    }

    @Test
    fun scatterUsesRawRowsAndOptionalSize() {
        val plainScatter =
            applyVisualization(
                sample(),
                VisualizationConfig(
                    chartType = ChartType.Scatter,
                    x = VisualizationField("amount"),
                    values =
                        listOf(
                            VisualizationMeasure(
                                "score",
                                MeasureFn.Sum,
                                "score",
                                "Score",
                                aggregate = false,
                            ),
                        ),
                ),
            )
        assertEquals(
            listOf("amount", "Score", "Source rows"),
            plainScatter.exportResult!!.columns.map { it.name },
        )

        val preview =
            applyVisualization(
                sample(),
                VisualizationConfig(
                    chartType = ChartType.Scatter,
                    x = VisualizationField("amount"),
                    values =
                        listOf(
                            VisualizationMeasure(
                                "score",
                                MeasureFn.Sum,
                                "score",
                                "Score",
                                aggregate = false,
                            ),
                        ),
                    series = VisualizationField("region"),
                    size = VisualizationField("amount"),
                ),
            )

        assertEquals(4, preview.marks.size)
        assertEquals(listOf(0), preview.marks.first().sourceRowIndices)
        assertEquals(10.0, preview.marks.first().xValue)
        assertEquals(1.0, preview.marks.first().y)
        assertEquals(10.0, preview.marks.first().size)
        val scatterExport = preview.exportResult!!
        assertEquals(
            listOf("amount", "Score", "Series", "Size", "Source rows"),
            scatterExport.columns.map { it.name },
        )
        assertEquals(ResultCell.FloatCell(10.0), scatterExport.rows.first()[3])
    }

    @Test
    fun histogramCreatesBinsAndPreservesRows() {
        val preview =
            applyVisualization(
                sample(),
                VisualizationConfig(
                    chartType = ChartType.Histogram,
                    x = VisualizationField("amount", grouping = PivotGrouping.NumberBin("10")),
                ),
            )

        assertEquals(listOf(10.0, 20.0, 30.0), preview.marks.map { it.xValue })
        assertEquals(listOf(1.0, 1.0, 2.0), preview.marks.map { it.y })
        assertEquals(4, preview.marks.sumOf { it.sourceRowIndices.size })
        val export = preview.exportResult!!
        assertEquals("integer", export.columns[2].dataType)
        assertEquals(
            listOf(1L, 1L, 2L).map(ResultCell::IntegerCell),
            export.rows.map { it[2] },
        )
    }

    @Test
    fun histogramSnapsExplicitAndAutomaticBinsToCleanMultiplesAndPreservesExplicitStart() {
        val decimalSample =
            QueryResult(
                columns = listOf(ResultColumn("line_total", "decimal")),
                rows =
                    listOf(17.1, 140.5, 250.0, 499.9, 1245.0, 4900.0).map {
                        listOf(ResultCell.float(it))
                    },
                rowCount = 6,
                truncated = false,
                warnings = emptyList(),
            )

        val explicitSize =
            applyVisualization(
                decimalSample,
                VisualizationConfig(
                    chartType = ChartType.Histogram,
                    x =
                        VisualizationField(
                            "line_total",
                            grouping = PivotGrouping.NumberBin(" 250 "),
                        ),
                ),
            )
        assertEquals(
            List(20) { index -> "${index * 250} – ${(index + 1) * 250}" },
            explicitSize.marks.map { it.xLabel },
        )
        assertEquals(
            mapOf(
                "0 – 250" to 2.0,
                "250 – 500" to 2.0,
                "1000 – 1250" to 1.0,
                "4750 – 5000" to 1.0,
            ),
            explicitSize.marks.filter { it.y > 0.0 }.associate { it.xLabel to it.y },
        )
        val emptyExplicitMarks = explicitSize.marks.filter { it.y == 0.0 }
        assertEquals(16, emptyExplicitMarks.size)
        assertTrue(
            emptyExplicitMarks.all { it.formattedY == "0" && it.sourceRowIndices.isEmpty() },
        )
        assertTrue(explicitSize.warnings.isEmpty())

        val explicitStart =
            applyVisualization(
                decimalSample,
                VisualizationConfig(
                    chartType = ChartType.Histogram,
                    x =
                        VisualizationField(
                            "line_total",
                            grouping = PivotGrouping.NumberBin("250", start = " 17 "),
                        ),
                ),
            )
        assertEquals("17 – 267", explicitStart.marks.first().xLabel)
        assertEquals(3.0, explicitStart.marks.first().y)
        assertEquals(20, explicitStart.marks.size)
        assertEquals("4767 – 5017", explicitStart.marks.last().xLabel)

        val autoBins =
            applyVisualization(
                decimalSample,
                VisualizationConfig(
                    chartType = ChartType.Histogram,
                    x = VisualizationField("line_total"),
                ),
            )
        // rough = (4900 - 17.1) / 5 = 976.58 -> nice step 1000, aligned to 0.
        assertEquals(
            listOf("0 – 1000", "1000 – 2000", "2000 – 3000", "3000 – 4000", "4000 – 5000"),
            autoBins.marks.map { it.xLabel },
        )
        assertEquals(listOf(4.0, 1.0, 0.0, 0.0, 1.0), autoBins.marks.map { it.y })

        val signedSample =
            QueryResult(
                columns = listOf(ResultColumn("delta", "decimal")),
                rows = listOf(-17.1, -5.0, 0.0, 17.1, 250.0).map { listOf(ResultCell.float(it)) },
                rowCount = 5,
                truncated = false,
                warnings = emptyList(),
            )
        val signedBins =
            applyVisualization(
                signedSample,
                VisualizationConfig(
                    chartType = ChartType.Histogram,
                    x = VisualizationField("delta", grouping = PivotGrouping.NumberBin("250")),
                ),
            )
        assertEquals(
            listOf("-250 – 0", "0 – 250", "250 – 500"),
            signedBins.marks.map { it.xLabel },
        )
        assertEquals(listOf(2.0, 2.0, 1.0), signedBins.marks.map { it.y })
    }

    @Test
    fun histogramOmitsEmptyBinsWithWarningWhenSpanExceedsCap() {
        val boundarySample =
            QueryResult(
                columns = listOf(ResultColumn("v", "decimal")),
                rows = listOf(0.0, 499.0).map { listOf(ResultCell.float(it)) },
                rowCount = 2,
                truncated = false,
                warnings = emptyList(),
            )
        val boundaryPreview =
            applyVisualization(
                boundarySample,
                VisualizationConfig(
                    chartType = ChartType.Histogram,
                    x = VisualizationField("v", grouping = PivotGrouping.NumberBin("1")),
                ),
            )
        assertEquals(500, boundaryPreview.marks.size)
        assertEquals("0 – 1", boundaryPreview.marks.first().xLabel)
        assertEquals("499 – 500", boundaryPreview.marks.last().xLabel)
        assertTrue(boundaryPreview.warnings.isEmpty())

        val overflowSample =
            QueryResult(
                columns = listOf(ResultColumn("v", "decimal")),
                rows = listOf(0.0, 10_000.0).map { listOf(ResultCell.float(it)) },
                rowCount = 2,
                truncated = false,
                warnings = emptyList(),
            )
        val overflowPreview =
            applyVisualization(
                overflowSample,
                VisualizationConfig(
                    chartType = ChartType.Histogram,
                    x = VisualizationField("v", grouping = PivotGrouping.NumberBin("10")),
                ),
            )
        assertEquals(listOf("0 – 10", "10000 – 10010"), overflowPreview.marks.map { it.xLabel })
        assertEquals(listOf(1.0, 1.0), overflowPreview.marks.map { it.y })
        assertTrue(
            overflowPreview.warnings.any {
                it.contains("Empty bins omitted") && it.contains("500")
            },
        )
    }

    @Test
    fun kpiFormatsValueAndExportsTransformedRow() {
        val preview =
            applyVisualization(
                sample(),
                VisualizationConfig(
                    chartType = ChartType.Kpi,
                    values =
                        listOf(
                            VisualizationMeasure(
                                "revenue",
                                MeasureFn.Sum,
                                "amount",
                                "Revenue",
                                numberFormat =
                                    PivotNumberFormat(NumberFormatKind.Number, decimals = 0),
                            ),
                        ),
                ),
            )

        assertEquals(90.0, preview.marks.single().y)
        assertEquals("90", preview.marks.single().formattedY)
        assertEquals(1, preview.exportResult?.rowCount)
        assertEquals(4, preview.marks.single().sourceRowIndices.size)
    }

    @Test
    fun incompleteEmptyAndInvalidConfigurationsStaySafe() {
        val empty = applyVisualization(sample(), VisualizationConfig())
        assertFalse(empty.ready)
        assertEquals("Choose a template or add fields to build a chart.", empty.blockingMessage)
        assertNull(empty.chartType)

        val incomplete =
            applyVisualization(
                sample(),
                VisualizationConfig(
                    chartType = ChartType.Scatter,
                    x = VisualizationField("status"),
                ),
            )
        assertFalse(incomplete.ready)
        assertTrue(incomplete.blockingMessage.orEmpty().contains("numeric X"))

        val noRows =
            applyVisualization(
                sample().copy(rows = emptyList(), rowCount = 0),
                VisualizationConfig(
                    chartType = ChartType.Kpi,
                    values = listOf(VisualizationMeasure.countRows()),
                ),
            )
        assertEquals("No rows to plot.", noRows.blockingMessage)
    }

    @Test
    fun multipleValuesAndSeriesAreRejectedClearly() {
        val preview =
            applyVisualization(
                sample(),
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("status"),
                    values =
                        listOf(
                            VisualizationMeasure("amount", MeasureFn.Sum, "amount"),
                            VisualizationMeasure.countRows(),
                        ),
                    series = VisualizationField("region"),
                ),
            )

        assertEquals(
            "Use either multiple values or a Series field, not both.",
            preview.blockingMessage,
        )
    }

    @Test
    fun querySampleWarningsAreNotCopiedIntoChartPreview() {
        val preview =
            applyVisualization(
                sample()
                    .copy(warnings = listOf("No columns selected — query will select all columns")),
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("status"),
                    values = listOf(VisualizationMeasure.countRows()),
                ),
            )

        assertEquals(emptyList(), preview.warnings)
    }

    @Test
    fun labelFiltersAndMissingColumnsFilterMarksConsistently() {
        val labelPreview =
            applyVisualization(
                sample(),
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("status"),
                    values = listOf(VisualizationMeasure("revenue", MeasureFn.Sum, "amount")),
                    filters =
                        listOf(
                            PivotFilter.Label(
                                "f-region",
                                "region",
                                "Region",
                                LabelFilterOp.Equals,
                                "west",
                            ),
                            PivotFilter.Label(
                                "f-status",
                                "status",
                                "Status",
                                LabelFilterOp.Contains,
                                "HIP",
                            ),
                        ),
                ),
            )

        assertEquals(listOf("shipped"), labelPreview.marks.map { it.xLabel })
        assertEquals(listOf(30.0), labelPreview.marks.map { it.y })

        val missingColumn =
            applyVisualization(
                sample(),
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("status"),
                    values = listOf(VisualizationMeasure.countRows()),
                    filters =
                        listOf(
                            PivotFilter.Members("f-missing", "missing", "Missing", setOf("x")),
                        ),
                ),
            )
        assertEquals("No rows to plot.", missingColumn.blockingMessage)
    }

    @Test
    fun autoFormatsNumbersWithGroupingAndOmitsDuplicateSeriesColumn() {
        val large =
            sample()
                .copy(
                    rows =
                        listOf(
                            row("pending", "West", "2026-01-01", 3_624_326, 1),
                            row("shipped", "East", "2026-02-02", 1_620_951, 2),
                        ),
                    rowCount = 2,
                )
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            val preview =
                applyVisualization(
                    large,
                    VisualizationConfig(
                        chartType = ChartType.Bar,
                        x = VisualizationField("status"),
                        values =
                            listOf(
                                VisualizationMeasure(
                                    "revenue",
                                    MeasureFn.Sum,
                                    "amount",
                                    "Sum amount",
                                ),
                            ),
                    ),
                )

            assertEquals(listOf("3,624,326", "1,620,951"), preview.marks.map { it.formattedY })
            val export = preview.exportResult!!
            assertEquals(
                listOf("status", "Measure", "Value", "Source rows"),
                export.columns.map { it.name },
            )
            assertEquals("decimal", export.columns[2].dataType)
            assertEquals(ResultCell.text("3624326"), export.rows.first()[2])

            // High-precision decimals beyond Double's 53-bit mantissa stay exact in Auto export.
            val preciseSample =
                QueryResult(
                    columns =
                        listOf(
                            ResultColumn("status", "varchar"),
                            ResultColumn("amount", "decimal"),
                        ),
                    rows =
                        listOf(
                            listOf(
                                ResultCell.text("pending"),
                                ResultCell.text("12345678901234567890.125"),
                            ),
                            listOf(ResultCell.text("pending"), ResultCell.text("0.250")),
                        ),
                    rowCount = 2,
                    truncated = false,
                    warnings = emptyList(),
                )
            val preciseBar =
                applyVisualization(
                    preciseSample,
                    VisualizationConfig(
                        chartType = ChartType.Bar,
                        x = VisualizationField("status"),
                        values =
                            listOf(
                                VisualizationMeasure(
                                    "revenue",
                                    MeasureFn.Sum,
                                    "amount",
                                    "Sum amount",
                                ),
                            ),
                    ),
                )
            assertEquals(
                ResultCell.text("12345678901234567890.375"),
                preciseBar.exportResult!!.rows.single()[2],
            )
            val preciseKpi =
                applyVisualization(
                    preciseSample,
                    VisualizationConfig(
                        chartType = ChartType.Kpi,
                        values =
                            listOf(
                                VisualizationMeasure(
                                    "revenue",
                                    MeasureFn.Sum,
                                    "amount",
                                    "Sum amount",
                                ),
                            ),
                    ),
                )
            assertEquals(
                ResultCell.text("12345678901234567890.375"),
                preciseKpi.exportResult!!.rows.single()[2],
            )
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun groupedBarsSortSeriesConsistentlyAcrossCategoriesAndKeepSeriesInExport() {
        val scrambled =
            sample()
                .copy(
                    rows =
                        listOf(
                            row("Europe", "SMB", "2026-01-01", 10, 1),
                            row("Europe", "Enterprise", "2026-01-01", 30, 1),
                            row("Asia", "Enterprise", "2026-01-02", 40, 1),
                            row("Asia", "Mid-Market", "2026-01-02", 20, 1),
                            row("Asia", "SMB", "2026-01-02", 50, 1),
                            row("Europe", "Mid-Market", "2026-01-01", 25, 1),
                        ),
                    rowCount = 6,
                )
        val preview =
            applyVisualization(
                scrambled,
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("status"),
                    values = listOf(VisualizationMeasure("revenue", MeasureFn.Sum, "amount")),
                    series = VisualizationField("region"),
                    sort = VisualizationSort(VisualizationSortTarget.Category, SortDir.Asc),
                ),
            )

        assertEquals(listOf("Enterprise", "Mid-Market", "SMB"), preview.series.map { it.label })
        assertEquals(
            listOf("Enterprise", "Mid-Market", "SMB", "Enterprise", "Mid-Market", "SMB"),
            preview.marks.map { it.seriesLabel },
        )
        assertEquals(
            listOf("status", "Series", "Measure", "Value", "Source rows"),
            preview.exportResult!!.columns.map { it.name },
        )
    }

    @Test
    fun groupedBarsDefaultValueSortUsesCategoryTotalAndTopNPrunesSeries() {
        val scrambled =
            sample()
                .copy(
                    rows =
                        listOf(
                            row("Europe", "Enterprise", "2026-01-01", 50, 1),
                            row("Europe", "SMB", "2026-01-01", 10, 1),
                            row("Asia", "Enterprise", "2026-01-02", 20, 1),
                            row("Asia", "SMB", "2026-01-02", 80, 1),
                            row("Americas", "Startup", "2026-01-03", 30, 1),
                        ),
                    rowCount = 5,
                )
        val preview =
            applyVisualization(
                scrambled,
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("status"),
                    values = listOf(VisualizationMeasure("revenue", MeasureFn.Sum, "amount")),
                    series = VisualizationField("region"),
                    sort = VisualizationSort(VisualizationSortTarget.Value, SortDir.Desc),
                    topN = 2,
                ),
            )

        // Asia total = 100, Europe total = 60, Americas total = 30 (pruned by topN = 2).
        assertEquals(listOf("Asia", "Europe"), preview.categories)
        assertEquals(listOf("Enterprise", "SMB"), preview.series.map { it.label })
    }

    @Test
    fun mixedFormatMultiMeasureExportUsesTextColumnAndFormattedCells() {
        val preview =
            applyVisualization(
                sample(),
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("status"),
                    values =
                        listOf(
                            VisualizationMeasure("revenue", MeasureFn.Sum, "amount", "Revenue"),
                            VisualizationMeasure(
                                "score_fmt",
                                MeasureFn.Sum,
                                "score",
                                "Score",
                                numberFormat =
                                    PivotNumberFormat(NumberFormatKind.Number, decimals = 1),
                            ),
                        ),
                ),
            )
        val export = preview.exportResult!!
        assertEquals("text", export.columns[2].dataType)
        assertTrue(export.rows.all { it[2] is ResultCell.TextCell })
    }

    @Test
    fun dualAxisPropagatesOnGroupedBarAndLineAndFallsBackOnStackedOrAllSecondary() {
        val baseConfig =
            VisualizationConfig(
                chartType = ChartType.Bar,
                x = VisualizationField("status"),
                values =
                    listOf(
                        VisualizationMeasure("revenue", MeasureFn.Sum, "amount", "Revenue"),
                        VisualizationMeasure(
                            "score",
                            MeasureFn.Sum,
                            "score",
                            "Score",
                            axis = ValueAxis.Secondary,
                        ),
                    ),
            )
        val groupedBar = applyVisualization(sample(), baseConfig)
        assertTrue(baseConfig.usesSecondaryAxis(ChartType.Bar))
        assertFalse(baseConfig.isStackedBar(ChartType.Bar))
        assertTrue(groupedBar.hasSecondaryAxis)
        assertEquals(
            mapOf("revenue" to ValueAxis.Primary, "score" to ValueAxis.Secondary),
            groupedBar.series.associate { it.key to it.axis },
        )

        val line = applyVisualization(sample(), baseConfig.copy(chartType = ChartType.Line))
        assertTrue(baseConfig.copy(chartType = ChartType.Line).usesSecondaryAxis(ChartType.Line))
        assertTrue(line.hasSecondaryAxis)

        val stackedConfig = baseConfig.copy(barArrangement = BarArrangement.Stacked)
        assertTrue(stackedConfig.isStackedBar(ChartType.Bar))
        assertFalse(stackedConfig.usesSecondaryAxis(ChartType.Bar))
        val stackedBar = applyVisualization(sample(), stackedConfig)
        assertFalse(stackedBar.hasSecondaryAxis)
        assertTrue(stackedBar.marks.all { it.axis == ValueAxis.Primary })

        val allSecondaryConfig =
            baseConfig.copy(
                values = baseConfig.values.map { it.copy(axis = ValueAxis.Secondary) },
            )
        assertFalse(allSecondaryConfig.usesSecondaryAxis(ChartType.Bar))
        val allSecondary = applyVisualization(sample(), allSecondaryConfig)
        assertFalse(allSecondary.hasSecondaryAxis)
        assertTrue(allSecondary.marks.all { it.axis == ValueAxis.Primary })

        val singleMeasure =
            applyVisualization(
                sample(),
                baseConfig.copy(values = listOf(baseConfig.values[1])),
            )
        assertFalse(singleMeasure.hasSecondaryAxis)
    }

    @Test
    fun binnedAndDateSeriesSortByBucketSortKeyInsteadOfDisplayLabel() {
        val binned =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("status", "varchar"),
                        ResultColumn("amount", "decimal"),
                        ResultColumn("created_at", "datetime"),
                    ),
                rows =
                    listOf(
                        listOf(
                            ResultCell.text("open"),
                            ResultCell.IntegerCell(105),
                            ResultCell.text("2026-04-02"),
                        ),
                        listOf(
                            ResultCell.text("open"),
                            ResultCell.IntegerCell(25),
                            ResultCell.text("2026-01-15"),
                        ),
                        listOf(
                            ResultCell.text("open"),
                            ResultCell.IntegerCell(5),
                            ResultCell.text("2026-02-10"),
                        ),
                    ),
                rowCount = 3,
                truncated = false,
                warnings = emptyList(),
            )
        val numericSeriesPreview =
            applyVisualization(
                binned,
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("status"),
                    values = listOf(VisualizationMeasure.countRows()),
                    series =
                        VisualizationField(
                            "amount",
                            grouping = PivotGrouping.NumberBin("10"),
                        ),
                ),
            )
        assertEquals(
            listOf("0 – 10", "20 – 30", "100 – 110"),
            numericSeriesPreview.series.map { it.label },
        )

        val dateSeriesPreview =
            applyVisualization(
                binned,
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("status"),
                    values = listOf(VisualizationMeasure.countRows()),
                    series =
                        VisualizationField(
                            "created_at",
                            grouping = PivotGrouping.Date(DateGroupUnit.Month),
                        ),
                ),
            )
        assertEquals(
            listOf("Jan 2026", "Feb 2026", "Apr 2026"),
            dateSeriesPreview.series.map { it.label },
        )
    }

    @Test
    fun dualAxisSortsByPrimaryAxisAndWarnsOnDivergentSingleAxisScales() {
        val skewed =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("category", "varchar"),
                        ResultColumn("revenue", "decimal"),
                        ResultColumn("items", "integer"),
                    ),
                rows =
                    listOf(
                        listOf(
                            ResultCell.text("SmallRev"),
                            ResultCell.IntegerCell(100),
                            ResultCell.IntegerCell(1_000_000),
                        ),
                        listOf(
                            ResultCell.text("BigRev"),
                            ResultCell.IntegerCell(3_600_000),
                            ResultCell.IntegerCell(1),
                        ),
                    ),
                rowCount = 2,
                truncated = false,
                warnings = emptyList(),
            )
        val singleAxisConfig =
            VisualizationConfig(
                chartType = ChartType.Bar,
                x = VisualizationField("category"),
                values =
                    listOf(
                        VisualizationMeasure("rev", MeasureFn.Sum, "revenue", "Revenue"),
                        VisualizationMeasure("items", MeasureFn.Sum, "items", "Items"),
                    ),
                sort = VisualizationSort(VisualizationSortTarget.Value, SortDir.Desc),
            )

        val singleAxisPreview = applyVisualization(skewed, singleAxisConfig)
        // SmallRev has smaller primary revenue (100) than BigRev (3.6M), so BigRev is first on
        // dual axis; on single axis they sum to 1,000,100 vs 3,600,001, and with 3.6M vs 1 on
        // distinct peaks it warns.
        val skewedReportD =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("category", "varchar"),
                        ResultColumn("revenue", "decimal"),
                    ),
                rows =
                    listOf(
                        listOf(ResultCell.text("SmallRev"), ResultCell.IntegerCell(100)),
                        listOf(ResultCell.text("BigRev"), ResultCell.IntegerCell(3_600_000)),
                    ),
                rowCount = 2,
                truncated = false,
                warnings = emptyList(),
            )
        val reportDConfig =
            VisualizationConfig(
                chartType = ChartType.Bar,
                x = VisualizationField("category"),
                values =
                    listOf(
                        VisualizationMeasure("rev", MeasureFn.Sum, "revenue", "Revenue"),
                        VisualizationMeasure(
                            "cat",
                            MeasureFn.CountDistinct,
                            "category",
                            "Distinct category",
                        ),
                    ),
                sort = VisualizationSort(VisualizationSortTarget.Value, SortDir.Desc),
            )
        val singleReportD = applyVisualization(skewedReportD, reportDConfig)
        assertTrue(
            singleReportD.warnings.any { it.contains("secondary axis") },
            "Expected scale-divergence warning: ${singleReportD.warnings}",
        )

        val dualReportD =
            applyVisualization(
                skewedReportD,
                reportDConfig.copy(
                    values =
                        listOf(
                            reportDConfig.values[0],
                            reportDConfig.values[1].copy(axis = ValueAxis.Secondary),
                        ),
                ),
            )
        assertTrue(dualReportD.warnings.none { it.contains("secondary axis") })

        // Verify value sort ignores secondary axis when dual-axis is active:
        // SmallRev has Revenue=100 (primary), Items=1_000_000 (secondary);
        // BigRev has Revenue=3_600_000 (primary), Items=1 (secondary).
        // Even with Items=10_000_000 on SmallRev, BigRev stays first when sorting Desc by Value.
        val sortSample =
            QueryResult(
                columns = skewed.columns,
                rows =
                    listOf(
                        listOf(
                            ResultCell.text("SmallRev"),
                            ResultCell.IntegerCell(100),
                            ResultCell.IntegerCell(10_000_000),
                        ),
                        listOf(
                            ResultCell.text("BigRev"),
                            ResultCell.IntegerCell(3_600_000),
                            ResultCell.IntegerCell(1),
                        ),
                    ),
                rowCount = 2,
                truncated = false,
                warnings = emptyList(),
            )
        val dualSorted =
            applyVisualization(
                sortSample,
                singleAxisConfig.copy(
                    values =
                        listOf(
                            singleAxisConfig.values[0],
                            singleAxisConfig.values[1].copy(axis = ValueAxis.Secondary),
                        ),
                ),
            )
        assertEquals(listOf("BigRev", "SmallRev"), dualSorted.categories)
        assertFalse(singleAxisPreview.hasSecondaryAxis)
    }

    @Test
    fun orphanSecondarySeriesNormalizeBackToPrimaryWhenNoPrimaryMarksSurvive() {
        val allNullPrimary =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("status", "varchar"),
                        ResultColumn("amount", "decimal"),
                        ResultColumn("score", "decimal"),
                    ),
                rows =
                    listOf(
                        listOf(
                            ResultCell.text("pending"),
                            ResultCell.Null,
                            ResultCell.IntegerCell(10),
                        ),
                        listOf(
                            ResultCell.text("shipped"),
                            ResultCell.Null,
                            ResultCell.IntegerCell(20),
                        ),
                    ),
                rowCount = 2,
                truncated = false,
                warnings = emptyList(),
            )
        val dualConfig =
            VisualizationConfig(
                chartType = ChartType.Bar,
                x = VisualizationField("status"),
                values =
                    listOf(
                        VisualizationMeasure("avg_amount", MeasureFn.Avg, "amount", "Avg amount"),
                        VisualizationMeasure(
                            "sum_score",
                            MeasureFn.Sum,
                            "score",
                            "Sum score",
                            axis = ValueAxis.Secondary,
                        ),
                    ),
            )

        val nullPrimaryPreview = applyVisualization(allNullPrimary, dualConfig)
        assertFalse(nullPrimaryPreview.hasSecondaryAxis)
        assertTrue(nullPrimaryPreview.series.isNotEmpty())
        assertTrue(nullPrimaryPreview.series.all { it.axis == ValueAxis.Primary })
        assertTrue(nullPrimaryPreview.marks.all { it.axis == ValueAxis.Primary })

        val mixedPrimaryAndSecondary =
            QueryResult(
                columns = allNullPrimary.columns,
                rows =
                    listOf(
                        listOf(
                            ResultCell.text("pending"),
                            ResultCell.Null,
                            ResultCell.IntegerCell(10),
                        ),
                        listOf(
                            ResultCell.text("shipped"),
                            ResultCell.IntegerCell(50),
                            ResultCell.IntegerCell(20),
                        ),
                    ),
                rowCount = 2,
                truncated = false,
                warnings = emptyList(),
            )
        val valueFilteredPreview =
            applyVisualization(
                mixedPrimaryAndSecondary,
                dualConfig.copy(
                    filters =
                        listOf(
                            PivotFilter.Value(
                                id = "f1",
                                column = "status",
                                label = "status",
                                measureAlias = "sum_score",
                                op = ValueFilterOp.LessThan,
                                value = "15",
                            ),
                        ),
                ),
            )
        assertFalse(valueFilteredPreview.hasSecondaryAxis)
        assertEquals(listOf("pending"), valueFilteredPreview.categories)
        assertTrue(valueFilteredPreview.series.isNotEmpty())
        assertTrue(valueFilteredPreview.series.all { it.axis == ValueAxis.Primary })
        assertTrue(valueFilteredPreview.marks.all { it.axis == ValueAxis.Primary })

        val topNSecondaryOnly =
            QueryResult(
                columns = allNullPrimary.columns,
                rows =
                    (1..10).map { index ->
                        listOf(
                            ResultCell.text("s$index"),
                            ResultCell.Null,
                            ResultCell.IntegerCell((100 + index).toLong()),
                        )
                    } +
                        listOf(
                            listOf(
                                ResultCell.text("primary_low"),
                                ResultCell.IntegerCell(1),
                                ResultCell.IntegerCell(1),
                            ),
                        ),
                rowCount = 11,
                truncated = false,
                warnings = emptyList(),
            )
        val topNPreview =
            applyVisualization(
                topNSecondaryOnly,
                dualConfig.copy(
                    sort = VisualizationSort(VisualizationSortTarget.Value, SortDir.Desc),
                    topN = 10,
                ),
            )
        assertFalse(topNPreview.hasSecondaryAxis)
        assertEquals(10, topNPreview.categories.size)
        assertTrue(topNPreview.series.isNotEmpty())
        assertTrue(topNPreview.series.all { it.axis == ValueAxis.Primary })
        assertTrue(topNPreview.marks.all { it.axis == ValueAxis.Primary })
    }

    @Test
    fun valueFilterGroupsByFilterColumnBeforeAggregationAndExcludesNullAggregates() {
        val multiSeriesSample =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("shipping_city", "varchar"),
                        ResultColumn("status", "varchar"),
                        ResultColumn("total", "decimal"),
                    ),
                rows =
                    listOf(
                        listOf(
                            ResultCell.text("Austin"),
                            ResultCell.text("shipped"),
                            ResultCell.IntegerCell(100),
                        ),
                        listOf(
                            ResultCell.text("Boston"),
                            ResultCell.text("shipped"),
                            ResultCell.IntegerCell(90),
                        ),
                        listOf(
                            ResultCell.text("Austin"),
                            ResultCell.text("pending"),
                            ResultCell.IntegerCell(50),
                        ),
                        listOf(
                            ResultCell.text("Boston"),
                            ResultCell.text("pending"),
                            ResultCell.IntegerCell(40),
                        ),
                        listOf(
                            ResultCell.text("Chicago"),
                            ResultCell.text("canceled"),
                            ResultCell.IntegerCell(20),
                        ),
                        listOf(
                            ResultCell.text("Denver"),
                            ResultCell.text("refunded"),
                            ResultCell.Null,
                        ),
                    ),
                rowCount = 6,
                truncated = false,
                warnings = emptyList(),
            )
        val totalMeasure = VisualizationMeasure("sum_total", MeasureFn.Sum, "total", "Sum total")
        val avgMeasure = VisualizationMeasure("avg_total", MeasureFn.Avg, "total", "Avg total")

        // Filter on series column: Top 2 statuses by Sum total keeps all cities for shipped and
        // pending.
        val topStatuses =
            applyVisualization(
                multiSeriesSample,
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("shipping_city"),
                    series = VisualizationField("status"),
                    values = listOf(totalMeasure),
                    filters =
                        listOf(
                            PivotFilter.Value(
                                id = "f-status",
                                column = "status",
                                label = "Status",
                                measureAlias = "sum_total",
                                op = ValueFilterOp.Top,
                                count = 2,
                            ),
                        ),
                ),
            )
        assertEquals(setOf("pending", "shipped"), topStatuses.series.map { it.label }.toSet())
        assertEquals(listOf("Austin", "Boston"), topStatuses.categories)
        assertEquals(4, topStatuses.marks.size)

        // Filter on X column: Top 2 cities by Sum total across all series.
        val topCities =
            applyVisualization(
                multiSeriesSample,
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("shipping_city"),
                    series = VisualizationField("status"),
                    values = listOf(totalMeasure),
                    filters =
                        listOf(
                            PivotFilter.Value(
                                id = "f-city",
                                column = "shipping_city",
                                label = "City",
                                measureAlias = "sum_total",
                                op = ValueFilterOp.Top,
                                count = 2,
                            ),
                        ),
                ),
            )
        assertEquals(listOf("Austin", "Boston"), topCities.categories)
        assertEquals(setOf("pending", "shipped"), topCities.series.map { it.label }.toSet())

        // Null-aggregate groups (Denver where avg_total is Null) are excluded from Top and
        // GreaterThan.
        val excludeNullTop =
            applyVisualization(
                multiSeriesSample,
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("shipping_city"),
                    values = listOf(avgMeasure),
                    filters =
                        listOf(
                            PivotFilter.Value(
                                id = "f-top-all",
                                column = "shipping_city",
                                label = "City",
                                measureAlias = "avg_total",
                                op = ValueFilterOp.Top,
                                count = 10,
                            ),
                        ),
                ),
            )
        assertEquals(listOf("Austin", "Boston", "Chicago"), excludeNullTop.categories)

        val excludeNullGt =
            applyVisualization(
                multiSeriesSample,
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("shipping_city"),
                    values = listOf(avgMeasure),
                    filters =
                        listOf(
                            PivotFilter.Value(
                                id = "f-gt",
                                column = "shipping_city",
                                label = "City",
                                measureAlias = "avg_total",
                                op = ValueFilterOp.GreaterThan,
                                value = "0",
                            ),
                        ),
                ),
            )
        assertEquals(listOf("Austin", "Boston", "Chicago"), excludeNullGt.categories)
    }

    @Test
    fun numericAndBinnedSeriesSortNumerically() {
        val sample =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("cat", "varchar"),
                        ResultColumn("int_series", "int"),
                        ResultColumn("dec_text_series", "decimal"),
                    ),
                rows =
                    listOf(
                        listOf(
                            ResultCell.text("A"),
                            ResultCell.IntegerCell(10),
                            ResultCell.text("100.1"),
                        ),
                        listOf(
                            ResultCell.text("A"),
                            ResultCell.IntegerCell(2),
                            ResultCell.text("25.5"),
                        ),
                        listOf(
                            ResultCell.text("A"),
                            ResultCell.IntegerCell(1),
                            ResultCell.text("9.2"),
                        ),
                    ),
                rowCount = 3,
                truncated = false,
                warnings = emptyList(),
            )

        val intSeries =
            applyVisualization(
                sample,
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("cat"),
                    series = VisualizationField("int_series"),
                    values = listOf(VisualizationMeasure.countRows()),
                ),
            )
        assertEquals(listOf("1", "2", "10"), intSeries.series.map { it.label })

        val decTextSeries =
            applyVisualization(
                sample,
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("cat"),
                    series = VisualizationField("dec_text_series"),
                    values = listOf(VisualizationMeasure.countRows()),
                ),
            )
        assertEquals(listOf("9.2", "25.5", "100.1"), decTextSeries.series.map { it.label })

        val binnedSeries =
            applyVisualization(
                sample,
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("cat"),
                    series =
                        VisualizationField(
                            "dec_text_series",
                            grouping = PivotGrouping.NumberBin("0.5"),
                        ),
                    values = listOf(VisualizationMeasure.countRows()),
                ),
            )
        assertEquals(
            listOf("9 – 9.5", "25.5 – 26", "100 – 100.5"),
            binnedSeries.series.map { it.label },
        )
    }

    @Test
    fun barCategorySortUsesExploreBucketOrderAndSkipsNonFiniteOverflowMarks() {
        val sample =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("dt", "date"),
                        ResultColumn("bin_x", "decimal"),
                        ResultColumn("amount", "decimal"),
                    ),
                rows =
                    listOf(
                        listOf(
                            ResultCell.text("2026-04-01"),
                            ResultCell.text("105"),
                            ResultCell.IntegerCell(10),
                        ),
                        listOf(
                            ResultCell.text("2026-02-01"),
                            ResultCell.text("25"),
                            ResultCell.IntegerCell(20),
                        ),
                        listOf(
                            ResultCell.text("2026-01-01"),
                            ResultCell.text("5"),
                            ResultCell.IntegerCell(30),
                        ),
                    ),
                rowCount = 3,
                truncated = false,
                warnings = emptyList(),
            )
        val monthBar =
            applyVisualization(
                sample,
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x =
                        VisualizationField(
                            "dt",
                            grouping = PivotGrouping.Date(DateGroupUnit.Month),
                        ),
                    values = listOf(VisualizationMeasure.countRows()),
                    sort = VisualizationSort(VisualizationSortTarget.Category, SortDir.Asc),
                ),
            )
        assertEquals(listOf("Jan 2026", "Feb 2026", "Apr 2026"), monthBar.categories)

        val binBar =
            applyVisualization(
                sample,
                VisualizationConfig(
                    chartType = ChartType.Bar,
                    x = VisualizationField("bin_x", grouping = PivotGrouping.NumberBin("10")),
                    values = listOf(VisualizationMeasure.countRows()),
                    sort = VisualizationSort(VisualizationSortTarget.Category, SortDir.Asc),
                ),
            )
        assertEquals(listOf("0 – 10", "20 – 30", "100 – 110"), binBar.categories)

        val hugeSample =
            QueryResult(
                columns = listOf(ResultColumn("x", "decimal"), ResultColumn("y", "decimal")),
                rows = listOf(listOf(ResultCell.IntegerCell(1), ResultCell.text("1e309"))),
                rowCount = 1,
                truncated = false,
                warnings = emptyList(),
            )
        val overflowed =
            applyVisualization(
                hugeSample,
                VisualizationConfig(
                    chartType = ChartType.Scatter,
                    x = VisualizationField("x"),
                    values =
                        listOf(VisualizationMeasure("y", MeasureFn.Sum, "y", aggregate = false)),
                ),
            )
        assertTrue(overflowed.marks.isEmpty())
        assertTrue(overflowed.warnings.any { it.contains("non-finite") })
    }

    private fun sample() =
        QueryResult(
            columns =
                listOf(
                    ResultColumn("status", "varchar"),
                    ResultColumn("region", "varchar"),
                    ResultColumn("created_at", "datetime"),
                    ResultColumn("amount", "decimal"),
                    ResultColumn("score", "decimal"),
                ),
            rows =
                listOf(
                    row("pending", "West", "2026-01-01", 10, 1),
                    row("pending", "East", "2026-01-12", 20, 4),
                    row("shipped", "West", "2026-02-02", 30, 9),
                    row("shipped", "East", "2026-02-18", 30, 16),
                ),
            rowCount = 4,
            truncated = false,
            warnings = emptyList(),
        )

    private fun row(status: String, region: String, date: String, amount: Long, score: Long) =
        listOf(
            ResultCell.text(status),
            ResultCell.text(region),
            ResultCell.text(date),
            ResultCell.IntegerCell(amount),
            ResultCell.IntegerCell(score),
        )
}

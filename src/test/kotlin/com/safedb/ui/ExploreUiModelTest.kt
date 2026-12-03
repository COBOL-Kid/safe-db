package com.safedb.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import com.safedb.explore.ChartType
import com.safedb.explore.ExploreColumnGroup
import com.safedb.explore.ExploreConfig
import com.safedb.explore.ExploreMode
import com.safedb.explore.ExplorePivotLayout
import com.safedb.explore.ExploreRecipe
import com.safedb.explore.ExploreSortTarget
import com.safedb.explore.ExploreWorkspaceState
import com.safedb.explore.MeasureFn
import com.safedb.explore.NumberFormatKind
import com.safedb.explore.PivotDimension
import com.safedb.explore.PivotFilter
import com.safedb.explore.PivotGrouping
import com.safedb.explore.PivotMeasure
import com.safedb.explore.PivotNumberFormat
import com.safedb.explore.PivotShowAs
import com.safedb.explore.RecipeField
import com.safedb.explore.ShowAsMode
import com.safedb.explore.SortDir
import com.safedb.explore.ValueAxis
import com.safedb.explore.ValueFilterOp
import com.safedb.explore.VisualizationConfig
import com.safedb.explore.VisualizationField
import com.safedb.explore.VisualizationMeasure
import com.safedb.explore.WorksheetFilterOp
import com.safedb.explore.applyExplore
import com.safedb.explore.validatePivotMeasureFormula
import com.safedb.model.ColumnCategory
import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.FilterGroup
import com.safedb.model.QueryResult
import com.safedb.model.QuerySpec
import com.safedb.model.ResultCell
import com.safedb.model.ResultColumn
import com.safedb.model.TableRef
import com.safedb.service.FakeSafeDbServiceSupport
import com.safedb.ui.theme.SafeDbTheme
import com.safedb.ui.util.formatTime
import com.safedb.viewmodel.ExploreViewModel
import com.safedb.viewmodel.MemberOption
import com.safedb.viewmodel.RecipesViewModel
import com.safedb.viewmodel.createExploreSession
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

class ExploreUiModelTest {
    @Test
    fun truncationExplanationIsSelectedOnlyForTruncatedSamples() {
        assertEquals(
            "You’re viewing a sample, so totals may not represent the full result.",
            exploreTruncationExplanation(truncated = true),
        )
        assertNull(exploreTruncationExplanation(truncated = false))
    }

    @Test
    fun fieldOptionsQualifyOnlyDuplicateJoinedLabels() {
        val options =
            buildExploreFieldOptions(
                sample =
                    QueryResult(
                        columns =
                            listOf(
                                ResultColumn("t0__id", "bigint"),
                                ResultColumn("t0__status", "varchar"),
                                ResultColumn("t1__status", "varchar"),
                            ),
                        rows = emptyList(),
                        rowCount = 0,
                        truncated = false,
                        warnings = emptyList(),
                    ),
                tables =
                    listOf(
                        TableRef("public", "orders", "t0"),
                        TableRef("public", "shipments", "t1"),
                    ),
            )

        assertEquals(listOf("id", "orders.status", "shipments.status"), options.map { it.label })
        assertEquals(listOf("orders", "orders", "shipments"), options.map { it.sourceTableLabel })
        assertEquals(
            listOf("orders · bigint", "orders · varchar", "shipments · varchar"),
            options.map { it.supportingText() },
        )
    }

    @Test
    fun fieldOptionsDisambiguateRepeatedTableNamesWithSchema() {
        val options =
            buildExploreFieldOptions(
                sample =
                    QueryResult(
                        columns =
                            listOf(
                                ResultColumn("t0__occurred_at", "timestamp"),
                                ResultColumn("t1__occurred_at", "timestamp"),
                                ResultColumn("t2__status", "varchar"),
                            ),
                        rows = emptyList(),
                        rowCount = 0,
                        truncated = false,
                        warnings = emptyList(),
                    ),
                tables =
                    listOf(
                        TableRef("analytics", "events", "t0"),
                        TableRef("archive", "events", "t1"),
                        TableRef("public", "orders", "t2"),
                    ),
            )

        assertEquals(
            listOf("analytics.events", "archive.events", "orders"),
            options.map { it.sourceTableLabel },
        )
        assertTrue(options[0].matchesSearch("analytics"))
        assertTrue(options[1].matchesSearch("archive.events"))
        assertTrue(options[2].matchesSearch("orders"))
    }

    @Test
    fun unmappedFieldsRemainTypeOnlyAndAreGroupedSeparately() {
        val options =
            buildExploreFieldOptions(
                sample =
                    QueryResult(
                        columns =
                            listOf(
                                ResultColumn("t0__status", "varchar"),
                                ResultColumn("expression_total", "decimal"),
                            ),
                        rows = emptyList(),
                        rowCount = 0,
                        truncated = false,
                        warnings = emptyList(),
                    ),
                tables = listOf(TableRef("public", "orders", "t0")),
            )

        assertEquals("decimal", options[1].supportingText())
        assertEquals(listOf("orders", "Other fields"), groupExploreFields(options).map { it.label })
        assertTrue(options[1].matchesSearch("expression"))
    }

    @Test
    fun valueFunctionsFollowFieldType() {
        val numeric = buildField("amount", "decimal")
        val text = buildField("status", "varchar")

        assertEquals(
            listOf(
                MeasureFn.Sum,
                MeasureFn.Avg,
                MeasureFn.Min,
                MeasureFn.Max,
                MeasureFn.CountNumbers,
                MeasureFn.CountDistinct,
                MeasureFn.Product,
                MeasureFn.StdDev,
                MeasureFn.StdDevPopulation,
                MeasureFn.Variance,
                MeasureFn.VariancePopulation,
            ),
            availableMeasureFunctions(numeric),
        )
        assertEquals(
            listOf(MeasureFn.CountDistinct, MeasureFn.Min, MeasureFn.Max),
            availableMeasureFunctions(text),
        )
        assertEquals(
            availableMeasureFunctions(numeric),
            availablePlottableMeasureFunctions(numeric),
        )
        assertEquals(listOf(MeasureFn.CountDistinct), availablePlottableMeasureFunctions(text))
        assertEquals(
            listOf(MeasureFn.CountDistinct),
            availablePlottableMeasureFunctions(buildField("created_at", "date")),
        )
        assertEquals("Avg amount", measureFor(numeric, MeasureFn.Avg).label)
        assertEquals("StdDevP amount", measureFor(numeric, MeasureFn.StdDevPopulation).label)
    }

    @Test
    fun clickingSameHeaderTogglesDirectionAndMeasuresStartDescending() {
        val target = ExploreSortTarget.Measure("revenue")
        val first = toggleExploreSort(ExploreConfig(), target)
        val second = toggleExploreSort(first, target)

        assertEquals(SortDir.Desc, first.sort?.dir)
        assertEquals(SortDir.Asc, second.sort?.dir)
    }

    @Test
    fun dimensionsCanBeReorderedWithoutChangingMembers() {
        val region = PivotDimension("region")
        val status = PivotDimension("status")

        assertEquals(listOf(status, region), moveDimension(listOf(region, status), status, -1))
        assertEquals(listOf(region, status), moveDimension(listOf(region, status), region, -1))
    }

    @Test
    fun groupedHeadersMapRepeatedMeasureColumnsBackToSortTargets() {
        val revenue = PivotMeasure("revenue", MeasureFn.Sum, "amount", "Revenue")
        val layout =
            ExplorePivotLayout(
                rowDimensions = listOf(PivotDimension("region", "Region")),
                columnDimension = PivotDimension("status", "Status"),
                measures = listOf(revenue),
                columnGroups =
                    listOf(
                        ExploreColumnGroup("pending", 1, listOf("revenue")),
                        ExploreColumnGroup("shipped", 2, listOf("revenue")),
                        ExploreColumnGroup("Total", 3, listOf("revenue"), isTotal = true),
                    ),
                hasGrandTotalRow = true,
            )

        assertEquals(ExploreSortTarget.Dimension("region"), pivotSortTarget(layout, 0))
        assertEquals(ExploreSortTarget.Measure("revenue"), pivotSortTarget(layout, 2))
        assertEquals("Revenue", pivotLeafLabel(layout, 3, "Total Revenue"))
        assertTrue(layout.hasGrandTotalRow)
        assertFalse(layout.columnGroups.first().isTotal)
    }

    @Test
    fun runningTotalHeadersKeepTheirLabelButOfferNoSort() {
        val running =
            PivotMeasure(
                "revenue",
                MeasureFn.Sum,
                "amount",
                "Revenue",
                showAs = PivotShowAs(ShowAsMode.RunningTotal),
            )
        val layout =
            ExplorePivotLayout(
                rowDimensions = listOf(PivotDimension("region", "Region")),
                columnDimension = null,
                measures = listOf(running),
                columnGroups = emptyList(),
                hasGrandTotalRow = false,
            )

        assertEquals(ExploreSortTarget.Dimension("region"), pivotSortTarget(layout, 0))
        assertNull(pivotSortTarget(layout, 1))
        assertEquals("Revenue", pivotLeafLabel(layout, 1, "Running revenue"))
        assertEquals("Region", pivotLeafLabel(layout, 0, "Region"))
    }

    @Test
    fun visualizationExportStemUsesTitleFallsBackCleanlyAndAvoidsDoubleExplorePrefix() {
        assertEquals(
            "sum-line-total-by-category",
            visualizationExportStem("Sum line_total by category", "ShopDB"),
        )
        assertEquals(
            "sum-line-total-by-category-data",
            visualizationExportStem("Sum line_total by category", "ShopDB", dataExport = true),
        )
        assertEquals(
            "shopdb-chart",
            visualizationExportStem("   ", "ShopDB"),
        )
        assertEquals(
            "shopdb-chart-data",
            visualizationExportStem("!!!", "ShopDB", dataExport = true),
        )
        val longTitle = "word-".repeat(20)
        val capped = visualizationExportStem(longTitle, "ShopDB")
        assertTrue(capped.length <= 64)
        assertFalse(capped.endsWith("-"))

        assertEquals(
            "explore-sum-line-total-by-category.png",
            exploreExportFileName(
                visualizationExportStem("Sum line_total by category", "ShopDB"),
                "png",
            ),
        )
        assertEquals(
            "explore-shopdb-details.csv",
            exploreExportFileName("ShopDB-details", "csv"),
        )
    }

    @Test
    fun forChartTypeRetainsQualifiedNumericMeasureForScatterAndRestoresAggregatedLabel() {
        val sample =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("t0__quantity", "integer"),
                        ResultColumn("t0__amount", "decimal"),
                        ResultColumn("t1__amount", "decimal"),
                    ),
                rows = emptyList(),
                rowCount = 0,
                truncated = false,
                warnings = emptyList(),
            )
        val fields =
            buildExploreFieldOptions(
                sample = sample,
                tables =
                    listOf(
                        TableRef("public", "orders", "t0"),
                        TableRef("public", "refunds", "t1"),
                    ),
            )
        val bar =
            VisualizationConfig(
                chartType = ChartType.Bar,
                x = VisualizationField("t0__quantity", "quantity"),
                values =
                    listOf(
                        VisualizationMeasure.countRows(),
                        VisualizationMeasure(
                            alias = "sum_orders_amount",
                            fn = MeasureFn.Sum,
                            sourceColumn = "t0__amount",
                            label = "Sum orders.amount",
                            axis = ValueAxis.Secondary,
                        ),
                    ),
            )

        val scatter = bar.forChartType(ChartType.Scatter, fields)
        val scatterY = scatter.values.single()
        assertEquals("t0__amount", scatterY.sourceColumn)
        assertEquals("orders.amount", scatterY.label)
        assertFalse(scatterY.aggregate)
        assertEquals(ValueAxis.Primary, scatterY.axis)

        listOf(ChartType.Bar, ChartType.Line, ChartType.Kpi).forEach { target ->
            val restored = scatter.forChartType(target, fields)
            val measure = restored.values.single()
            assertTrue(measure.aggregate, "Expected aggregate=true for $target")
            assertEquals("Sum orders.amount", measure.label, "Expected restored label for $target")
            if (target == ChartType.Kpi) {
                assertNull(restored.x)
                assertEquals(ValueAxis.Primary, measure.axis)
            }
        }

        val customLabeled =
            bar.copy(
                values =
                    listOf(
                        VisualizationMeasure(
                            alias = "rev",
                            fn = MeasureFn.Sum,
                            sourceColumn = "t0__amount",
                            label = "Gross Revenue",
                        ),
                    ),
            )
        assertEquals(
            "Gross Revenue",
            customLabeled.forChartType(ChartType.Line, fields).values.single().label,
        )
    }

    @Test
    fun filterSupportingTextHidesPinnedBadgeWhenDisabled() {
        val allPinned = PivotFilter.Members("f1", "col_bool", "col_bool", pinned = true)
        val onePinned =
            PivotFilter.Members(
                "f2",
                "col_bool",
                "col_bool",
                includedKeys = setOf("true"),
                pinned = true,
            )

        assertEquals("All values · Pinned", filterSupportingText(allPinned, memberCount = 2))
        assertEquals(
            "All values",
            filterSupportingText(allPinned, memberCount = 2, showPinned = false),
        )
        assertEquals("1 selected · Pinned", filterSupportingText(onePinned, memberCount = 2))
        assertEquals(
            "1 selected",
            filterSupportingText(onePinned, memberCount = 2, showPinned = false),
        )
    }

    @Test
    fun chartTypeSwitchRestoresDroppedXWhenReturningFromKpiToBar() {
        val createdAt = buildField("created_at", "timestamp")
        val amount = buildField("amount", "decimal")
        val fields = listOf(createdAt, amount)
        val initial =
            VisualizationConfig(
                chartType = ChartType.Line,
                x = VisualizationField("created_at", "created_at"),
                values =
                    listOf(
                        VisualizationMeasure(
                            alias = "sum_amount",
                            fn = MeasureFn.Sum,
                            sourceColumn = "amount",
                            label = "Sum amount",
                        ),
                    ),
            )
        val (kpi, mem1) =
            transitionVisualizationChartType(
                initial,
                ChartType.Kpi,
                fields,
                VisualizationChartSwitchMemory(),
            )
        assertNull(kpi.x)
        assertEquals("created_at", mem1.x?.column)

        val (bar, mem2) = transitionVisualizationChartType(kpi, ChartType.Bar, fields, mem1)
        assertEquals("created_at", bar.x?.column)
        assertNull(mem2.x)
    }

    @Test
    fun chartTypeSwitchPreservesMultipleMeasuresAcrossKpiAndScatter() {
        val createdAt = buildField("created_at", "timestamp")
        val amount = buildField("amount", "decimal")
        val qty = buildField("qty", "int")
        val fields = listOf(createdAt, amount, qty)
        val m1 =
            VisualizationMeasure(
                alias = "sum_amount",
                fn = MeasureFn.Sum,
                sourceColumn = "amount",
                label = "Sum amount",
            )
        val m2 =
            VisualizationMeasure(
                alias = "sum_qty",
                fn = MeasureFn.Sum,
                sourceColumn = "qty",
                label = "Sum qty",
            )
        val initial =
            VisualizationConfig(
                chartType = ChartType.Bar,
                x = VisualizationField("created_at", "created_at"),
                values = listOf(m1, m2),
            )
        val (kpi, mem1) =
            transitionVisualizationChartType(
                initial,
                ChartType.Kpi,
                fields,
                VisualizationChartSwitchMemory(),
            )
        assertEquals(1, kpi.values.size)
        assertEquals(2, mem1.values.size)

        val (scatter, mem2) = transitionVisualizationChartType(kpi, ChartType.Scatter, fields, mem1)
        assertEquals(1, scatter.values.size)
        assertEquals(2, mem2.values.size)

        val (bar, mem3) = transitionVisualizationChartType(scatter, ChartType.Bar, fields, mem2)
        assertEquals(listOf("sum_amount", "sum_qty"), bar.values.map { it.alias })
        assertEquals(emptyList(), mem3.values)
    }

    @Test
    fun multiMeasuresSurviveKpiAndHistogramRoundTripToBar() {
        val fields = chartSwitchFields()
        val sumAmount = sumAmountMeasure()
        val sumQty = sumQtyMeasure()
        val multiBar =
            VisualizationConfig(
                chartType = ChartType.Bar,
                x = VisualizationField("created_at", "created_at"),
                values = listOf(sumAmount, sumQty),
            )

        val (kpi, kpiMem) =
            transitionVisualizationChartType(
                multiBar,
                ChartType.Kpi,
                fields,
                VisualizationChartSwitchMemory(),
            )
        val (histogram, histMem) =
            transitionVisualizationChartType(kpi, ChartType.Histogram, fields, kpiMem)
        assertEquals(emptyList(), histogram.values)
        assertEquals(listOf("sum_amount", "sum_qty"), histMem.values.map { it.alias })

        val (restoredFromHist, restoredHistMem) =
            transitionVisualizationChartType(histogram, ChartType.Bar, fields, histMem)
        assertEquals(listOf("sum_amount", "sum_qty"), restoredFromHist.values.map { it.alias })
        assertEquals(emptyList(), restoredHistMem.values)
    }

    @Test
    fun scatterDirectRoundTripRestoresNonFirstNumericMeasureAndCountRows() {
        val fields = chartSwitchFields()
        val countRows = VisualizationMeasure.countRows("count_rows")
        val sumAmount = sumAmountMeasure()
        val countAndSumBar =
            VisualizationConfig(
                chartType = ChartType.Bar,
                x = VisualizationField("created_at", "created_at"),
                values = listOf(countRows, sumAmount),
            )

        val (scatterDirect, scatterDirectMem) =
            transitionVisualizationChartType(
                countAndSumBar,
                ChartType.Scatter,
                fields,
                VisualizationChartSwitchMemory(),
            )
        assertEquals(listOf("sum_amount"), scatterDirect.values.map { it.alias })

        val (barFromScatterDirect, barFromScatterDirectMem) =
            transitionVisualizationChartType(
                scatterDirect,
                ChartType.Bar,
                fields,
                scatterDirectMem,
            )
        assertEquals(
            listOf("count_rows", "sum_amount"),
            barFromScatterDirect.values.map { it.alias },
        )
        assertEquals(emptyList(), barFromScatterDirectMem.values)
    }

    @Test
    fun kpiThenScatterRoundTripRecoversScatterYAndRestoresAllBarMeasures() {
        val fields = chartSwitchFields()
        val countRows = VisualizationMeasure.countRows("count_rows")
        val sumAmount = sumAmountMeasure()
        val countAndSumBar =
            VisualizationConfig(
                chartType = ChartType.Bar,
                x = VisualizationField("created_at", "created_at"),
                values = listOf(countRows, sumAmount),
            )

        val (kpi, kpiMem) =
            transitionVisualizationChartType(
                countAndSumBar,
                ChartType.Kpi,
                fields,
                VisualizationChartSwitchMemory(),
            )
        assertEquals(listOf("count_rows"), kpi.values.map { it.alias })

        val (scatterViaKpi, scatterViaKpiMem) =
            transitionVisualizationChartType(kpi, ChartType.Scatter, fields, kpiMem)
        assertEquals(listOf("sum_amount"), scatterViaKpi.values.map { it.alias })

        val (barViaKpiScatter, barViaKpiScatterMem) =
            transitionVisualizationChartType(
                scatterViaKpi,
                ChartType.Bar,
                fields,
                scatterViaKpiMem,
            )
        assertEquals(
            listOf("count_rows", "sum_amount"),
            barViaKpiScatter.values.map { it.alias },
        )
        assertEquals(emptyList(), barViaKpiScatterMem.values)
    }

    @Test
    fun activeSeriesPreventsMultiMeasureRestorationAndClearsStaleMemory() {
        val fields = chartSwitchFields()
        val sumAmount = sumAmountMeasure()
        val sumQty = sumQtyMeasure()
        val scatterWithSeries =
            VisualizationConfig(
                chartType = ChartType.Scatter,
                x = VisualizationField("qty", "qty"),
                values = listOf(sumAmount.copy(aggregate = false, label = "amount")),
                series = VisualizationField("region", "region"),
            )

        val (barWithSeries, barWithSeriesMem) =
            transitionVisualizationChartType(
                scatterWithSeries,
                ChartType.Bar,
                fields,
                VisualizationChartSwitchMemory(values = listOf(sumAmount, sumQty)),
            )
        assertEquals(listOf("sum_amount"), barWithSeries.values.map { it.alias })
        assertEquals("region", barWithSeries.series?.column)
        assertEquals(emptyList(), barWithSeriesMem.values)
    }

    @Test
    fun emptyValuesScatterWithSeriesCapsRestoredMeasureToPrimaryAndClearsStaleMemory() {
        val fields = chartSwitchFields()
        val sumAmount = sumAmountMeasure()
        val sumQty = sumQtyMeasure()
        val scatterWithSeries =
            VisualizationConfig(
                chartType = ChartType.Scatter,
                x = VisualizationField("qty", "qty"),
                values = emptyList(),
                series = VisualizationField("region", "region"),
            )

        val (barEmptyWithSeries, barEmptyWithSeriesMem) =
            transitionVisualizationChartType(
                scatterWithSeries,
                ChartType.Bar,
                fields,
                VisualizationChartSwitchMemory(
                    values = listOf(sumAmount.copy(axis = ValueAxis.Secondary), sumQty),
                ),
            )
        assertEquals(listOf("sum_amount"), barEmptyWithSeries.values.map { it.alias })
        assertEquals(ValueAxis.Primary, barEmptyWithSeries.values.single().axis)
        assertEquals("region", barEmptyWithSeries.series?.column)
        assertEquals(emptyList(), barEmptyWithSeriesMem.values)
    }

    @Test
    fun singleCountMeasureWithSeriesSurvivesScatterEmptyValuesRoundTrip() {
        val fields = chartSwitchFields()
        val countRows = VisualizationMeasure.countRows("count_rows")
        val countWithSeriesBar =
            VisualizationConfig(
                chartType = ChartType.Bar,
                x = VisualizationField("created_at", "created_at"),
                values = listOf(countRows),
                series = VisualizationField("region", "region"),
            )

        val (scatterEmptyWithSeries, scatterEmptyWithSeriesMem) =
            transitionVisualizationChartType(
                countWithSeriesBar,
                ChartType.Scatter,
                fields,
                VisualizationChartSwitchMemory(),
            )
        assertEquals(emptyList(), scatterEmptyWithSeries.values)
        assertEquals("region", scatterEmptyWithSeries.series?.column)
        assertEquals(listOf("count_rows"), scatterEmptyWithSeriesMem.values.map { it.alias })

        val (restoredCountWithSeries, restoredCountWithSeriesMem) =
            transitionVisualizationChartType(
                scatterEmptyWithSeries,
                ChartType.Bar,
                fields,
                scatterEmptyWithSeriesMem,
            )
        assertEquals(listOf("count_rows"), restoredCountWithSeries.values.map { it.alias })
        assertEquals("region", restoredCountWithSeries.series?.column)
        assertEquals(emptyList(), restoredCountWithSeriesMem.values)
    }

    @Test
    fun numberFormatEditOnKpiSurvivesDirectAndHistogramRoundTripsToBar() {
        val fields = chartSwitchFields()
        val multiBar =
            VisualizationConfig(
                chartType = ChartType.Bar,
                x = VisualizationField("created_at", "created_at"),
                values = listOf(sumAmountMeasure(), sumQtyMeasure()),
            )
        val currencyFormat = PivotNumberFormat(kind = NumberFormatKind.Currency, decimals = 2)
        val (kpiBeforeEdit, kpiBeforeEditMem) =
            transitionVisualizationChartType(
                multiBar,
                ChartType.Kpi,
                fields,
                VisualizationChartSwitchMemory(),
            )
        val kpiEditedFormat =
            kpiBeforeEdit.copy(
                values = kpiBeforeEdit.values.map { it.copy(numberFormat = currencyFormat) },
            )

        val (barDirectAfterFormatEdit, barDirectAfterFormatEditMem) =
            transitionVisualizationChartType(
                kpiEditedFormat,
                ChartType.Bar,
                fields,
                kpiBeforeEditMem,
            )
        assertEquals(
            listOf("sum_amount", "sum_qty"),
            barDirectAfterFormatEdit.values.map { it.alias },
        )
        assertEquals(currencyFormat, barDirectAfterFormatEdit.values.first().numberFormat)
        assertEquals(emptyList(), barDirectAfterFormatEditMem.values)

        val (histAfterFormatEdit, histAfterFormatEditMem) =
            transitionVisualizationChartType(
                kpiEditedFormat,
                ChartType.Histogram,
                fields,
                kpiBeforeEditMem,
            )
        val (barViaHistAfterFormatEdit, barViaHistAfterFormatEditMem) =
            transitionVisualizationChartType(
                histAfterFormatEdit,
                ChartType.Bar,
                fields,
                histAfterFormatEditMem,
            )
        assertEquals(
            listOf("sum_amount", "sum_qty"),
            barViaHistAfterFormatEdit.values.map { it.alias },
        )
        assertEquals(currencyFormat, barViaHistAfterFormatEdit.values.first().numberFormat)
        assertEquals(emptyList(), barViaHistAfterFormatEditMem.values)
    }

    @Test
    fun visualizationXCompatibleExcludesBinaryJsonAndFollowsNumericChartTypes() {
        val numeric = buildField("amount", "decimal")
        val text = buildField("region", "varchar")
        val temporal = buildField("created_at", "timestamp")
        val binary = buildField("payload", "bytea")
        val json = buildField("meta", "jsonb")

        listOf(ChartType.Auto, ChartType.Bar, ChartType.Line).forEach { type ->
            assertTrue(visualizationXCompatible(type, numeric))
            assertTrue(visualizationXCompatible(type, text))
            assertTrue(visualizationXCompatible(type, temporal))
            assertFalse(visualizationXCompatible(type, binary))
            assertFalse(visualizationXCompatible(type, json))
        }
        listOf(ChartType.Scatter, ChartType.Histogram).forEach { type ->
            assertTrue(visualizationXCompatible(type, numeric))
            assertFalse(visualizationXCompatible(type, text))
            assertFalse(visualizationXCompatible(type, temporal))
            assertFalse(visualizationXCompatible(type, binary))
            assertFalse(visualizationXCompatible(type, json))
        }
        listOf(numeric, text, temporal, binary, json).forEach { field ->
            assertFalse(visualizationXCompatible(ChartType.Kpi, field))
        }

        val (restoredFromBinaryMemory, remainingMemory) =
            transitionVisualizationChartType(
                VisualizationConfig(chartType = ChartType.Kpi),
                ChartType.Bar,
                listOf(binary, json),
                VisualizationChartSwitchMemory(x = VisualizationField("payload", "payload")),
            )
        assertNull(restoredFromBinaryMemory.x)
        assertEquals("payload", remainingMemory.x?.column)
    }

    @Test
    fun reconcileSwitchMemoryOnEditClearsOnlyImpactedSlotsAndPreservesNumberFormatEdits() {
        val sumAmount = sumAmountMeasure()
        val sumQty = sumQtyMeasure()
        val fullMemory =
            VisualizationChartSwitchMemory(
                x = VisualizationField("created_at", "created_at"),
                values = listOf(sumAmount, sumQty),
                series = VisualizationField("region", "region"),
                size = VisualizationField("qty", "qty"),
            )
        val base =
            VisualizationConfig(
                chartType = ChartType.Kpi,
                values = listOf(sumAmount),
            )

        // Title or non-slot edit preserves everything.
        assertEquals(
            fullMemory,
            reconcileSwitchMemoryOnEdit(base, base.copy(title = "Revenue"), fullMemory),
        )

        // numberFormat-only edit preserves stashed values.
        val formatted =
            base.copy(
                values =
                    listOf(
                        sumAmount.copy(
                            numberFormat = PivotNumberFormat(kind = NumberFormatKind.Currency),
                        ),
                    ),
            )
        assertEquals(fullMemory, reconcileSwitchMemoryOnEdit(base, formatted, fullMemory))

        // Structural value edit (axis, fn, add/remove) clears values.
        val structural = base.copy(values = listOf(sumAmount.copy(fn = MeasureFn.Avg)))
        assertEquals(emptyList(), reconcileSwitchMemoryOnEdit(base, structural, fullMemory).values)

        // Adding a second value clears both values and series memory.
        val twoValues = base.copy(values = listOf(sumAmount, sumQty))
        val afterTwoValues = reconcileSwitchMemoryOnEdit(base, twoValues, fullMemory)
        assertEquals(emptyList(), afterTwoValues.values)
        assertNull(afterTwoValues.series)

        // Selecting a non-null series clears series and values; removing series clears only series.
        val withSeries = base.copy(series = VisualizationField("region", "region"))
        val afterAddSeries = reconcileSwitchMemoryOnEdit(base, withSeries, fullMemory)
        assertNull(afterAddSeries.series)
        assertEquals(emptyList(), afterAddSeries.values)
        val afterRemoveSeries = reconcileSwitchMemoryOnEdit(withSeries, base, fullMemory)
        assertNull(afterRemoveSeries.series)
        assertEquals(fullMemory.values, afterRemoveSeries.values)

        // X and size edits clear their respective slots.
        assertNull(
            reconcileSwitchMemoryOnEdit(
                    base,
                    base.copy(x = VisualizationField("created_at", "created_at")),
                    fullMemory,
                )
                .x,
        )
        assertNull(
            reconcileSwitchMemoryOnEdit(
                    base,
                    base.copy(size = VisualizationField("qty", "qty")),
                    fullMemory,
                )
                .size,
        )
    }

    @Test
    fun validPositiveBinSizeTrimsPositiveDecimalsAndRejectsInvalidInputs() {
        assertEquals("10", validPositiveBinSize("10"))
        assertEquals("250", validPositiveBinSize("  250  "))
        assertEquals("0.5", validPositiveBinSize("0.5"))
        listOf(null, "", "   ", "0", "0.0", "-10", "abc").forEach { raw ->
            assertNull(validPositiveBinSize(raw))
        }
    }

    @Test
    fun postgresIntegerColumnsAreNumericAcrossVisualizationAndWorksheet() {
        val sample =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("id", "int8"),
                        ResultColumn("col_int", "int4"),
                        ResultColumn("col_small", "int2"),
                        ResultColumn("col_dec", "numeric"),
                    ),
                rows = emptyList(),
                rowCount = 0,
                truncated = false,
                warnings = emptyList(),
            )
        val fields = buildExploreFieldOptions(sample, tables = emptyList())

        assertTrue(fields.all { it.category == ColumnCategory.Integer || it.column == "col_dec" })
        listOf("id", "col_int", "col_small").forEach { col ->
            val field = fields.first { it.column == col }
            assertTrue(visualizationXCompatible(ChartType.Scatter, field), "$col scatter X")
            assertTrue(visualizationXCompatible(ChartType.Histogram, field), "$col histogram X")
        }
        assertTrue(isNumericType("int4"))
        assertTrue(isNumericType("int8"))
        assertTrue(WorksheetFilterOp.GreaterThan in filterOps("int4"))
        assertTrue(WorksheetFilterOp.Between in filterOps("int8"))
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun pivotValueCellHoverRevealsViewRowsAndTriggersDrill() {
        val sample =
            QueryResult(
                columns = listOf(ResultColumn("status", "text")),
                rows = listOf(listOf(ResultCell.text("open"))),
                rowCount = 1,
                truncated = false,
                warnings = emptyList(),
            )
        val config =
            ExploreConfig(
                rowDimensions = listOf(PivotDimension("status")),
                measures = listOf(PivotMeasure.countRows()),
            )
        val preview = applyExplore(sample, config)
        var drilled: Triple<String, String, String>? = null

        withComposeScene(
            width = 720,
            height = 360,
            content = {
                SafeDbTheme(isDark = false) {
                    ExplorePivotTable(
                        preview = preview,
                        config = config,
                        onConfigChange = {},
                        onToggleRow = {},
                        onToggleColumn = {},
                        onDrill = { rowPath, columnPath, measureAlias ->
                            drilled = Triple(rowPath, columnPath, measureAlias)
                        },
                    )
                }
            },
        ) { scene ->
            val countCell = scene.requireExact("1")
            assertNull(scene.findExact("View rows"))
            scene.sendPointerEvent(PointerEventType.Move, countCell.boundsInRoot.center)
            scene.settle()

            val viewRows = scene.requireExact("View rows")
            scene.click(viewRows.boundsInRoot.center)
            scene.settle()
            assertEquals("count", drilled?.third)
        }
    }

    @Test
    fun exportBarPlacesLongStatusAboveRightAlignedSingleLineActionsAtMinWindowWidth() {
        val sample =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("t0__status", "varchar"),
                        ResultColumn("t0__amount", "decimal"),
                    ),
                rows = listOf(listOf(ResultCell.text("open"), ResultCell.float(10.0))),
                rowCount = 1,
                truncated = false,
                warnings = emptyList(),
            )
        val spec =
            QuerySpec(
                tables = listOf(TableRef("public", "orders", "t0")),
                columns = emptyList(),
                joins = emptyList(),
                filters = FilterGroup.empty(),
                limit = 100,
            )
        val connection =
            ConnectionDef(
                id = "c1",
                name = "Local",
                dialect = Dialect.Postgres,
                host = "localhost",
                port = 5432,
                database = "app",
                username = "reader",
            )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val viewModel =
                ExploreViewModel(
                    createExploreSession(connection, spec, sample),
                    initialWorkspace =
                        ExploreWorkspaceState(
                            pivot = ExploreConfig(),
                            activeMode = ExploreMode.Visualization,
                            visualization =
                                VisualizationConfig(
                                    chartType = ChartType.Bar,
                                    x = VisualizationField("t0__status", "status"),
                                    values = listOf(VisualizationMeasure.countRows()),
                                ),
                        ),
                )
            val longDir = "/nonexistent-safedb-dir-${"segment-".repeat(12)}out.html"
            viewModel.saveVisualizationHtml(Path.of(longDir))
            val errorMessage = assertNotNull(viewModel.exportError)

            withComposeScene(
                width = 920,
                height = 560,
                content = {
                    SafeDbTheme(isDark = false) {
                        ExploreWindowContent(
                            viewModel = viewModel,
                            currentSpec = spec,
                            onClose = {},
                            recipesViewModel = RecipesViewModel(FakeSafeDbServiceSupport(), scope),
                        )
                    }
                },
            ) { scene ->
                val errorNode = scene.requireContaining("nonexistent-safedb-dir")
                val dismiss = scene.requireExact("Dismiss")
                val exportHtml = scene.requireExact("Export HTML")
                val exportData = scene.requireExact("Export chart data")
                val exportPng = scene.requireExact("Export PNG")

                listOf(errorNode, dismiss, exportHtml, exportData, exportPng).forEach { node ->
                    assertTrue(node.isInsideWindow(920, 560), "${node.label()} outside 920x560")
                }
                listOf(exportHtml, exportData, exportPng).forEach { action ->
                    assertTrue(action.boundsInRoot.height <= 40f, "${action.label()} wrapped")
                    assertFalse(rectsOverlap(action.boundsInRoot, errorNode.boundsInRoot))
                    assertFalse(rectsOverlap(action.boundsInRoot, dismiss.boundsInRoot))
                }
                assertTrue(errorMessage.isNotBlank())
                scene.click(dismiss.boundsInRoot.center)
                scene.settle()
                assertNull(viewModel.exportError)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun filterStripKeysSlicersByIdAndRecomputesOptionsWhenProviderChanges() {
        val f1 = PivotFilter.Members("f1", "status", "Status", includedKeys = setOf("open"))
        val f2 = PivotFilter.Members("f2", "region", "Region")
        var filters by mutableStateOf(listOf(f1, f2))
        var optionsProvider by
            mutableStateOf<(String) -> List<MemberOption>>(
                { col ->
                    if (col == "status") listOf(MemberOption("open", "open", 2))
                    else listOf(MemberOption("east", "east", 3))
                },
            )

        withComposeScene(
            width = 720,
            height = 480,
            content = {
                SafeDbTheme(isDark = false) {
                    ExploreFilterStrip(
                        filters = filters,
                        optionsFor = optionsProvider,
                        onSelectionChange = { _, _ -> },
                    )
                }
            },
        ) { scene ->
            scene.click(scene.requireContaining("Status").boundsInRoot.center)
            scene.settle()
            assertNotNull(scene.findContaining("Select all"))

            // Remove first filter while its dropdown was open; second slicer must not inherit open
            // dropdown state.
            filters = listOf(f2)
            scene.settle()
            assertNull(scene.findContaining("sample values selected"))

            // Swap provider lambda for the same column; remembered options must refresh.
            optionsProvider = {
                listOf(
                    MemberOption("east", "east", 3),
                    MemberOption("west", "west", 4),
                    MemberOption("north", "north", 1),
                )
            }
            scene.settle()
            assertNotNull(scene.findContaining("All (3)"))
        }
    }

    @Test
    fun filterStripShowsMutedLabelWhenAllSelectedAndSelectAllWhenFiltered() {
        var selectionUpdates = mutableListOf<Pair<String, Set<String>>>()
        var filter by
            mutableStateOf(PivotFilter.Members("f1", "status", "Status", includedKeys = emptySet()))
        val options =
            listOf(
                MemberOption("open", "open", 2),
                MemberOption("closed", "closed", 1),
            )

        withComposeScene(
            width = 720,
            height = 480,
            content = {
                SafeDbTheme(isDark = false) {
                    ExploreFilterStrip(
                        filters = listOf(filter),
                        optionsFor = { options },
                        onSelectionChange = { id, keys -> selectionUpdates += id to keys },
                    )
                }
            },
        ) { scene ->
            scene.click(scene.requireContaining("Status").boundsInRoot.center)
            scene.settle()

            val mutedLabel = scene.requireExact("All 2 sample values selected")
            assertNull(scene.findContaining("Select all"))
            assertNull(scene.findContaining("Clear selection"))
            scene.click(mutedLabel.boundsInRoot.center)
            scene.settle()
            assertTrue(selectionUpdates.isEmpty())

            filter = filter.copy(includedKeys = setOf("open"))
            scene.settle()
            val selectAll = scene.requireContaining("Select all")
            scene.click(selectAll.boundsInRoot.center)
            scene.settle()
            assertEquals(listOf("f1" to emptySet()), selectionUpdates)
        }
    }

    @Test
    fun settingsAndSaveRecipeDialogsScrollCleanlyAtMinWindowSize() {
        val measures =
            listOf(
                PivotMeasure("sum_amt", MeasureFn.Sum, "amount", "Sum amount"),
                PivotMeasure(
                    "avg_amt",
                    MeasureFn.Avg,
                    "amount",
                    "Avg amount",
                    numberFormat = PivotNumberFormat(kind = NumberFormatKind.Currency),
                ),
            )
        val dimensions = listOf(PivotDimension("region", "Region", id = "d1"))

        withComposeScene(
            width = 920,
            height = 560,
            content = {
                SafeDbTheme(isDark = false) {
                    DimensionSettingsDialog(
                        dimension =
                            PivotDimension(
                                column = "amount",
                                label = "Amount",
                                grouping = PivotGrouping.NumberBin("10", "0"),
                                sortMode = com.safedb.explore.DimensionSortMode.ValueAscending,
                                sortMeasureAlias = "sum_amt",
                                id = "d_amt",
                            ),
                        field = buildField("amount", "decimal"),
                        measures = measures,
                        onSave = {},
                        onDismiss = {},
                    )
                }
            },
        ) { scene ->
            assertTrue(scene.requireExact("Apply").isInsideWindow(920, 560))
            assertTrue(scene.requireExact("Cancel").isInsideWindow(920, 560))
        }

        withComposeScene(
            width = 920,
            height = 560,
            content = {
                SafeDbTheme(isDark = false) {
                    MeasureSettingsDialog(
                        measure =
                            PivotMeasure(
                                alias = "avg_amt",
                                fn = MeasureFn.Avg,
                                sourceColumn = "amount",
                                label = "Avg amount",
                                showAs = PivotShowAs(ShowAsMode.PercentParent, "d1"),
                                numberFormat = PivotNumberFormat(kind = NumberFormatKind.Currency),
                            ),
                        dimensions = dimensions,
                        availableFunctions = listOf(MeasureFn.Sum, MeasureFn.Avg, MeasureFn.Max),
                        measures = measures,
                        sourceFieldLabel = "amount",
                        onSave = {},
                        onDismiss = {},
                    )
                }
            },
        ) { scene ->
            assertTrue(scene.requireExact("Apply").isInsideWindow(920, 560))
            assertTrue(scene.requireExact("Cancel").isInsideWindow(920, 560))
        }

        val sample =
            QueryResult(
                columns = listOf(ResultColumn("status", "varchar")),
                rows = listOf(listOf(ResultCell.text("open"))),
                rowCount = 1,
                truncated = false,
                warnings = emptyList(),
            )
        val spec =
            QuerySpec(
                tables = listOf(TableRef("public", "orders", "t0")),
                columns = emptyList(),
                joins = emptyList(),
                filters = FilterGroup.empty(),
                limit = 100,
            )
        val conn =
            ConnectionDef(
                id = "c1",
                name = "Local",
                dialect = Dialect.Postgres,
                host = "localhost",
                port = 5432,
                database = "app",
                username = "reader",
            )
        val vm = ExploreViewModel(createExploreSession(conn, spec, sample))
        withComposeScene(
            width = 920,
            height = 560,
            content = {
                SafeDbTheme(isDark = false) {
                    SaveRecipeDialog(
                        explore = vm,
                        existing = null,
                        onSave = {},
                        onDismiss = {},
                    )
                }
            },
        ) { scene ->
            assertTrue(scene.requireExact("Save").isInsideWindow(920, 560))
            assertTrue(scene.requireExact("Cancel").isInsideWindow(920, 560))
        }
    }

    @Test
    fun exploreDrillDialogExpandsPastMaterialAlertDialogWidthCapAndFitsMinWindow() {
        val wideResult =
            QueryResult(
                columns = (0 until 6).map { idx -> ResultColumn("column_name_$idx", "varchar") },
                rows = listOf((0 until 6).map { idx -> ResultCell.text("value_$idx") }),
                rowCount = 1,
                truncated = false,
                warnings = emptyList(),
            )

        withComposeScene(
            width = 1000,
            height = 700,
            content = {
                SafeDbTheme(isDark = false) {
                    ExploreDrillDialog(result = wideResult, onExport = {}, onDismiss = {})
                }
            },
        ) { scene ->
            val titleLeft = scene.requireExact("Source rows").boundsInRoot.left
            val exportRight = scene.requireExact("Export rows").boundsInRoot.right
            assertTrue(
                exportRight - titleLeft > 560f,
                "Expected dialog content width > 560px, got ${exportRight - titleLeft}",
            )
        }

        withComposeScene(
            width = 920,
            height = 560,
            content = {
                SafeDbTheme(isDark = false) {
                    ExploreDrillDialog(result = wideResult, onExport = {}, onDismiss = {})
                }
            },
        ) { scene ->
            assertTrue(scene.requireExact("Export rows").isInsideWindow(920, 560))
            assertTrue(scene.requireExact("Close").isInsideWindow(920, 560))
            scene.assertNoHorizontalOverflow(920)
        }
    }

    @Test
    fun validatePivotMeasureFormulaDetectsSyntaxErrorsSelfRefAndCycles() {
        val rev = PivotMeasure("rev", MeasureFn.Sum, "amount", "Revenue")
        val orders = PivotMeasure("orders", MeasureFn.Count, null, "Orders")
        val calcA = PivotMeasure("calc_a", MeasureFn.Sum, label = "A", formula = "[rev] / [orders]")
        val calcB = PivotMeasure("calc_b", MeasureFn.Sum, label = "B", formula = "[calc_a] * 2")
        val cycX = PivotMeasure("cyc_x", MeasureFn.Sum, label = "X", formula = "[cyc_y] + 1")
        val cycY = PivotMeasure("cyc_y", MeasureFn.Sum, label = "Y", formula = "[cyc_x] + 1")
        val measures = listOf(rev, orders, calcA, calcB, cycX, cycY)

        assertNull(validatePivotMeasureFormula("calc_a", "[rev] / [orders]", measures))
        assertEquals(
            "Formula cannot be blank",
            validatePivotMeasureFormula("calc_a", "   ", measures),
        )
        assertNotNull(validatePivotMeasureFormula("calc_a", "[rev] +", measures))
        assertEquals(
            "Division by zero",
            validatePivotMeasureFormula("calc_a", "1 / 0", measures),
        )
        assertEquals(
            "Unknown measure 'missing'",
            validatePivotMeasureFormula("calc_a", "[missing] + 1", measures),
        )
        assertEquals(
            "Formula cannot reference [calc_a]",
            validatePivotMeasureFormula("calc_a", "[calc_a] + 1", measures),
        )
        assertEquals(
            "Formula creates a circular reference via [calc_b]",
            validatePivotMeasureFormula("calc_a", "[calc_b] + 1", measures),
        )
        // Pre-existing unrelated cycle cyc_x <-> cyc_y must terminate and allow referencing cyc_x
        // from calc_a.
        assertNull(validatePivotMeasureFormula("calc_a", "[cyc_x] + 1", measures))
    }

    @Test
    fun nextMeasureLabelOnFunctionChangeTracksAutoLabelAndPreservesCustomNames() {
        assertEquals(
            "Avg amount",
            nextMeasureLabelOnFunctionChange("Sum amount", MeasureFn.Sum, MeasureFn.Avg, "amount"),
        )
        assertEquals(
            "Max amount",
            nextMeasureLabelOnFunctionChange(
                "  Avg amount ",
                MeasureFn.Avg,
                MeasureFn.Max,
                "amount",
            ),
        )
        assertEquals(
            "Gross revenue",
            nextMeasureLabelOnFunctionChange(
                "Gross revenue",
                MeasureFn.Sum,
                MeasureFn.Avg,
                "amount",
            ),
        )
        assertEquals(
            "Count",
            nextMeasureLabelOnFunctionChange("Count", MeasureFn.Count, MeasureFn.Count, null),
        )
    }

    @Test
    fun measureSettingsDialogShowsPeerHintDisablesApplyOnCycleAndUpdatesAutoLabel() {
        val rev = PivotMeasure("rev", MeasureFn.Sum, "amount", "Sum amount")
        val calcA = PivotMeasure("calc_a", MeasureFn.Sum, label = "A", formula = "[rev] * 2")
        val calcB = PivotMeasure("calc_b", MeasureFn.Sum, label = "B", formula = "[calc_a] + 1")

        withComposeScene(
            width = 720,
            height = 680,
            content = {
                SafeDbTheme(isDark = false) {
                    MeasureSettingsDialog(
                        measure = calcA,
                        dimensions = emptyList(),
                        availableFunctions = listOf(MeasureFn.Sum),
                        measures = listOf(rev, calcA, calcB),
                        onSave = {},
                        onDismiss = {},
                    )
                }
            },
        ) { scene ->
            assertNotNull(scene.findContaining("[rev]"))
            assertNull(scene.findContaining("such as [calc_a]"))

            val formulaField = scene.requireContaining("Formula")
            formulaField.config[SemanticsActions.SetText]
                .action!!
                .invoke(
                    AnnotatedString("[calc_a] + 1"),
                )
            scene.settle()
            assertNotNull(scene.findContaining("Formula cannot reference [calc_a]"))
            assertTrue(SemanticsProperties.Disabled in scene.requireExact("Apply").config)

            formulaField.config[SemanticsActions.SetText]
                .action!!
                .invoke(
                    AnnotatedString("[calc_b] + 1"),
                )
            scene.settle()
            assertNotNull(scene.findContaining("Formula creates a circular reference via [calc_b]"))
            assertTrue(SemanticsProperties.Disabled in scene.requireExact("Apply").config)

            formulaField.config[SemanticsActions.SetText]
                .action!!
                .invoke(
                    AnnotatedString("[rev] * 3"),
                )
            scene.settle()
            assertFalse(SemanticsProperties.Disabled in scene.requireExact("Apply").config)
        }

        var savedMeasure: PivotMeasure? = null
        withComposeScene(
            width = 720,
            height = 680,
            content = {
                SafeDbTheme(isDark = false) {
                    MeasureSettingsDialog(
                        measure = rev,
                        dimensions = emptyList(),
                        availableFunctions = listOf(MeasureFn.Sum, MeasureFn.Avg, MeasureFn.Max),
                        measures = listOf(rev),
                        sourceFieldLabel = "amount",
                        onSave = { savedMeasure = it },
                        onDismiss = {},
                    )
                }
            },
        ) { scene ->
            scene.click(scene.requireExact("Average").boundsInRoot.center)
            scene.settle()
            assertNotNull(scene.findContaining("Avg amount"))

            scene
                .requireContaining("Display name")
                .config[SemanticsActions.SetText]
                .action!!
                .invoke(
                    AnnotatedString("Custom Revenue"),
                )
            scene.settle()
            scene.click(scene.requireExact("Maximum").boundsInRoot.center)
            scene.settle()
            scene.click(scene.requireExact("Apply").boundsInRoot.center)
            scene.settle()
            assertEquals("Custom Revenue", savedMeasure?.label)
            assertEquals(MeasureFn.Max, savedMeasure?.fn)
        }
    }

    @Test
    fun recipeCardDescriptionFormatsNonZeroUpdatedAtAndPreservesCustomDescription() {
        val nowMs = 1_719_400_300_000L
        val baseRecipe =
            ExploreRecipe(
                id = "r1",
                name = "Recipe",
                description = "",
                createdAt = "1719400000",
                updatedAt = "1719400000",
                defaultMode = ExploreMode.Pivot,
            )

        assertEquals(
            "Custom note",
            recipeCardDescription(baseRecipe.copy(description = "Custom note"), nowMs),
        )
        assertEquals(
            "Updated ${formatTime("1719400000", nowMs)}",
            recipeCardDescription(baseRecipe, nowMs),
        )
        assertEquals("", recipeCardDescription(baseRecipe.copy(updatedAt = "0"), nowMs))
        assertEquals("", recipeCardDescription(baseRecipe.copy(updatedAt = ""), nowMs))
        assertEquals(
            "",
            recipeCardDescription(baseRecipe.copy(updatedAt = "not-a-timestamp"), nowMs),
        )
    }

    @Test
    fun filterDraftIsValidAcceptsTrimmedNumericValues() {
        val single =
            FilterDraft(
                id = "f1",
                column = "t0__amount",
                label = "Amount",
                kind = FilterEditorKind.Value,
                valueOp = ValueFilterOp.GreaterThan,
                measureAlias = "sum_amount",
                text = " 10 ",
            )
        assertTrue(single.isValid)

        val between =
            single.copy(
                valueOp = ValueFilterOp.Between,
                text = " 10.5 ",
                secondText = " 20.5 ",
            )
        assertTrue(between.isValid)
        assertFalse(between.copy(secondText = "   ").isValid)

        val topN =
            single.copy(
                kind = FilterEditorKind.TopN,
                valueOp = ValueFilterOp.Top,
                count = " 5 ",
            )
        assertTrue(topN.isValid)
        val filter = assertNotNull(topN.toFilter() as? PivotFilter.Value)
        assertEquals(5, filter.count)
    }

    @Test
    fun recipeLibraryDialogMarksUnmappedNonQueryRecipesUnavailable() {
        val sample =
            QueryResult(
                columns = listOf(ResultColumn("status", "varchar")),
                rows = listOf(listOf(ResultCell.text("pending"))),
                rowCount = 1,
                truncated = false,
                warnings = emptyList(),
            )
        val spec =
            QuerySpec(
                tables = listOf(TableRef("public", "orders", "t0")),
                columns = emptyList(),
                joins = emptyList(),
                filters = FilterGroup.empty(),
                limit = 100,
            )
        val conn =
            ConnectionDef(
                id = "c1",
                name = "Local",
                dialect = Dialect.Postgres,
                host = "localhost",
                port = 5432,
                database = "app",
                username = "reader",
            )
        val explore = ExploreViewModel(createExploreSession(conn, spec, sample))
        val unmappedRecipe =
            ExploreRecipe(
                id = "r-unmapped",
                name = "Broken Non-Query Recipe",
                createdAt = "1",
                updatedAt = "1",
                defaultMode = ExploreMode.Pivot,
                pivot = ExploreConfig(rowDimensions = listOf(PivotDimension("missing_col"))),
                requiredFields =
                    listOf(RecipeField("missing_col", "missing_col", "varchar", "orders")),
            )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val recipesVm =
            RecipesViewModel(
                object : FakeSafeDbServiceSupport() {},
                scope,
                Dispatchers.Unconfined,
            )
        var applied = false
        try {
            withComposeScene(
                width = 900,
                height = 700,
                content = {
                    SafeDbTheme(isDark = false) {
                        RecipeLibraryDialog(
                            explore = explore,
                            recipes = listOf(unmappedRecipe),
                            recipesViewModel = recipesVm,
                            onApply = { applied = true },
                            onDismiss = {},
                        )
                    }
                },
            ) { scene ->
                assertNotNull(scene.findContaining("1 field need mapping"))
                val cardTitle = scene.requireExact("Broken Non-Query Recipe")
                scene.click(cardTitle.boundsInRoot.center)
                scene.settle()

                assertFalse(applied)
                assertNull(scene.findContaining("Map recipe fields"))
            }
        } finally {
            scope.cancel()
        }
    }

    private fun chartSwitchFields(): List<ExploreFieldOption> =
        listOf(
            buildField("created_at", "timestamp"),
            buildField("region", "varchar"),
            buildField("amount", "decimal"),
            buildField("qty", "int"),
        )

    private fun sumAmountMeasure(): VisualizationMeasure =
        VisualizationMeasure(
            alias = "sum_amount",
            fn = MeasureFn.Sum,
            sourceColumn = "amount",
            label = "Sum amount",
        )

    private fun sumQtyMeasure(): VisualizationMeasure =
        VisualizationMeasure(
            alias = "sum_qty",
            fn = MeasureFn.Sum,
            sourceColumn = "qty",
            label = "Sum qty",
        )

    private fun buildField(name: String, type: String): ExploreFieldOption =
        buildExploreFieldOptions(
                QueryResult(
                    columns = listOf(ResultColumn(name, type)),
                    rows = emptyList(),
                    rowCount = 0,
                    truncated = false,
                    warnings = emptyList(),
                ),
                tables = emptyList(),
            )
            .single()
}

package com.safedb.export

import com.safedb.explore.ChartType
import com.safedb.explore.ExplorePreviewResult
import com.safedb.explore.ExploreSession
import com.safedb.explore.PivotRowKind
import com.safedb.explore.VisualizationConfig
import com.safedb.explore.VisualizationMark
import com.safedb.explore.VisualizationPreview
import com.safedb.explore.VisualizationTableColumnKind
import com.safedb.explore.WorksheetRowKind
import com.safedb.explore.WorksheetTableProjection
import com.safedb.explore.displayColumnLabels
import com.safedb.explore.formatWorksheetCellNumber
import com.safedb.explore.pivotCellLineageKey
import com.safedb.explore.visualizationTableColumns
import com.safedb.model.QueryResult
import com.safedb.model.ResultCell
import com.safedb.ui.chart.CategoryLabelEntry
import com.safedb.ui.chart.LegendEntryLimit
import com.safedb.ui.chart.NiceValueAxis
import com.safedb.ui.chart.PlotClearance
import com.safedb.ui.chart.barLabelCenter
import com.safedb.ui.chart.barValueLabelText
import com.safedb.ui.chart.categoryLabelStep
import com.safedb.ui.chart.chartPlotInsets
import com.safedb.ui.chart.clampLabelX
import com.safedb.ui.chart.compactNumber
import com.safedb.ui.chart.estimatedBarLabelHeight
import com.safedb.ui.chart.estimatedBarLabelWidth
import com.safedb.ui.chart.legendSeriesLabel
import com.safedb.ui.chart.selectHorizontalCategoryLabels
import com.safedb.ui.chart.visualizationGeometry
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json

// Data embedded in the exported document. The DTOs are flattened for the report's JavaScript:
// drill indices, header spans, and chart geometry are precomputed here so the script only
// instantiates what it is given.
@Serializable
internal data class HtmlReport(
    val meta: HtmlReportMeta,
    val source: HtmlSourceTable? = null,
    val pivot: HtmlPivotSection? = null,
    val table: HtmlTableSection? = null,
    val chart: HtmlChartSection? = null,
)

@Serializable
internal data class HtmlReportMeta(
    val title: String,
    val connectionLabel: String,
    val mode: String,
    val sampleRowCount: Int,
    val sampleTruncated: Boolean,
    val sampledAt: String,
    val generatedAt: String,
    val warnings: List<String>,
)

@Serializable
internal data class HtmlCell(
    val t: String,
    val n: Double? = null,
    val d: List<Int>? = null,
    // Marks formula-error cells so the numeric survey can skip them; never serialized.
    @Transient val err: Boolean = false,
)

@Serializable
internal data class HtmlSourceTable(val columns: List<String>, val rows: List<List<String>>)

// start/span are in value-column units so header rows that do not tile every leaf can still be
// positioned with gap fillers.
@Serializable
internal data class HtmlHeaderCell(
    val label: String,
    val start: Int,
    val span: Int,
    val isTotal: Boolean = false,
)

@Serializable
internal data class HtmlPivotRow(
    val label: String? = null,
    val depth: Int = 0,
    val kind: String = "leaf",
    val cells: List<HtmlCell>,
)

@Serializable
internal data class HtmlPivotSection(
    val headerRows: List<List<HtmlHeaderCell>>,
    val leafHeaders: List<HtmlHeaderCell>,
    val hasRowLabels: Boolean,
    val rows: List<HtmlPivotRow>,
    val overflowMessage: String? = null,
)

@Serializable internal data class HtmlTableColumn(val label: String, val numeric: Boolean = false)

@Serializable
internal data class HtmlTableRow(
    val cells: List<HtmlCell>,
    val kind: String = "detail",
    val depth: Int = 0,
    val d: List<Int>? = null,
)

// Fields that JS reads unconditionally have no defaults: the compact serializer omits
// default-valued fields, and a missing list would crash the script.
@Serializable
internal data class HtmlTableSection(
    val columns: List<HtmlTableColumn>,
    val rows: List<HtmlTableRow>,
    val sortable: Boolean,
)

@Serializable
internal data class HtmlChartShape(
    val kind: String,
    val x: Double? = null,
    val y: Double? = null,
    val w: Double? = null,
    val h: Double? = null,
    val cx: Double? = null,
    val cy: Double? = null,
    val r: Double? = null,
    val points: String? = null,
    val series: Int = 0,
    val tooltip: String? = null,
    val d: List<Int>? = null,
    val label: String? = null,
    val lx: Double? = null,
    val ly: Double? = null,
)

@Serializable internal data class HtmlAxisTick(val pos: Double, val label: String)

@Serializable
internal data class HtmlKpi(
    val value: String,
    val label: String,
    val sublabel: String,
    val d: List<Int>? = null,
)

@Serializable
internal data class HtmlChartSection(
    val title: String,
    val width: Int,
    val height: Int,
    val plot: List<Double>,
    val horizontal: Boolean,
    val shapes: List<HtmlChartShape>,
    val valueTicks: List<HtmlAxisTick>,
    val secondaryValueTicks: List<HtmlAxisTick> = emptyList(),
    val categoryTicks: List<HtmlAxisTick>,
    val legend: List<String>,
    val legendMore: Int,
    val kpis: List<HtmlKpi>,
)

internal const val CHART_EXPORT_WIDTH = 960
internal const val CHART_EXPORT_HEIGHT = 420

private val reportJson = Json

fun writePivotReportHtml(
    session: ExploreSession,
    preview: ExplorePreviewResult,
    output: OutputStream,
) {
    output.write(
        renderHtmlDocument(buildPivotReport(session, preview)).toByteArray(StandardCharsets.UTF_8),
    )
}

fun writeWorksheetReportHtml(
    session: ExploreSession,
    projection: WorksheetTableProjection,
    warnings: List<String>,
    output: OutputStream,
) {
    output.write(
        renderHtmlDocument(buildWorksheetReport(session, projection, warnings))
            .toByteArray(StandardCharsets.UTF_8),
    )
}

fun writeVisualizationReportHtml(
    session: ExploreSession,
    preview: VisualizationPreview,
    config: VisualizationConfig,
    output: OutputStream,
) {
    output.write(
        renderHtmlDocument(buildVisualizationReport(session, preview, config))
            .toByteArray(StandardCharsets.UTF_8),
    )
}

internal fun buildPivotReport(session: ExploreSession, preview: ExplorePreviewResult): HtmlReport {
    val layout = preview.layout
    val result = preview.result
    val meta = reportMeta(session, "pivot", preview.warnings)
    val aligned =
        layout.formattedRows.size == result.rows.size && layout.rowEntries.size == result.rows.size
    if (!aligned) return HtmlReport(meta = meta, table = tableSectionFrom(result))

    val measures = layout.measures
    val hasRowLabels = layout.rowDimensions.isNotEmpty()
    val offset = layout.rowDimensions.size
    val headerRows =
        layout.columnHeaderRows.map { row ->
            row.map { header ->
                HtmlHeaderCell(
                    label = header.label,
                    start = header.startLeafIndex * measures.size,
                    span = header.leafSpan * measures.size,
                    isTotal = header.isTotal,
                )
            }
        }
    val leafHeaders =
        layout.columnLeaves.flatMapIndexed { leafIndex, leaf ->
            measures.mapIndexed { measureIndex, measure ->
                HtmlHeaderCell(
                    label = measure.label,
                    start = leafIndex * measures.size + measureIndex,
                    span = 1,
                    isTotal = leaf.isSubtotal || leaf.isGrandTotal,
                )
            }
        }
    val subtotalPathKeys =
        layout.rowEntries
            .asSequence()
            .filter { it.kind == PivotRowKind.Subtotal && it.hasChildren && it.expanded }
            .map { it.pathKey }
            .toHashSet()
    val openAncestorKeys = mutableListOf<String>()
    val rows = mutableListOf<HtmlPivotRow>()
    result.rows.forEachIndexed { rowIndex, cells ->
        val entry = layout.rowEntries[rowIndex]
        val formatted = layout.formattedRows[rowIndex]
        val dataCells =
            (offset until cells.size).map { column ->
                val leaf = layout.columnLeaves.getOrNull((column - offset) / measures.size)
                val measure = measures.getOrNull((column - offset) % measures.size)
                // Group rows carry no values, mirroring the in-app drillable rule.
                val drill =
                    if (entry.kind != PivotRowKind.Group && leaf != null && measure != null) {
                        layout.cellLineage[
                                pivotCellLineageKey(entry.pathKey, leaf.pathKey, measure.alias)]
                            ?.takeIf { it.isNotEmpty() }
                    } else {
                        null
                    }
                HtmlCell(
                    t =
                        if (cells[column] is ResultCell.Null) ""
                        else formatted.getOrElse(column) { "" },
                    d = drill,
                )
            }
        if (entry.kind == PivotRowKind.GrandTotal) {
            openAncestorKeys.clear()
            rows +=
                HtmlPivotRow(
                    label = if (hasRowLabels) entry.label else null,
                    depth = entry.depth,
                    kind = entry.kind.name.lowercase(),
                    cells = dataCells,
                )
            return@forEachIndexed
        }
        val pathSegments = entry.pathKey.split('/')
        val commonPrefix =
            (0 until minOf(openAncestorKeys.size, entry.depth)).firstOrNull { d ->
                openAncestorKeys[d] != pathSegments.getOrElse(d) { "" }
            } ?: minOf(openAncestorKeys.size, entry.depth)
        while (openAncestorKeys.size > commonPrefix) {
            openAncestorKeys.removeAt(openAncestorKeys.lastIndex)
        }
        if (offset >= 2) {
            for (d in commonPrefix until entry.depth) {
                val ancestorPathKey = pathSegments.take(d + 1).joinToString("/")
                if (ancestorPathKey !in subtotalPathKeys) {
                    rows +=
                        HtmlPivotRow(
                            label = if (hasRowLabels) formatted.getOrElse(d) { "" } else null,
                            depth = d,
                            kind = "group",
                            cells = List(dataCells.size) { HtmlCell("") },
                        )
                }
                openAncestorKeys += pathSegments.getOrElse(d) { "" }
            }
        }
        rows +=
            HtmlPivotRow(
                label = if (hasRowLabels) entry.label else null,
                depth = entry.depth,
                kind = entry.kind.name.lowercase(),
                cells = dataCells,
            )
        if (
            (entry.kind == PivotRowKind.Group ||
                (entry.kind == PivotRowKind.Subtotal && entry.hasChildren && entry.expanded)) &&
                entry.depth < pathSegments.size
        ) {
            openAncestorKeys += pathSegments[entry.depth]
        }
    }
    return HtmlReport(
        // The pivot section renders overflowMessage itself; repeating it in the header
        // warnings would show the same sentence twice.
        meta = meta.copy(warnings = meta.warnings.filterNot { it == layout.overflowMessage }),
        source = buildSourceTable(session),
        pivot =
            HtmlPivotSection(
                headerRows = headerRows,
                leafHeaders = leafHeaders,
                hasRowLabels = hasRowLabels,
                rows = rows,
                overflowMessage = layout.overflowMessage,
            ),
    )
}

internal fun buildWorksheetReport(
    session: ExploreSession,
    projection: WorksheetTableProjection,
    warnings: List<String>,
): HtmlReport {
    val rows =
        projection.rows.map { row ->
            val cells = buildList {
                if (projection.hasRowLabels) add(HtmlCell(row.rowLabel.orEmpty()))
                row.cells.forEachIndexed { index, cell ->
                    val error = cell.error
                    if (error != null) {
                        add(HtmlCell("Error: $error", err = true))
                    } else {
                        val (plainText, numeric) = cellToHtmlDisplay(cell.value)
                        val formattedText =
                            formatWorksheetCellNumber(
                                cell.value,
                                projection.columns.getOrNull(index)?.numberFormat,
                            ) ?: plainText
                        add(HtmlCell(formattedText, numeric))
                    }
                }
            }
            HtmlTableRow(
                cells = cells,
                kind =
                    when (row.kind) {
                        WorksheetRowKind.Detail -> "detail"
                        WorksheetRowKind.Group -> "group"
                        WorksheetRowKind.GrandTotal -> "total"
                    },
                depth = row.depth,
                d =
                    row.sourceRowIndex
                        ?.takeIf { row.kind == WorksheetRowKind.Detail }
                        ?.let(::listOf),
            )
        }
    val columns = buildList {
        if (projection.hasRowLabels) add("Group")
        projection.columns.mapTo(this) { it.label }
    }
    val flat = rows.all { it.kind == "detail" }
    return HtmlReport(
        meta = reportMeta(session, "worksheet", warnings),
        source = buildSourceTable(session),
        table =
            HtmlTableSection(
                columns = columnsWithNumericFlags(columns, rows),
                rows = rows,
                // Sorting a grouped worksheet would jumble rows out of their groups.
                sortable = flat,
            ),
    )
}

internal fun buildVisualizationReport(
    session: ExploreSession,
    preview: VisualizationPreview,
    config: VisualizationConfig,
): HtmlReport =
    HtmlReport(
        meta = reportMeta(session, "visualization", preview.warnings),
        source = buildSourceTable(session),
        chart = buildChartSection(preview, config),
        table =
            if (preview.marks.isNotEmpty()) buildVisualizationTableSection(preview, config)
            else null,
    )

internal fun buildSourceTable(session: ExploreSession): HtmlSourceTable {
    val labels = displayColumnLabels(session.sample.columns, session.baseSpec.tables)
    return HtmlSourceTable(
        columns = session.sample.columns.map { labels.getValue(it.name) },
        rows = session.sample.rows.map { row -> row.map { cellToHtmlDisplay(it).first } },
    )
}

internal fun buildChartSection(
    preview: VisualizationPreview,
    config: VisualizationConfig,
): HtmlChartSection {
    val width = CHART_EXPORT_WIDTH
    val height = CHART_EXPORT_HEIGHT
    val chartType = preview.chartType
    if (chartType == ChartType.Kpi) {
        val mark = preview.marks.first()
        return HtmlChartSection(
            title = preview.title,
            width = width,
            height = height,
            plot = emptyList(),
            horizontal = false,
            shapes = emptyList(),
            valueTicks = emptyList(),
            categoryTicks = emptyList(),
            legend = emptyList(),
            legendMore = 0,
            kpis =
                listOf(
                    HtmlKpi(
                        value = mark.formattedY,
                        label = mark.measureLabel,
                        sublabel = "${mark.sourceRowIndices.size} contributing rows",
                        d = mark.sourceRowIndices.takeIf { it.isNotEmpty() },
                    ),
                ),
        )
    }

    val horizontal = config.isHorizontalBar(chartType)
    val labelLineHeight = 12f
    val insets =
        chartPlotInsets(
            preview = preview,
            config = config,
            lineHeight = labelLineHeight,
            gapPx = 6f,
            clearance = PlotClearance(top = 20f, bottom = 22f),
            measureLabelWidth = { estimatedLabelWidth(truncatedTickLabel(it)) },
        )
    val geometry = visualizationGeometry(preview, config, width.toFloat(), height.toFloat(), insets)
    val plot = geometry.plot
    val multiSeries = preview.series.size > 1
    val seriesIndex = preview.series.mapIndexed { index, series -> series.key to index }.toMap()
    val marksById = preview.marks.associateBy { it.id }

    val shapes = mutableListOf<HtmlChartShape>()
    when (chartType) {
        ChartType.Bar,
        ChartType.Histogram ->
            geometry.regions.mapTo(shapes) { region ->
                val mark = marksById.getValue(region.markId)
                val seriesIdx = seriesIndex[mark.seriesKey] ?: 0
                val labelText = if (config.showLabels) barValueLabelText(mark, config) else null
                val labelCenter = labelText?.let {
                    barLabelCenter(
                        bounds = region.bounds,
                        labelWidth = estimatedBarLabelWidth(it),
                        labelHeight = estimatedBarLabelHeight(),
                        horizontalBars = horizontal,
                    )
                }
                HtmlChartShape(
                    kind = "rect",
                    x = region.bounds.left.rounded(),
                    y = region.bounds.top.rounded(),
                    w = region.bounds.width.rounded(),
                    h = region.bounds.height.rounded(),
                    series = seriesIdx,
                    tooltip = markTooltip(mark, multiSeries),
                    d = mark.sourceRowIndices.takeIf { it.isNotEmpty() },
                    label = labelText.takeIf { labelCenter != null },
                    lx = labelCenter?.x?.rounded(),
                    ly = labelCenter?.y?.rounded(),
                )
            }
        ChartType.Line -> {
            // DOM order is SVG hit order: all polylines go first so no series' stroke sits
            // above another series' points, and circles go in reverse mark order so the
            // earliest overlapping mark wins, like the app's first-region hit test.
            val circles = mutableListOf<HtmlChartShape>()
            preview.marks
                .groupBy { it.seriesKey }
                .forEach { (key, marks) ->
                    val points =
                        marks
                            .mapNotNull { geometry.points[it.id] }
                            .joinToString(" ") { "${it.x.rounded()},${it.y.rounded()}" }
                    shapes +=
                        HtmlChartShape(
                            kind = "polyline",
                            points = points,
                            series = seriesIndex[key] ?: 0,
                        )
                    marks.mapNotNullTo(circles) { mark ->
                        val point = geometry.points[mark.id] ?: return@mapNotNullTo null
                        HtmlChartShape(
                            kind = "circle",
                            cx = point.x.rounded(),
                            cy = point.y.rounded(),
                            r = 4.5,
                            series = seriesIndex[key] ?: 0,
                            tooltip = markTooltip(mark, multiSeries),
                            d = mark.sourceRowIndices.takeIf { it.isNotEmpty() },
                        )
                    }
                }
            shapes += circles.asReversed()
        }
        ChartType.Scatter ->
            // Reversed for the same reason as line circles: first mark wins overlaps.
            geometry.regions.asReversed().mapTo(shapes) { region ->
                val mark = marksById.getValue(region.markId)
                HtmlChartShape(
                    kind = "circle",
                    cx = region.bounds.center.x.rounded(),
                    cy = region.bounds.center.y.rounded(),
                    r = (region.bounds.width / 2f).rounded(),
                    series = seriesIndex[mark.seriesKey] ?: 0,
                    tooltip = markTooltip(mark, multiSeries),
                    d = mark.sourceRowIndices.takeIf { it.isNotEmpty() },
                )
            }
        ChartType.Auto,
        null -> Unit
    }

    fun axisTicks(axis: NiceValueAxis): List<HtmlAxisTick> =
        axis.ticks.map { value ->
            val fraction = axis.fraction(value).toFloat().coerceIn(0f, 1f)
            HtmlAxisTick(
                pos =
                    if (horizontal) (plot.left + plot.width * fraction).rounded()
                    else (plot.bottom - plot.height * fraction).rounded(),
                label = compactNumber(value),
            )
        }

    val valueTicks = axisTicks(geometry.valueAxis)
    val categories = preview.marks.distinctBy { it.xKey }
    val centered =
        categories
            .mapNotNull { mark ->
                geometry.categoryCenters[mark.xKey]?.let { center ->
                    val label = truncatedTickLabel(mark.xLabel)
                    CategoryLabelEntry(
                        xKey = mark.xKey,
                        text = label,
                        center = center,
                        naturalWidth = estimatedLabelWidth(label),
                    )
                }
            }
            .sortedBy { it.center }
    val categoryTicks =
        if (horizontal) {
            val band = plot.height / centered.size.coerceAtLeast(1)
            val step = categoryLabelStep(labelLineHeight + 2f, band)
            centered
                .filterIndexed { index, _ -> index % step == 0 }
                .map { entry -> HtmlAxisTick(pos = entry.center.rounded(), label = entry.text) }
        } else {
            selectHorizontalCategoryLabels(
                    entries = centered,
                    plotLeft = plot.left,
                    gapPx = 6f,
                    canvasWidth = width.toFloat(),
                    evenlySpaced = chartType != ChartType.Scatter,
                )
                .map { entry ->
                    val drawX =
                        clampLabelX(
                            entry.center - entry.naturalWidth / 2f,
                            entry.naturalWidth,
                            plot.left,
                            width.toFloat(),
                        )
                    HtmlAxisTick(
                        pos = (drawX + entry.naturalWidth / 2f).rounded(),
                        label = entry.text,
                    )
                }
        }
    val secondaryValueTicks = geometry.secondaryValueAxis?.let(::axisTicks).orEmpty()
    val shownLegend = if (multiSeries) preview.series.take(LegendEntryLimit) else emptyList()
    return HtmlChartSection(
        title = preview.title,
        width = width,
        height = height,
        plot =
            listOf(
                plot.left.rounded(),
                plot.top.rounded(),
                plot.right.rounded(),
                plot.bottom.rounded(),
            ),
        horizontal = horizontal,
        shapes = shapes,
        valueTicks = valueTicks,
        secondaryValueTicks = secondaryValueTicks,
        categoryTicks = categoryTicks,
        legend = shownLegend.map { legendSeriesLabel(it, preview.hasSecondaryAxis, horizontal) },
        legendMore = if (multiSeries) preview.series.size - shownLegend.size else 0,
        kpis = emptyList(),
    )
}

internal fun buildVisualizationTableSection(
    preview: VisualizationPreview,
    config: VisualizationConfig,
): HtmlTableSection {
    val columnSpecs = visualizationTableColumns(preview.chartType, config)
    val rows =
        preview.marks.map { mark ->
            HtmlTableRow(
                cells =
                    columnSpecs.map { spec ->
                        when (spec.kind) {
                            VisualizationTableColumnKind.ScatterX ->
                                finiteNumericCell(
                                    mark.xLabel.ifBlank { mark.xValue?.toString().orEmpty() },
                                    mark.xValue,
                                )
                            VisualizationTableColumnKind.ScatterY,
                            VisualizationTableColumnKind.Value ->
                                finiteNumericCell(mark.formattedY, mark.y)
                            VisualizationTableColumnKind.Category -> HtmlCell(mark.xLabel)
                            VisualizationTableColumnKind.Series -> HtmlCell(mark.seriesLabel)
                            VisualizationTableColumnKind.Size ->
                                finiteNumericCell(mark.size?.toString().orEmpty(), mark.size)
                            VisualizationTableColumnKind.Measure -> HtmlCell(mark.measureLabel)
                            VisualizationTableColumnKind.SourceRows ->
                                sourceRowCountCell(mark.sourceRowIndices.size)
                        }
                    },
            )
        }
    return HtmlTableSection(
        columns = columnsWithNumericFlags(columnSpecs.map { it.label }, rows),
        rows = rows,
        sortable = true,
    )
}

private fun finiteNumericCell(text: String, value: Double?): HtmlCell =
    HtmlCell(text, value?.takeIf(Double::isFinite))

private fun sourceRowCountCell(count: Int): HtmlCell = HtmlCell(count.toString(), count.toDouble())

internal fun tableSectionFrom(result: QueryResult): HtmlTableSection {
    val rows =
        result.rows.map { row ->
            HtmlTableRow(
                cells =
                    row.map { cell ->
                        val (text, numeric) = cellToHtmlDisplay(cell)
                        HtmlCell(text, numeric)
                    },
            )
        }
    return HtmlTableSection(
        columns = columnsWithNumericFlags(result.columns.map { it.name }, rows),
        rows = rows,
        sortable = true,
    )
}

private fun columnsWithNumericFlags(
    labels: List<String>,
    rows: List<HtmlTableRow>,
): List<HtmlTableColumn> = labels.mapIndexed { index, label ->
    // Error cells are excluded like empties: one bad formula row must not turn a numeric
    // column into locale text sorting.
    val cells =
        rows.mapNotNull { it.cells.getOrNull(index) }.filter { !it.err && it.t.isNotEmpty() }
    HtmlTableColumn(
        label = label,
        numeric = cells.isNotEmpty() && cells.all { it.n != null },
    )
}

private fun reportMeta(
    session: ExploreSession,
    mode: String,
    warnings: List<String>,
): HtmlReportMeta =
    HtmlReportMeta(
        title = "${session.connectionLabel} · ${mode.replaceFirstChar { it.uppercase() }} report",
        connectionLabel = session.connectionLabel,
        mode = mode,
        sampleRowCount = session.sample.rowCount,
        sampleTruncated = session.sample.truncated,
        sampledAt = formatTimestamp(Instant.ofEpochSecond(session.sampleFetchedAtEpochSec)),
        generatedAt = formatTimestamp(Instant.now()),
        warnings = warnings,
    )

private val timestampFormat =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT).withZone(ZoneId.systemDefault())

private fun formatTimestamp(instant: Instant): String = timestampFormat.format(instant)

private fun cellToHtmlDisplay(cell: ResultCell): Pair<String, Double?> =
    when (cell) {
        is ResultCell.Null -> "" to null
        is ResultCell.BoolCell -> cell.value.toString() to null
        is ResultCell.IntegerCell -> cell.value.toString() to cell.value.toDouble()
        // Non-finite doubles must not reach the JSON island: the default Json rejects them.
        is ResultCell.FloatCell -> cell.value.toString() to cell.value.takeIf(Double::isFinite)
        is ResultCell.TextCell -> cell.value.text to null
        // Base64 payloads are useless in a report and can be huge; a placeholder keeps the
        // document light. This intentionally diverges from the CSV export.
        is ResultCell.BinaryCell -> "(binary)" to null
    }

private fun markTooltip(mark: VisualizationMark, multiSeries: Boolean): String = buildString {
    append(mark.xLabel)
    append('\n')
    append(if (multiSeries) mark.seriesLabel else mark.measureLabel)
    append(": ")
    append(mark.formattedY)
    append('\n')
    val rows = mark.sourceRowIndices.size
    append("$rows contributing row${if (rows == 1) "" else "s"}")
}

private fun estimatedLabelWidth(label: String): Float = label.length * 7f + 4f

private fun truncatedTickLabel(label: String): String =
    if (label.length > 24) label.take(23) + "…" else label

private fun Float.rounded(): Double = (this * 10f).roundToInt() / 10.0

internal fun String.htmlEscaped(): String =
    replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

internal fun renderHtmlDocument(report: HtmlReport): String {
    // All report data lives in the JSON island and reaches the page through
    // createElement/textContent in REPORT_JS, so markup escaping is only needed for the title.
    // Escaping "<" closes the script-injection door (</script>, <!--) in one move: it only
    // occurs inside JSON string literals, where < is a valid escape.
    val json = reportJson.encodeToString(HtmlReport.serializer(), report).replace("<", "\\u003c")
    return buildString {
        append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n")
        append("<meta charset=\"utf-8\">\n")
        append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n")
        append("<title>").append(report.meta.title.htmlEscaped()).append("</title>\n")
        append("<style>\n").append(REPORT_CSS).append("\n</style>\n")
        append("</head>\n<body>\n")
        append("<noscript>This report requires JavaScript.</noscript>\n")
        append("<div id=\"app\"></div>\n")
        append("<dialog id=\"drill\"></dialog>\n")
        append("<script id=\"report-data\" type=\"application/json\">")
        append(json)
        append("</script>\n")
        append("<script>\n").append(REPORT_JS).append("\n</script>\n")
        append("</body>\n</html>\n")
    }
}

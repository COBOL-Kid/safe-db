package com.safedb.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.safedb.explore.ExploreMode
import com.safedb.explore.ExploreRecipe
import com.safedb.explore.PivotFilter
import com.safedb.model.ConnectionDef
import com.safedb.model.QueryResult
import com.safedb.model.QuerySpec
import com.safedb.ui.components.BannerKind
import com.safedb.ui.components.MessageBanner
import com.safedb.ui.components.PrimaryButton
import com.safedb.ui.components.SecondaryButton
import com.safedb.ui.components.StatusChip
import com.safedb.ui.components.StatusChipKind
import com.safedb.ui.theme.SafeDbTheme
import com.safedb.ui.theme.ScreenHeaderHorizontalPadding
import com.safedb.ui.theme.ToolbarHeaderVerticalPadding
import com.safedb.viewmodel.ExploreOrigin
import com.safedb.viewmodel.ExploreViewModel
import com.safedb.viewmodel.RecipesViewModel
import com.safedb.viewmodel.SampleStaleness
import java.io.File
import javax.swing.filechooser.FileNameExtensionFilter

@Composable
fun ExploreWindowContent(
    viewModel: ExploreViewModel,
    currentSpec: QuerySpec?,
    onClose: () -> Unit,
    origin: ExploreOrigin = ExploreOrigin.Builder,
    onRefreshSample: (() -> Unit)? = null,
    recipesViewModel: RecipesViewModel,
    connections: List<ConnectionDef> = emptyList(),
    onRunRecipe: (ExploreRecipe, ConnectionDef) -> Unit = { _, _ -> },
    activeConnectionId: String? = viewModel.session.connectionId,
    latestSampleRunId: Long? = null,
    modifier: Modifier = Modifier,
) {
    val session = viewModel.session
    val preview = viewModel.preview
    val activeMode = viewModel.workspace.activeMode
    val activePreviewLoading = viewModel.isLoading(activeMode)
    val config = viewModel.config
    val fields =
        remember(session.sample.columns, session.baseSpec.tables) {
            buildExploreFieldOptions(session.sample, session.baseSpec.tables)
        }
    val staleness =
        remember(viewModel, currentSpec, activeConnectionId, latestSampleRunId) {
            viewModel.staleness(currentSpec, activeConnectionId, latestSampleRunId)
        }
    var drillResult by remember { mutableStateOf<QueryResult?>(null) }
    var pivotRailVisible by remember { mutableStateOf(true) }
    var worksheetRailVisible by remember { mutableStateOf(true) }
    var visualizationRailVisible by remember { mutableStateOf(true) }
    val appWindow = LocalAppWindow.current

    drillResult?.let { result ->
        ExploreDrillDialog(
            result = result,
            onExport = {
                chooseExportFile("${session.connectionLabel}-details", "csv", parent = appWindow)
                    ?.let { viewModel.saveDrillResultCsv(result, it) }
            },
            onDismiss = { drillResult = null },
            exporting = viewModel.exporting,
            tables = session.baseSpec.tables,
        )
    }

    Column(modifier = modifier.fillMaxSize().background(SafeDbTheme.colors.workspaceBackground)) {
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .background(SafeDbTheme.colors.workspaceHeader)
                    .padding(
                        horizontal = ScreenHeaderHorizontalPadding,
                        vertical = ToolbarHeaderVerticalPadding,
                    ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "Explore",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "${session.connectionLabel} · Based on ${session.sample.rowCount} sampled rows",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            exploreTruncationExplanation(session.sample.truncated)?.let { explanation ->
                ExploreTruncationBadge(explanation)
            }
            if (activePreviewLoading) {
                Text(
                    "Refreshing…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ExploreModeSelector(
                selected = viewModel.workspace.activeMode,
                onSelect = viewModel::selectMode,
                modifier = Modifier.padding(horizontal = 10.dp),
            )
            ExploreRecipeActions(viewModel, recipesViewModel, connections, onRunRecipe)
            IconButton(onClick = onClose) {
                Icon(Icons.Default.Close, contentDescription = "Close Explore")
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
            ExploreStaleSampleWarning(
                staleness = staleness,
                origin = origin,
                onRefreshSample = onRefreshSample,
            )
            ExplorePreviewErrorBanner(viewModel.previewError(activeMode))
            when (activeMode) {
                ExploreMode.Pivot ->
                    Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        if (pivotRailVisible) {
                            ExploreConfigPanel(
                                config = config,
                                fields = fields,
                                onConfigChange = { next -> viewModel.updateConfig { next } },
                                memberOptionsFor = viewModel::memberOptions,
                                onReset = viewModel::resetConfig,
                                resetEnabled = !viewModel.isDefaultConfig(),
                                onHide = { pivotRailVisible = false },
                                modifier = Modifier.width(320.dp).fillMaxHeight(),
                            )
                        } else {
                            CollapsedExploreRail(ExploreMode.Pivot) { pivotRailVisible = true }
                        }
                        Box(
                            modifier =
                                Modifier.width(1.dp)
                                    .fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.outline),
                        )
                        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            ExploreFilterStrip(
                                filters =
                                    config.filters.filterIsInstance<PivotFilter.Members>().filter {
                                        it.pinned
                                    },
                                optionsFor = viewModel::memberOptions,
                                onSelectionChange = viewModel::updateMemberFilter,
                            )
                            ExplorePivotTable(
                                preview = preview,
                                config = config,
                                onConfigChange = { next -> viewModel.updateConfig { next } },
                                onToggleRow = viewModel::toggleRowPath,
                                onToggleColumn = viewModel::toggleColumnPath,
                                onDrill = { rowPath, columnPath, measureAlias ->
                                    if (!viewModel.isLoading(ExploreMode.Pivot)) {
                                        drillResult =
                                            viewModel.sourceRowsFor(
                                                rowPath,
                                                columnPath,
                                                measureAlias,
                                            )
                                    }
                                },
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                            )
                            ExploreExportBar(
                                viewModel,
                                enabled = !viewModel.isLoading(ExploreMode.Pivot),
                                onExportHtml = {
                                    chooseExportFile(
                                            session.connectionLabel,
                                            "html",
                                            parent = appWindow,
                                        )
                                        ?.let(viewModel::savePreviewHtml)
                                },
                            ) {
                                chooseExportFile(
                                        session.connectionLabel,
                                        "csv",
                                        parent = appWindow,
                                    )
                                    ?.let(viewModel::savePreviewCsv)
                            }
                        }
                    }
                ExploreMode.Worksheet ->
                    ExploreWorksheet(
                        sample = session.sample,
                        tables = session.baseSpec.tables,
                        config = viewModel.worksheetConfig,
                        preview = viewModel.worksheetPreview,
                        onConfigChange = { next -> viewModel.updateWorksheet { next } },
                        onColumnLayoutChange = viewModel::updateWorksheetColumnLayout,
                        onToggleGroup = viewModel::toggleWorksheetGroup,
                        configReplacementRevision = viewModel.worksheetConfigReplacementRevision,
                        railVisible = worksheetRailVisible,
                        onRailVisibilityChange = { worksheetRailVisible = it },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        exportBar = {
                            ExploreExportBar(
                                viewModel,
                                enabled =
                                    !viewModel.isLoading(ExploreMode.Worksheet) &&
                                        viewModel.hasVisibleWorksheetColumns(),
                                onExportHtml = {
                                    chooseExportFile(
                                            "${session.connectionLabel}-worksheet",
                                            "html",
                                            parent = appWindow,
                                        )
                                        ?.let(viewModel::saveWorksheetHtml)
                                },
                            ) {
                                chooseExportFile(
                                        "${session.connectionLabel}-worksheet",
                                        "csv",
                                        parent = appWindow,
                                    )
                                    ?.let(viewModel::saveWorksheetCsv)
                            }
                        },
                    )
                ExploreMode.Visualization ->
                    Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            if (visualizationRailVisible) {
                                VisualizationConfigPanel(
                                    config = viewModel.visualizationConfig,
                                    sample = session.sample,
                                    tables = session.baseSpec.tables,
                                    fields = fields,
                                    memberOptionsFor = viewModel::memberOptions,
                                    resolvedChartType = viewModel.visualizationPreview.chartType,
                                    transitionMessage = viewModel.visualizationTransitionNotice,
                                    onChartTypeChange = viewModel::selectVisualizationChartType,
                                    onConfigChange = { next ->
                                        viewModel.updateVisualization { next }
                                    },
                                    onApplyTemplate = viewModel::applyVisualizationTemplate,
                                    onReset = viewModel::resetVisualization,
                                    onHide = { visualizationRailVisible = false },
                                    modifier = Modifier.width(320.dp).fillMaxHeight(),
                                )
                            } else {
                                CollapsedExploreRail(ExploreMode.Visualization) {
                                    visualizationRailVisible = true
                                }
                            }
                            Box(
                                modifier =
                                    Modifier.width(1.dp)
                                        .fillMaxHeight()
                                        .background(MaterialTheme.colorScheme.outline),
                            )
                            Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                Column(
                                    modifier = Modifier.weight(1f).fillMaxWidth().padding(16.dp),
                                ) {
                                    if (viewModel.visualizationPreview.warnings.isNotEmpty()) {
                                        Column(
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            viewModel.visualizationPreview.warnings.forEach {
                                                warning ->
                                                MessageBanner(
                                                    text = warning,
                                                    kind = BannerKind.WARNING,
                                                )
                                            }
                                        }
                                    }
                                    VisualizationChart(
                                        preview = viewModel.visualizationPreview,
                                        config = viewModel.visualizationConfig,
                                        sampleRowCount = session.sample.rowCount,
                                        sampleTruncated = session.sample.truncated,
                                        onMarkClick = { markId ->
                                            if (!viewModel.isLoading(ExploreMode.Visualization)) {
                                                drillResult =
                                                    viewModel.sourceRowsForVisualizationMark(markId)
                                            }
                                        },
                                        modifier = Modifier.weight(1f).fillMaxWidth(),
                                    )
                                }
                                val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                                val themePalette = SafeDbTheme.palette
                                VisualizationExportBar(
                                    viewModel = viewModel,
                                    enabled =
                                        viewModel.visualizationPreview.ready &&
                                            !viewModel.isLoading(ExploreMode.Visualization),
                                    onExportHtml = {
                                        chooseExportFile(
                                                visualizationExportStem(
                                                    viewModel.visualizationPreview.title,
                                                    session.connectionLabel,
                                                ),
                                                "html",
                                                parent = appWindow,
                                            )
                                            ?.let(viewModel::saveVisualizationHtml)
                                    },
                                    onExportCsv = {
                                        chooseExportFile(
                                                visualizationExportStem(
                                                    viewModel.visualizationPreview.title,
                                                    session.connectionLabel,
                                                    dataExport = true,
                                                ),
                                                "csv",
                                                parent = appWindow,
                                            )
                                            ?.let(viewModel::saveVisualizationCsv)
                                    },
                                    onExportPng = {
                                        chooseExportFile(
                                                visualizationExportStem(
                                                    viewModel.visualizationPreview.title,
                                                    session.connectionLabel,
                                                ),
                                                "png",
                                                parent = appWindow,
                                            )
                                            ?.let {
                                                viewModel.saveVisualizationPng(
                                                    it,
                                                    isDark,
                                                    themePalette,
                                                )
                                            }
                                    },
                                )
                            }
                        }
                    }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun ExploreTruncationBadge(explanation: String) {
    val colors = SafeDbTheme.colors
    TooltipBox(
        positionProvider =
            TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = {
            PlainTooltip(
                maxWidth = 320.dp,
                containerColor = colors.warningContainer,
                contentColor = colors.onWarningContainer,
            ) {
                Text(explanation)
            }
        },
        state = rememberTooltipState(),
    ) {
        StatusChip(
            "Truncated",
            StatusChipKind.WARNING,
            modifier =
                Modifier.semantics(mergeDescendants = true) {
                    contentDescription = "Truncated. $explanation"
                },
        )
    }
}

@Composable
internal fun CollapsedExploreRail(mode: ExploreMode, onShow: () -> Unit) {
    Surface(
        modifier = Modifier.width(48.dp).fillMaxHeight(),
        color = SafeDbTheme.colors.workspacePanel,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            ModeIcon(mode, Modifier.padding(top = 14.dp).size(18.dp))
            IconButton(onClick = onShow) {
                Icon(
                    Icons.Default.ChevronRight,
                    contentDescription = "Show ${mode.displayName()} sidebar",
                )
            }
        }
    }
}

@Composable
private fun ExploreModeSelector(
    selected: ExploreMode,
    onSelect: (ExploreMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(3.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(modifier = Modifier.padding(3.dp)) {
            ExploreMode.entries.forEach { mode ->
                Surface(
                    shape = RoundedCornerShape(3.dp),
                    color =
                        if (mode == selected) MaterialTheme.colorScheme.primaryContainer
                        else Color.Transparent,
                    modifier = Modifier.clickable { onSelect(mode) },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ModeIcon(mode, Modifier.size(16.dp))
                        Text(
                            mode.displayName(),
                            modifier = Modifier.padding(start = 5.dp),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight =
                                if (mode == selected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
    }
}

internal data class ExploreStaleSampleBanner(val text: String, val showRefreshAction: Boolean)

internal fun exploreStaleSampleBanner(
    staleness: SampleStaleness,
    origin: ExploreOrigin,
    refreshAvailable: Boolean,
): ExploreStaleSampleBanner {
    // Refresh pulls from whichever surface opened this window, so the instructions have to name it
    // — telling a SQL-origin user to re-run in Builder never produces a sample and leaves Refresh
    // off.
    val surface =
        when (origin) {
            ExploreOrigin.Builder -> "Builder"
            ExploreOrigin.Sql -> "SQL"
        }
    return when (staleness) {
        SampleStaleness.Fresh -> ExploreStaleSampleBanner(text = "", showRefreshAction = false)
        SampleStaleness.ConnectionChanged ->
            ExploreStaleSampleBanner(
                text =
                    "The active connection changed. Reopen Explore from the query you " +
                        "want to inspect; Refresh cannot update this sample.",
                showRefreshAction = false,
            )
        SampleStaleness.NewerSample if refreshAvailable ->
            ExploreStaleSampleBanner(
                text =
                    "Newer $surface results are available. Refresh the Explore sample to load them.",
                showRefreshAction = true,
            )
        SampleStaleness.NewerSample ->
            ExploreStaleSampleBanner(
                text =
                    "Newer $surface results are available. Reopen Explore from $surface to inspect them.",
                showRefreshAction = false,
            )
        SampleStaleness.SpecChanged if refreshAvailable ->
            ExploreStaleSampleBanner(
                text =
                    "The $surface query changed. Refresh the Explore sample from the latest $surface results.",
                showRefreshAction = true,
            )
        SampleStaleness.SpecChanged ->
            ExploreStaleSampleBanner(
                text =
                    "The $surface query changed. Re-run the query in $surface, then refresh or reopen Explore.",
                showRefreshAction = false,
            )
    }
}

@Composable
private fun ExploreStaleSampleWarning(
    staleness: SampleStaleness,
    origin: ExploreOrigin,
    onRefreshSample: (() -> Unit)?,
) {
    if (staleness == SampleStaleness.Fresh) return
    val banner =
        exploreStaleSampleBanner(
            staleness = staleness,
            origin = origin,
            refreshAvailable = onRefreshSample != null,
        )
    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
        MessageBanner(
            text = banner.text,
            kind = BannerKind.WARNING,
            action =
                if (banner.showRefreshAction && onRefreshSample != null) {
                    { PrimaryButton(onClick = onRefreshSample) { Text("Refresh sample") } }
                } else null,
        )
    }
}

@Composable
private fun ExplorePreviewErrorBanner(error: String?) {
    if (error == null) return
    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
        MessageBanner(
            text = "This Explore view could not be refreshed: $error",
            kind = BannerKind.ERROR,
        )
    }
}

@Composable
private fun ExportBar(viewModel: ExploreViewModel, actions: @Composable () -> Unit) {
    val hasStatus = viewModel.exportMessage != null || viewModel.exportError != null
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (hasStatus) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val statusText = viewModel.exportError ?: viewModel.exportMessage.orEmpty()
                val statusColor =
                    if (viewModel.exportError != null) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant
                Text(
                    statusText,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = statusColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                SecondaryButton(onClick = viewModel::clearExportMessages) {
                    Text("Dismiss", maxLines = 1, softWrap = false)
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (viewModel.exporting) {
                Text(
                    "Exporting…",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            actions()
        }
    }
}

@Composable
private fun ExploreExportBar(
    viewModel: ExploreViewModel,
    enabled: Boolean,
    onExportHtml: () -> Unit,
    onExport: () -> Unit,
) {
    ExportBar(viewModel) {
        SecondaryButton(
            modifier = Modifier.padding(start = 8.dp),
            onClick = onExportHtml,
            enabled = enabled && !viewModel.exporting,
        ) {
            Text("Export HTML", maxLines = 1, softWrap = false)
        }
        PrimaryButton(
            modifier = Modifier.padding(start = 8.dp),
            onClick = onExport,
            enabled = enabled && !viewModel.exporting,
        ) {
            Text("Export CSV", maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun VisualizationExportBar(
    viewModel: ExploreViewModel,
    enabled: Boolean,
    onExportHtml: () -> Unit,
    onExportCsv: () -> Unit,
    onExportPng: () -> Unit,
) {
    ExportBar(viewModel) {
        SecondaryButton(
            modifier = Modifier.padding(start = 8.dp),
            onClick = onExportHtml,
            enabled = enabled && !viewModel.exporting,
        ) {
            Text("Export HTML", maxLines = 1, softWrap = false)
        }
        SecondaryButton(
            modifier = Modifier.padding(start = 8.dp),
            onClick = onExportCsv,
            enabled = enabled && !viewModel.exporting,
        ) {
            Text("Export chart data", maxLines = 1, softWrap = false)
        }
        PrimaryButton(
            modifier = Modifier.padding(start = 8.dp),
            onClick = onExportPng,
            enabled = enabled && !viewModel.exporting,
        ) {
            Text("Export PNG", maxLines = 1, softWrap = false)
        }
    }
}

internal fun visualizationExportStem(
    chartTitle: String,
    connectionLabel: String,
    dataExport: Boolean = false,
): String {
    val base =
        sanitizeFileNameSegment(chartTitle, "").take(64).trimEnd('-').ifEmpty {
            sanitizeFileNameSegment("$connectionLabel-chart", "chart")
        }
    return if (dataExport) "$base-data" else base
}

internal fun exploreExportFileName(stem: String, extension: String): String {
    val safeName = sanitizeFileNameSegment(stem, "explore")
    return "explore-$safeName.$extension"
}

internal fun normalizeExportFile(file: File, extension: String): File =
    if (file.extension.equals(extension, ignoreCase = true)) file
    else File("${file.path}.$extension")

private fun chooseExportFile(
    stem: String,
    extension: String,
    parent: java.awt.Component? = null,
): java.nio.file.Path? =
    chooseAppFile(
            open = false,
            title = "Export Explore ${extension.uppercase()}",
            suggestedFileName = exploreExportFileName(stem, extension),
            extensionFilter =
                FileNameExtensionFilter(
                    "${extension.uppercase()} files (*.$extension)",
                    extension,
                ),
            parent = parent,
            normalizeSaveFile = { normalizeExportFile(it, extension) },
        )
        ?.toPath()

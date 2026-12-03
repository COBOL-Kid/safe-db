package com.safedb.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.safedb.explore.ChartType
import com.safedb.explore.ExploreConfig
import com.safedb.explore.ExploreMode
import com.safedb.explore.ExplorePivotLayout
import com.safedb.explore.ExplorePreviewResult
import com.safedb.explore.ExploreRecipe
import com.safedb.explore.ExploreSession
import com.safedb.explore.ExploreWorkspaceState
import com.safedb.explore.PivotFilter
import com.safedb.explore.VisualizationConfig
import com.safedb.explore.VisualizationPreview
import com.safedb.explore.WorksheetColumnLayout
import com.safedb.explore.WorksheetConfig
import com.safedb.explore.WorksheetPreview
import com.safedb.explore.applyExplore
import com.safedb.explore.applyVisualization
import com.safedb.explore.applyWorksheet
import com.safedb.explore.displayColumnLabels
import com.safedb.explore.exploreSpecHash
import com.safedb.explore.formatWorksheetCellNumber
import com.safedb.explore.pivotCellKey
import com.safedb.explore.pivotCellLineageKey
import com.safedb.explore.projectWorksheetTable
import com.safedb.explore.remapRecipe
import com.safedb.explore.resolveRecipeFields
import com.safedb.explore.resolveWorksheetColumnLayout
import com.safedb.explore.withoutTransientState
import com.safedb.export.writePivotReportHtml
import com.safedb.export.writeQueryResultCsv
import com.safedb.export.writeVisualizationPng
import com.safedb.export.writeVisualizationReportHtml
import com.safedb.export.writeWorksheetReportHtml
import com.safedb.model.QueryResult
import com.safedb.model.QuerySpec
import com.safedb.model.ResultCell
import com.safedb.model.ThemePalette
import com.safedb.ui.VisualizationChartSwitchMemory
import com.safedb.ui.buildExploreFieldOptions
import com.safedb.ui.chartTypeTransitionMessage
import com.safedb.ui.reconcileSwitchMemoryOnEdit
import com.safedb.ui.transitionVisualizationChartType
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SampleStaleness {
    Fresh,
    ConnectionChanged,
    SpecChanged,
    NewerSample,
}

class ExploreViewModel(
    val session: ExploreSession,
    initialConfig: ExploreConfig? = null,
    initialWorkspace: ExploreWorkspaceState? = null,
    private val computationScope: CoroutineScope? = null,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    initialRecipe: ExploreRecipe? = null,
    private val sampleRunId: Long? = null,
) {
    private val defaultConfig = ExploreConfig.defaultFor(session.sample, session.baseSpec.tables)

    var workspace by
        mutableStateOf(
            initialWorkspace ?: ExploreWorkspaceState(pivot = initialConfig ?: defaultConfig),
        )
        private set

    val config: ExploreConfig
        get() = workspace.pivot

    val worksheetConfig: WorksheetConfig
        get() = workspace.worksheet

    val visualizationConfig: VisualizationConfig
        get() = workspace.visualization

    var preview by mutableStateOf(emptyExplorePreview())
        private set

    var worksheetPreview by mutableStateOf(emptyWorksheetPreview())
        private set

    var visualizationPreview by mutableStateOf(emptyVisualizationPreview())
        private set

    private var loadingModes by mutableStateOf(emptySet<ExploreMode>())

    private var previewErrors by mutableStateOf(emptyMap<ExploreMode, String>())

    fun isLoading(mode: ExploreMode): Boolean = mode in loadingModes

    fun previewError(mode: ExploreMode): String? = previewErrors[mode]

    private val previewTasks: Map<ExploreMode, PreviewTask<*>> =
        mapOf(
            ExploreMode.Pivot to
                PreviewTask(
                    ExploreMode.Pivot,
                    { applyExplore(session.sample, workspace.pivot) },
                    { preview = it },
                ),
            ExploreMode.Worksheet to
                PreviewTask(
                    ExploreMode.Worksheet,
                    {
                        applyWorksheet(session.sample, workspace.worksheet, session.baseSpec.tables)
                    },
                    { worksheetPreview = it },
                ),
            ExploreMode.Visualization to
                PreviewTask(
                    ExploreMode.Visualization,
                    {
                        applyVisualization(
                            session.sample,
                            workspace.visualization,
                            session.baseSpec.tables,
                        )
                    },
                    { visualizationPreview = it },
                ),
        )

    private val dirtyModes = mutableSetOf<ExploreMode>()
    private val memberOptionsCache = mutableMapOf<String, List<MemberOption>>()
    private val fieldOptions = buildExploreFieldOptions(session.sample, session.baseSpec.tables)
    private var visualizationSwitchMemory = VisualizationChartSwitchMemory()
    var appliedRecipeId by mutableStateOf<String?>(null)
        private set

    var worksheetConfigReplacementRevision by mutableStateOf(0)
        private set

    var visualizationTransitionNotice by mutableStateOf<String?>(null)
        private set

    var pendingRecipe by mutableStateOf<ExploreRecipe?>(null)
        private set

    private var appliedRecipeBaseline: ExploreWorkspaceState? = null
    var exportError by mutableStateOf<String?>(null)
        private set

    var exportMessage by mutableStateOf<String?>(null)
        private set

    var exporting by mutableStateOf(false)
        private set

    init {
        dirtyModes += ExploreMode.entries
        if (initialRecipe != null) {
            requestRecipe(initialRecipe, debounceMs = 0L)
        }
        if (initialRecipe == null || pendingRecipe != null) {
            refreshMode(workspace.activeMode, debounceMs = 0L)
        }
    }

    fun updateConfig(block: (ExploreConfig) -> ExploreConfig) {
        workspace = workspace.copy(pivot = block(workspace.pivot))
        refreshMode(ExploreMode.Pivot)
        exportError = null
        exportMessage = null
    }

    fun updateWorksheet(block: (WorksheetConfig) -> WorksheetConfig) {
        workspace = workspace.copy(worksheet = block(workspace.worksheet))
        refreshMode(ExploreMode.Worksheet)
        clearExportMessages()
    }

    fun updateWorksheetColumnLayout(layout: List<WorksheetColumnLayout>) {
        workspace = workspace.copy(worksheet = workspace.worksheet.copy(columnLayout = layout))
        clearExportMessages()
    }

    fun hasVisibleWorksheetColumns(): Boolean =
        resolveWorksheetColumnLayout(worksheetPreview.columns, worksheetConfig.columnLayout).any {
            it.visible
        }

    fun updateVisualization(block: (VisualizationConfig) -> VisualizationConfig) {
        val previous = workspace.visualization
        val next = block(previous)
        visualizationSwitchMemory =
            reconcileSwitchMemoryOnEdit(previous, next, visualizationSwitchMemory)
        visualizationTransitionNotice = null
        workspace = workspace.copy(visualization = next)
        refreshMode(ExploreMode.Visualization)
        clearExportMessages()
    }

    fun selectVisualizationChartType(target: ChartType) {
        val previous = workspace.visualization
        val (next, nextMemory) =
            transitionVisualizationChartType(
                previous,
                target,
                fieldOptions,
                visualizationSwitchMemory,
            )
        visualizationSwitchMemory = nextMemory
        visualizationTransitionNotice = chartTypeTransitionMessage(previous, next)
        workspace = workspace.copy(visualization = next)
        refreshMode(ExploreMode.Visualization)
        clearExportMessages()
    }

    fun selectMode(mode: ExploreMode) {
        workspace = workspace.copy(activeMode = mode)
        if (mode in dirtyModes) refreshMode(mode)
        clearExportMessages()
    }

    fun resetConfig() {
        workspace = workspace.copy(pivot = defaultConfig)
        refreshMode(ExploreMode.Pivot)
        clearExportMessages()
    }

    fun resetVisualization() {
        visualizationSwitchMemory = VisualizationChartSwitchMemory()
        visualizationTransitionNotice = null
        workspace = workspace.copy(visualization = VisualizationConfig())
        refreshMode(ExploreMode.Visualization)
        clearExportMessages()
    }

    fun isDefaultConfig(): Boolean =
        workspace.pivot.withoutTransientState() == defaultConfig.withoutTransientState()

    fun isDefaultWorksheet(): Boolean =
        workspace.worksheet.withoutTransientState() == WorksheetConfig()

    fun isDefaultVisualization(): Boolean = workspace.visualization == VisualizationConfig()

    fun isDirty(): Boolean = !isDefaultConfig()

    fun applyVisualizationTemplate(templateConfig: VisualizationConfig) {
        visualizationSwitchMemory = VisualizationChartSwitchMemory()
        visualizationTransitionNotice = null
        workspace =
            workspace.copy(activeMode = ExploreMode.Visualization, visualization = templateConfig)
        refreshMode(ExploreMode.Visualization)
        clearExportMessages()
    }

    fun applyRecipe(recipe: ExploreRecipe) {
        applyRecipe(recipe, debounceMs = PREVIEW_DEBOUNCE_MS)
    }

    private fun applyRecipe(recipe: ExploreRecipe, debounceMs: Long) {
        previewTasks.values.forEach { it.cancel() }
        loadingModes = emptySet()
        previewErrors = emptyMap()
        val worksheetWasReplaced =
            recipe.worksheet?.let { replacement -> replacement != workspace.worksheet } == true
        val visualizationWasReplaced =
            recipe.visualization?.let { replacement -> replacement != workspace.visualization } ==
                true
        workspace =
            workspace.copy(
                activeMode = recipe.defaultMode,
                pivot = recipe.pivot ?: workspace.pivot,
                worksheet = recipe.worksheet ?: workspace.worksheet,
                visualization = recipe.visualization ?: workspace.visualization,
            )
        if (worksheetWasReplaced) worksheetConfigReplacementRevision += 1
        if (visualizationWasReplaced) {
            visualizationSwitchMemory = VisualizationChartSwitchMemory()
            visualizationTransitionNotice = null
        }
        dirtyModes += setOf(ExploreMode.Pivot, ExploreMode.Worksheet, ExploreMode.Visualization)
        refreshMode(workspace.activeMode, debounceMs = debounceMs)
        appliedRecipeId = recipe.id
        appliedRecipeBaseline = workspace.recipeSnapshot()
        clearExportMessages()
    }

    fun requestRecipe(recipe: ExploreRecipe) {
        requestRecipe(recipe, debounceMs = PREVIEW_DEBOUNCE_MS)
    }

    private fun requestRecipe(recipe: ExploreRecipe, debounceMs: Long) {
        val mapping = resolveRecipeFields(recipe, session.sample, session.baseSpec)
        if (mapping.unresolved.isEmpty()) {
            applyRecipe(remapRecipe(recipe, mapping.resolved), debounceMs = debounceMs)
        } else {
            pendingRecipe = recipe
        }
    }

    fun applyPendingRecipe(mapping: Map<String, String>) {
        val recipe = pendingRecipe ?: return
        pendingRecipe = null
        applyRecipe(remapRecipe(recipe, mapping))
    }

    fun dismissPendingRecipe() {
        pendingRecipe = null
    }

    fun recipeDirty(): Boolean =
        appliedRecipeBaseline?.let { baseline -> workspace.recipeSnapshot() != baseline } ?: false

    fun clearAppliedRecipe() {
        appliedRecipeId = null
        appliedRecipeBaseline = null
    }

    fun inheritRecipeTrackingFrom(previous: ExploreViewModel) {
        appliedRecipeId = previous.appliedRecipeId
        appliedRecipeBaseline = previous.appliedRecipeBaseline
    }

    fun toggleRowPath(pathKey: String) {
        updateConfig { it.copy(collapsedRowPaths = it.collapsedRowPaths.toggle(pathKey)) }
    }

    fun toggleColumnPath(pathKey: String) {
        updateConfig { it.copy(collapsedColumnPaths = it.collapsedColumnPaths.toggle(pathKey)) }
    }

    fun toggleWorksheetGroup(pathKey: String) {
        updateWorksheet { current ->
            current.copy(collapsedGroupPaths = current.collapsedGroupPaths.toggle(pathKey))
        }
    }

    fun memberOptions(column: String): List<MemberOption> {
        return memberOptionsCache.getOrPut(column) {
            val index = session.sample.columns.indexOfFirst { it.name == column }
            if (index < 0) return@getOrPut emptyList()
            val cells = linkedMapOf<String, Pair<ResultCell?, Int>>()
            session.sample.rows.forEach { row ->
                val cell = row.getOrNull(index)
                val key = pivotCellKey(cell)
                val current = cells[key]
                cells[key] = (current?.first ?: cell) to ((current?.second ?: 0) + 1)
            }
            cells
                .map { (key, value) -> MemberOption(key, memberLabel(value.first), value.second) }
                .sortedBy { it.label }
        }
    }

    private fun refreshMode(mode: ExploreMode, debounceMs: Long = PREVIEW_DEBOUNCE_MS) {
        dirtyModes += mode
        if (workspace.activeMode != mode) return
        val task = previewTasks.getValue(mode)
        val scope = computationScope
        if (scope == null) task.computeNow() else task.schedule(scope, debounceMs)
    }

    private fun settle(mode: ExploreMode) {
        dirtyModes -= mode
        loadingModes = loadingModes - mode
        previewErrors = previewErrors - mode
    }

    private fun failMode(mode: ExploreMode, message: String) {
        loadingModes = loadingModes - mode
        previewErrors = previewErrors + (mode to message)
    }

    fun close() {
        previewTasks.values.forEach { it.cancel() }
    }

    fun updateMemberFilter(filterId: String, includedKeys: Set<String>) {
        updateConfig { current ->
            current.copy(
                filters =
                    current.filters.map { filter ->
                        if (filter is PivotFilter.Members && filter.id == filterId) {
                            filter.copy(includedKeys = includedKeys)
                        } else {
                            filter
                        }
                    },
            )
        }
    }

    fun sourceRowsFor(rowPath: String, columnPath: String, measureAlias: String): QueryResult {
        val indexes =
            preview.layout.cellLineage[pivotCellLineageKey(rowPath, columnPath, measureAlias)]
                .orEmpty()
        val rows = indexes.mapNotNull(session.sample.rows::getOrNull)
        return QueryResult(
            columns = session.sample.columns,
            rows = rows,
            rowCount = rows.size,
            truncated = session.sample.truncated,
            warnings = emptyList(),
        )
    }

    fun sourceRowsForVisualizationMark(markId: String): QueryResult {
        val indexes =
            visualizationPreview.marks.firstOrNull { it.id == markId }?.sourceRowIndices.orEmpty()
        val rows = indexes.mapNotNull(session.sample.rows::getOrNull)
        return QueryResult(
            columns = session.sample.columns,
            rows = rows,
            rowCount = rows.size,
            truncated = session.sample.truncated,
            warnings = emptyList(),
        )
    }

    // A null spec means the origin screen has nothing runnable right now, which matches no executed
    // query.
    fun staleness(
        currentSpec: QuerySpec?,
        currentConnectionId: String? = session.connectionId,
        latestSampleRunId: Long? = null,
    ): SampleStaleness =
        when {
            currentConnectionId != session.connectionId -> SampleStaleness.ConnectionChanged
            currentSpec == null || exploreSpecHash(currentSpec) != session.baseSpecHash ->
                SampleStaleness.SpecChanged
            sampleRunId != null && latestSampleRunId != null && latestSampleRunId != sampleRunId ->
                SampleStaleness.NewerSample
            else -> SampleStaleness.Fresh
        }

    fun savePreviewCsv(path: Path) {
        val formattedRows = preview.layout.formattedRows
        val result =
            if (formattedRows.size == preview.result.rows.size) {
                preview.result.copy(rows = formattedRows.map { row -> row.map(ResultCell::text) })
            } else {
                preview.result
            }
        saveResultCsv(result, path)
    }

    fun saveWorksheetCsv(path: Path) {
        val projection = projectWorksheetTable(worksheetPreview, worksheetConfig.columnLayout)
        if (projection.columns.isEmpty()) {
            exportMessage = null
            exportError = "Show at least one worksheet column before exporting."
            return
        }
        val rows =
            projection.rows.map { row ->
                buildList {
                    if (projection.hasRowLabels) {
                        add(row.rowLabel?.let(ResultCell::text) ?: ResultCell.Null)
                    }
                    row.cells.forEachIndexed { index, cell ->
                        add(
                            cell.error?.let { ResultCell.text("Error: $it") }
                                ?: formatWorksheetCellNumber(
                                        cell.value,
                                        projection.columns.getOrNull(index)?.numberFormat,
                                    )
                                    ?.let(ResultCell::text)
                                ?: cell.value,
                        )
                    }
                }
            }
        saveResultCsv(
            QueryResult(
                columns =
                    buildList {
                        if (projection.hasRowLabels) {
                            add(com.safedb.model.ResultColumn("Group", "text"))
                        }
                        projection.columns.mapTo(this) {
                            com.safedb.model.ResultColumn(it.label, it.dataType)
                        }
                    },
                rows = rows,
                rowCount = rows.size,
                truncated = session.sample.truncated,
                warnings = worksheetPreview.warnings,
            ),
            path,
        )
    }

    fun savePreviewHtml(path: Path) {
        executeExport("Exported HTML report") {
            Files.newOutputStream(path).use { output ->
                writePivotReportHtml(session, preview, output)
            }
        }
    }

    fun saveWorksheetHtml(path: Path) {
        val projection = projectWorksheetTable(worksheetPreview, worksheetConfig.columnLayout)
        if (projection.columns.isEmpty()) {
            exportMessage = null
            exportError = "Show at least one worksheet column before exporting."
            return
        }
        executeExport("Exported HTML report") {
            Files.newOutputStream(path).use { output ->
                writeWorksheetReportHtml(session, projection, worksheetPreview.warnings, output)
            }
        }
    }

    fun saveVisualizationHtml(path: Path) {
        if (visualizationPreview.exportResult == null) {
            exportMessage = null
            exportError = "Complete the chart before exporting."
            return
        }
        executeExport("Exported HTML report") {
            Files.newOutputStream(path).use { output ->
                writeVisualizationReportHtml(
                    session,
                    visualizationPreview,
                    visualizationConfig,
                    output,
                )
            }
        }
    }

    fun saveVisualizationCsv(path: Path) {
        val result = visualizationPreview.exportResult
        if (result == null) {
            exportMessage = null
            exportError = "Complete the chart before exporting."
            return
        }
        saveResultCsv(result, path)
    }

    fun saveVisualizationPng(
        path: Path,
        isDark: Boolean,
        palette: ThemePalette = ThemePalette.DEFAULT,
    ) {
        executeExport("Exported chart PNG") {
            writeVisualizationPng(
                preview = visualizationPreview,
                config = visualizationConfig,
                sampleRowCount = session.sample.rowCount,
                sampleTruncated = session.sample.truncated,
                isDark = isDark,
                palette = palette,
                path = path,
            )
        }
    }

    fun saveDrillResultCsv(result: QueryResult, path: Path) {
        val labels = displayColumnLabels(result.columns, session.baseSpec.tables)
        val labeled =
            result.copy(
                columns =
                    result.columns.map { column ->
                        column.copy(name = labels[column.name] ?: column.name)
                    },
            )
        saveResultCsv(labeled, path)
    }

    private fun saveResultCsv(result: QueryResult, path: Path) {
        executeExport("Exported ${result.rowCount} row${if (result.rowCount == 1) "" else "s"}") {
            Files.newOutputStream(path).use { output -> writeQueryResultCsv(result, output) }
        }
    }

    private fun executeExport(successMessage: String, block: () -> Unit) {
        if (exporting) return
        exporting = true
        exportError = null
        exportMessage = null
        val scope = computationScope
        if (scope == null) {
            completeExport(runCatching(block), successMessage)
            return
        }
        scope.launch {
            try {
                val outcome = withContext(ioDispatcher) { runCatching(block) }
                completeExport(outcome, successMessage)
            } finally {
                exporting = false
            }
        }
    }

    private fun completeExport(outcome: Result<Unit>, successMessage: String) {
        exporting = false
        outcome.fold(
            onSuccess = {
                exportError = null
                exportMessage = successMessage
            },
            onFailure = {
                exportMessage = null
                exportError = it.message ?: it.toString()
            },
        )
    }

    fun clearExportMessages() {
        exportError = null
        exportMessage = null
    }

    private inner class PreviewTask<T>(
        private val mode: ExploreMode,
        private val compute: () -> T,
        private val publish: (T) -> Unit,
    ) {
        private var generation = 0
        private var job: Job? = null

        fun computeNow() {
            publish(compute())
            settle(mode)
        }

        fun schedule(scope: CoroutineScope, debounceMs: Long = PREVIEW_DEBOUNCE_MS) {
            val scheduledGeneration = ++generation
            job?.cancel()
            loadingModes = loadingModes + mode
            previewErrors = previewErrors - mode
            job = scope.launch {
                if (debounceMs > 0L) delay(debounceMs.milliseconds)
                val outcome = runCatching { withContext(computeDispatcher) { compute() } }
                // A newer schedule superseded this one, so its result is stale.
                if (scheduledGeneration != generation) return@launch
                outcome
                    .onSuccess { result ->
                        publish(result)
                        settle(mode)
                    }
                    .onFailure { error -> failMode(mode, error.message ?: error.toString()) }
            }
        }

        fun cancel() {
            generation++
            job?.cancel()
        }
    }
}

data class MemberOption(val key: String, val label: String, val count: Int)

private fun Set<String>.toggle(value: String): Set<String> =
    if (value in this) this - value else this + value

private fun ExploreWorkspaceState.recipeSnapshot(): ExploreWorkspaceState =
    copy(pivot = pivot.withoutTransientState(), worksheet = worksheet.withoutTransientState())

private fun memberLabel(cell: ResultCell?): String =
    when (cell) {
        null,
        is ResultCell.Null -> "(blank)"
        is ResultCell.BoolCell -> cell.value.toString()
        is ResultCell.IntegerCell -> cell.value.toString()
        is ResultCell.FloatCell -> cell.value.toString()
        is ResultCell.TextCell -> cell.value.text
        is ResultCell.BinaryCell -> cell.value.base64
    }

private fun emptyExplorePreview(): ExplorePreviewResult =
    ExplorePreviewResult(
        result =
            QueryResult(
                columns = emptyList(),
                rows = emptyList(),
                rowCount = 0,
                truncated = false,
                warnings = emptyList(),
            ),
        warnings = emptyList(),
        layout =
            ExplorePivotLayout(
                rowDimensions = emptyList(),
                columnDimension = null,
                measures = emptyList(),
                columnGroups = emptyList(),
                hasGrandTotalRow = false,
            ),
    )

private fun emptyWorksheetPreview(): WorksheetPreview =
    WorksheetPreview(columns = emptyList(), rows = emptyList())

private fun emptyVisualizationPreview(): VisualizationPreview = VisualizationPreview()

private const val PREVIEW_DEBOUNCE_MS = 75L

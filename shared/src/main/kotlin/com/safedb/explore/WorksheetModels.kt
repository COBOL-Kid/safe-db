package com.safedb.explore

import com.safedb.model.QueryResult
import com.safedb.model.QuerySpec
import com.safedb.model.ResultCell
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val WORKSHEET_SCHEMA_VERSION = 1
const val EXPLORE_RECIPE_SCHEMA_VERSION = 1

@Serializable
enum class ExploreMode {
    Pivot,
    Visualization,
    Worksheet,
}

@Serializable
data class WorksheetConfig(
    val schemaVersion: Int = WORKSHEET_SCHEMA_VERSION,
    val groups: List<WorksheetGroup> = emptyList(),
    val sorts: List<WorksheetSort> = emptyList(),
    val filters: List<WorksheetFilter> = emptyList(),
    val calculations: List<WorksheetCalculation> = emptyList(),
    val columnLayout: List<WorksheetColumnLayout> = emptyList(),
    val collapsedGroupPaths: Set<String> = emptySet(),
)

@Serializable
data class WorksheetColumnLayout(val ref: WorksheetValueRef, val visible: Boolean = true)

@Serializable
data class WorksheetGroup(
    val id: String,
    val column: String,
    val label: String = displayColumnLabel(column),
    val grouping: PivotGrouping = PivotGrouping.Exact,
)

@Serializable
data class WorksheetSort(val target: WorksheetValueRef, val dir: SortDir = SortDir.Asc)

@Serializable
sealed class WorksheetValueRef {
    @Serializable @SerialName("Column") data class Column(val column: String) : WorksheetValueRef()

    @Serializable
    @SerialName("Calculation")
    data class Calculation(val id: String) : WorksheetValueRef()
}

@Serializable
data class WorksheetFilter(
    val id: String,
    val column: String,
    val label: String = displayColumnLabel(column),
    val op: WorksheetFilterOp = WorksheetFilterOp.Contains,
    val value: String = "",
    val secondValue: String? = null,
    val includedKeys: Set<String> = emptySet(),
)

@Serializable
enum class WorksheetFilterOp {
    Members,
    Equals,
    NotEquals,
    Contains,
    StartsWith,
    EndsWith,
    GreaterThan,
    GreaterThanOrEqual,
    LessThan,
    LessThanOrEqual,
    Between,
    IsNull,
    IsNotNull,
}

@Serializable
sealed class WorksheetCalculation {
    abstract val id: String
    abstract val label: String
    abstract val numberFormat: PivotNumberFormat

    @Serializable
    @SerialName("RowFormula")
    data class RowFormula(
        override val id: String,
        override val label: String,
        val formula: String,
        override val numberFormat: PivotNumberFormat = PivotNumberFormat(),
    ) : WorksheetCalculation()

    @Serializable
    @SerialName("Aggregate")
    data class Aggregate(
        override val id: String,
        override val label: String,
        val fn: WorksheetAggregateFn,
        val sourceColumn: String? = null,
        val groupColumn: String? = null,
        override val numberFormat: PivotNumberFormat = PivotNumberFormat(),
    ) : WorksheetCalculation()

    @Serializable
    @SerialName("GroupFormula")
    data class GroupFormula(
        override val id: String,
        override val label: String,
        val formula: String,
        val groupColumn: String? = null,
        override val numberFormat: PivotNumberFormat = PivotNumberFormat(),
    ) : WorksheetCalculation()

    @Serializable
    @SerialName("Window")
    data class Window(
        override val id: String,
        override val label: String,
        val fn: WorksheetWindowFn,
        val source: WorksheetValueRef,
        val grain: WorksheetGrain = WorksheetGrain.DetailRows,
        val groupColumn: String? = null,
        val restartColumns: List<String> = emptyList(),
        val offset: Int = 1,
        override val numberFormat: PivotNumberFormat = PivotNumberFormat(),
    ) : WorksheetCalculation()
}

@Serializable
enum class WorksheetAggregateFn {
    Count,
    CountDistinct,
    Sum,
    Average,
    Minimum,
    Maximum,
}

@Serializable
enum class WorksheetWindowFn {
    RunningTotal,
    RunningAverage,
    PercentOfTotal,
    PreviousValue,
    DifferenceFromPrevious,
    RankAscending,
    RankDescending,
}

@Serializable
enum class WorksheetGrain {
    DetailRows,
    GroupRows,
}

data class WorksheetPreview(
    val columns: List<WorksheetDisplayColumn>,
    val rows: List<WorksheetDisplayRow>,
    val warnings: List<String> = emptyList(),
    val calculationErrorCount: Int = 0,
)

data class WorksheetDisplayColumn(
    val id: String,
    val label: String,
    val dataType: String,
    val sourceColumn: String? = null,
    val calculationId: String? = null,
    val numberFormat: PivotNumberFormat? = null,
) {
    val valueRef: WorksheetValueRef
        get() =
            sourceColumn?.let(WorksheetValueRef::Column)
                ?: WorksheetValueRef.Calculation(requireNotNull(calculationId))
}

data class ResolvedWorksheetColumn(
    val sourceIndex: Int,
    val column: WorksheetDisplayColumn,
    val visible: Boolean,
)

fun resolveWorksheetColumnLayout(
    columns: List<WorksheetDisplayColumn>,
    layout: List<WorksheetColumnLayout>,
): List<ResolvedWorksheetColumn> {
    val available =
        columns.mapIndexed { index, column -> column.valueRef to (index to column) }.toMap()
    val seen = mutableSetOf<WorksheetValueRef>()
    val resolved = buildList {
        layout.forEach { configured ->
            val (index, column) = available[configured.ref] ?: return@forEach
            if (seen.add(configured.ref)) {
                add(ResolvedWorksheetColumn(index, column, configured.visible))
            }
        }
        columns.forEachIndexed { index, column ->
            if (seen.add(column.valueRef)) {
                add(ResolvedWorksheetColumn(index, column, visible = true))
            }
        }
    }
    return resolved
}

fun List<ResolvedWorksheetColumn>.toWorksheetColumnLayout(): List<WorksheetColumnLayout> =
    map { resolved ->
        WorksheetColumnLayout(resolved.column.valueRef, resolved.visible)
    }

fun moveWorksheetColumn(
    layout: List<WorksheetColumnLayout>,
    fromIndex: Int,
    toIndex: Int,
): List<WorksheetColumnLayout> {
    if (fromIndex !in layout.indices || toIndex !in layout.indices || fromIndex == toIndex)
        return layout
    return layout.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
}

data class WorksheetDisplayRow(
    val kind: WorksheetRowKind,
    val depth: Int,
    val pathKey: String,
    val label: String? = null,
    val expanded: Boolean = true,
    val cells: List<WorksheetCell>,
    val sourceRowIndex: Int? = null,
)

data class WorksheetCell(val value: ResultCell = ResultCell.Null, val error: String? = null)

enum class WorksheetRowKind {
    Detail,
    Group,
    GrandTotal,
}

data class WorksheetTableProjection(
    val resolvedColumns: List<ResolvedWorksheetColumn>,
    val columns: List<WorksheetDisplayColumn>,
    val rows: List<WorksheetProjectedRow>,
    val hasRowLabels: Boolean,
)

data class WorksheetProjectedRow(
    val kind: WorksheetRowKind,
    val depth: Int,
    val pathKey: String,
    val rowLabel: String?,
    val expanded: Boolean,
    val cells: List<WorksheetCell>,
    val sourceRowIndex: Int?,
)

fun projectWorksheetTable(
    preview: WorksheetPreview,
    layout: List<WorksheetColumnLayout>,
): WorksheetTableProjection {
    val resolvedColumns = resolveWorksheetColumnLayout(preview.columns, layout)
    val visibleColumns = resolvedColumns.filter { it.visible }
    val rows =
        preview.rows.map { row ->
            WorksheetProjectedRow(
                kind = row.kind,
                depth = row.depth,
                pathKey = row.pathKey,
                rowLabel =
                    when (row.kind) {
                        WorksheetRowKind.Detail -> null
                        WorksheetRowKind.Group -> row.label
                        WorksheetRowKind.GrandTotal -> row.label ?: "Grand total"
                    },
                expanded = row.expanded,
                cells = visibleColumns.map { resolved -> row.cells[resolved.sourceIndex] },
                sourceRowIndex = row.sourceRowIndex,
            )
        }
    return WorksheetTableProjection(
        resolvedColumns = resolvedColumns,
        columns = visibleColumns.map { it.column },
        rows = rows,
        hasRowLabels = rows.any { it.kind != WorksheetRowKind.Detail },
    )
}

@Serializable
data class ExploreWorkspaceState(
    val activeMode: ExploreMode = ExploreMode.Pivot,
    val pivot: ExploreConfig,
    val worksheet: WorksheetConfig = WorksheetConfig(),
    val visualization: VisualizationConfig = VisualizationConfig(),
)

@Serializable
data class RecipeField(
    val column: String,
    val label: String,
    val dataType: String,
    val sourceTable: String? = null,
)

@Serializable
data class ExploreRecipe(
    val schemaVersion: Int = EXPLORE_RECIPE_SCHEMA_VERSION,
    val id: String,
    val name: String,
    val description: String = "",
    val createdAt: String,
    val updatedAt: String,
    val defaultMode: ExploreMode,
    val pivot: ExploreConfig? = null,
    val worksheet: WorksheetConfig? = null,
    val visualization: VisualizationConfig? = null,
    val requiredFields: List<RecipeField> = emptyList(),
    val querySpec: QuerySpec? = null,
) {
    val includedModes: Set<ExploreMode>
        get() = buildSet {
            if (pivot != null) add(ExploreMode.Pivot)
            if (worksheet != null) add(ExploreMode.Worksheet)
            if (visualization != null) add(ExploreMode.Visualization)
        }

    fun validate(): ExploreRecipe {
        require(schemaVersion == EXPLORE_RECIPE_SCHEMA_VERSION) {
            "Unsupported recipe version $schemaVersion"
        }
        require(name.isNotBlank()) { "Recipe name is required" }
        require(includedModes.isNotEmpty()) { "Recipe must include at least one Explore mode" }
        require(defaultMode in includedModes) { "Recipe default mode must be included" }
        pivot?.validate()
        visualization?.validate()
        return this
    }
}

data class RecipeFieldMapping(val resolved: Map<String, String>, val unresolved: List<RecipeField>)

fun ExploreConfig.withoutTransientState(): ExploreConfig =
    copy(collapsedRowPaths = emptySet(), collapsedColumnPaths = emptySet())

fun WorksheetConfig.withoutTransientState(): WorksheetConfig =
    copy(collapsedGroupPaths = emptySet())

fun removeWorksheetCalculation(
    config: WorksheetConfig,
    calculation: WorksheetCalculation,
): WorksheetConfig {
    val removedRef = WorksheetValueRef.Calculation(calculation.id)
    return config.copy(
        calculations = config.calculations - calculation,
        sorts = config.sorts.filterNot { it.target == removedRef },
        columnLayout = config.columnLayout.filterNot { it.ref == removedRef },
    )
}

fun recipeFields(
    sample: QueryResult,
    spec: QuerySpec,
    pivot: ExploreConfig?,
    worksheet: WorksheetConfig?,
    visualization: VisualizationConfig? = null,
): List<RecipeField> {
    val referenced = recipeColumnReferences(pivot, worksheet, visualization)
    val labelTables = caseAlignedLabelTables(sample.columns, spec.tables)
    val labels = displayColumnLabels(sample.columns, labelTables)
    val uniqueSampleLabels = uniqueSampleDisplayLabels(sample.columns, labels, labelTables)
    return sample.columns
        .filter { it.name in referenced || uniqueSampleLabels[it.name] in referenced }
        .map { column ->
            RecipeField(
                column = column.name,
                label = labels[column.name] ?: displayColumnLabel(column.name),
                dataType = column.dataType,
                sourceTable = resolveColumnSourceTable(column.name, spec.tables),
            )
        }
}

fun formulaReferences(formula: String): Set<String> =
    Regex("\\[([^]]+)]")
        .findAll(formula)
        .map { it.groupValues[1].trim() }
        .filter { it.isNotEmpty() }
        .toSet()

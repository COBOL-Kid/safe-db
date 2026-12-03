package com.safedb.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.safedb.explore.DateGroupUnit
import com.safedb.explore.NumberFormatKind
import com.safedb.explore.PivotGrouping
import com.safedb.explore.PivotNumberFormat
import com.safedb.explore.SortDir
import com.safedb.explore.WorksheetAggregateFn
import com.safedb.explore.WorksheetCalculation
import com.safedb.explore.WorksheetConfig
import com.safedb.explore.WorksheetFilterOp
import com.safedb.explore.WorksheetGrain
import com.safedb.explore.WorksheetSort
import com.safedb.explore.WorksheetValueRef
import com.safedb.explore.WorksheetWindowFn
import com.safedb.explore.displayColumnLabel
import com.safedb.explore.displayColumnLabels
import com.safedb.explore.evaluatePivotFormula
import com.safedb.explore.formatWorksheetCellNumber
import com.safedb.explore.formulaReferences
import com.safedb.explore.precedingWorksheetCalculations
import com.safedb.explore.worksheetFormulaTokens
import com.safedb.explore.worksheetFormulaValues
import com.safedb.model.QueryResult
import com.safedb.model.ResultCell
import com.safedb.model.ResultColumn
import com.safedb.model.TableRef
import com.safedb.model.classifyColumn
import com.safedb.model.isNumeric
import com.safedb.model.isTemporal
import com.safedb.ui.components.PrimaryButton
import com.safedb.ui.components.SecondaryButton
import com.safedb.ui.components.SelectablePill
import java.math.BigDecimal
import java.util.UUID

@Composable
internal fun WorksheetCalculationEditor(
    sample: QueryResult,
    config: WorksheetConfig,
    existing: WorksheetCalculation?,
    onSave: (WorksheetCalculation, WorksheetSort?) -> Unit,
    onCancel: () -> Unit,
    tables: List<TableRef> = emptyList(),
) {
    var kind by remember { mutableStateOf(calculationKind(existing)) }
    var label by remember { mutableStateOf(existing?.label.orEmpty()) }
    var formula by remember {
        mutableStateOf(
            (existing as? WorksheetCalculation.RowFormula)?.formula
                ?: (existing as? WorksheetCalculation.GroupFormula)?.formula.orEmpty(),
        )
    }
    var aggregateFn by remember {
        mutableStateOf(
            (existing as? WorksheetCalculation.Aggregate)?.fn ?: WorksheetAggregateFn.Sum,
        )
    }
    var windowFn by remember {
        mutableStateOf(
            (existing as? WorksheetCalculation.Window)?.fn ?: WorksheetWindowFn.RunningTotal,
        )
    }
    val firstNumeric = sample.columns.firstOrNull { isNumericType(it.dataType) }?.name.orEmpty()
    var source by remember { mutableStateOf(initialCalculationSource(existing, firstNumeric)) }
    var groupColumn by remember {
        mutableStateOf(
            initialCalculationGroupColumn(existing, config.groups.map { it.column }),
        )
    }
    var grain by remember {
        mutableStateOf(
            (existing as? WorksheetCalculation.Window)?.grain ?: WorksheetGrain.DetailRows,
        )
    }
    var offset by remember {
        mutableStateOf(((existing as? WorksheetCalculation.Window)?.offset ?: 1).toString())
    }
    var formatKind by remember {
        mutableStateOf(existing?.numberFormat?.kind ?: NumberFormatKind.Auto)
    }
    val id =
        remember(existing?.id) { existing?.id ?: "calc_${UUID.randomUUID().toString().take(8)}" }
    val columnLabels =
        remember(sample.columns, tables) { displayColumnLabels(sample.columns, tables) }
    fun columnLabel(raw: String): String = columnLabels[raw] ?: displayColumnLabel(raw, tables)
    val numericColumns = sample.columns.filter { isNumericType(it.dataType) }
    val sourceOptions =
        when (kind) {
            CalculationKind.Aggregate ->
                if (aggregateFn == WorksheetAggregateFn.Count) {
                    listOf("") + numericColumns.map { it.name }
                } else {
                    numericColumns.map { it.name }
                }
            CalculationKind.Window ->
                ((if (grain == WorksheetGrain.DetailRows) numericColumns.map { it.name }
                    else emptyList()) +
                        windowSourceCalculationOptions(config.calculations, id, grain))
                    .distinct()
            CalculationKind.RowFormula,
            CalculationKind.GroupFormula -> emptyList()
        }
    val groupColumns = config.groups.map { it.column }
    val reconciledSelection =
        reconcileWorksheetCalculationEditorSelection(
            WorksheetCalculationEditorSelection(source, groupColumn, grain),
            sourceOptions =
                sourceOptions.takeUnless {
                    kind in setOf(CalculationKind.RowFormula, CalculationKind.GroupFormula)
                },
            groupColumns = groupColumns,
        )
    LaunchedEffect(sourceOptions, groupColumns) {
        source = reconciledSelection.source
        groupColumn = reconciledSelection.groupColumn
        grain = reconciledSelection.grain
    }
    val isFormulaKind = kind == CalculationKind.RowFormula || kind == CalculationKind.GroupFormula
    val (formulaColumns, priorFormulaCalcs) =
        if (isFormulaKind) {
            val precedingCalculations =
                precedingWorksheetCalculations(config.calculations, existing?.id)
            if (kind == CalculationKind.GroupFormula) {
                emptyList<ResultColumn>() to
                    precedingCalculations.filter {
                        it is WorksheetCalculation.Aggregate ||
                            it is WorksheetCalculation.GroupFormula
                    }
            } else {
                sample.columns to
                    precedingCalculations.filterIsInstance<WorksheetCalculation.RowFormula>()
            }
        } else {
            emptyList<ResultColumn>() to emptyList()
        }
    val formulaTokens =
        if (isFormulaKind) worksheetFormulaTokens(formulaColumns, priorFormulaCalcs, tables)
        else emptyList()
    val formulaValidation =
        if (isFormulaKind && formula.isNotBlank()) {
            val formulaValidationMap =
                worksheetFormulaValues(
                    sampleColumns = formulaColumns,
                    sourceValue = { BigDecimal.ONE },
                    priorCalculations = priorFormulaCalcs,
                    calculationValue = { BigDecimal.ONE },
                    tables = tables,
                )
            evaluatePivotFormula(
                    formula,
                    formulaValidationMap,
                    referenceLabel = "field",
                )
                .error
        } else {
            null
        }
    val orderedWindow =
        windowFn in
            setOf(
                WorksheetWindowFn.RunningTotal,
                WorksheetWindowFn.RunningAverage,
                WorksheetWindowFn.PreviousValue,
                WorksheetWindowFn.DifferenceFromPrevious,
            )
    val enabled =
        label.isNotBlank() &&
            when (kind) {
                CalculationKind.RowFormula -> formula.isNotBlank() && formulaValidation == null
                CalculationKind.GroupFormula ->
                    formula.isNotBlank() &&
                        formulaValidation == null &&
                        groupColumn == reconciledSelection.groupColumn
                CalculationKind.Aggregate ->
                    source == reconciledSelection.source &&
                        source in sourceOptions &&
                        groupColumn == reconciledSelection.groupColumn
                CalculationKind.Window ->
                    source == reconciledSelection.source &&
                        source in sourceOptions &&
                        groupColumn == reconciledSelection.groupColumn &&
                        grain == reconciledSelection.grain
            }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.Start),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            calculationTabOrder.forEach { choice ->
                SelectablePill(label = choice.tabLabel, selected = kind == choice) { kind = choice }
            }
        }
        Text(
            if (existing == null) "New calculation" else "Editing ${existing.label}",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
        CompactWorksheetInput(
            value = label,
            onValueChange = { label = it },
            placeholder = "Name",
            modifier = Modifier.fillMaxWidth(),
        )
        when (kind) {
            CalculationKind.RowFormula,
            CalculationKind.GroupFormula -> {
                CompactWorksheetInput(
                    value = formula,
                    onValueChange = { formula = it },
                    placeholder = "Formula · [amount] - [discount]",
                    supportingText =
                        formulaValidation
                            ?: "Use field tokens, numbers, parentheses, and +, -, *, /.",
                    isError = formulaValidation != null,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Insert field or calculation",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.Start),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    formulaTokens.forEach { (token, display) ->
                        SelectablePill(display, false) {
                            formula += if (formula.isBlank()) "[$token]" else " [$token]"
                        }
                    }
                }
            }
            CalculationKind.Aggregate -> {
                SelectRow(
                    "Summary",
                    WorksheetAggregateFn.entries,
                    aggregateFn,
                    { it.name.toDisplayWords() },
                ) {
                    aggregateFn = it
                }
                SelectRow(
                    "Value",
                    sourceOptions,
                    source,
                    { if (it.isBlank()) "Rows" else columnLabel(it) },
                ) {
                    source = it
                }
            }
            CalculationKind.Window -> {
                SelectRow(
                    "Quick calculation",
                    WorksheetWindowFn.entries,
                    windowFn,
                    { it.name.toDisplayWords() },
                ) {
                    windowFn = it
                }
                SelectRow(
                    "Value",
                    sourceOptions,
                    source,
                    { token ->
                        config.calculations.firstOrNull { it.id == token }?.label
                            ?: columnLabel(token)
                    },
                ) {
                    source = it
                }
                if (config.groups.isNotEmpty()) {
                    SelectRow(
                        "Calculate over",
                        WorksheetGrain.entries,
                        grain,
                        { if (it == WorksheetGrain.DetailRows) "Detail rows" else "Group rows" },
                    ) {
                        grain = it
                    }
                }
                if (
                    windowFn in
                        setOf(
                            WorksheetWindowFn.PreviousValue,
                            WorksheetWindowFn.DifferenceFromPrevious,
                        )
                )
                    CompactWorksheetInput(
                        value = offset,
                        onValueChange = { offset = it },
                        placeholder = "Offset",
                        modifier = Modifier.width(120.dp),
                    )
                if (orderedWindow && config.sorts.isEmpty())
                    Text(
                        "The worksheet will be sorted by the selected value in ascending order.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
            }
        }
        if (kind != CalculationKind.RowFormula && config.groups.isNotEmpty()) {
            SelectRow(
                "Group level",
                listOf("") + config.groups.map { it.column },
                groupColumn,
                { if (it.isBlank()) "All / grand total" else columnLabel(it) },
            ) {
                groupColumn = it
            }
        }
        SelectRow("Format", NumberFormatKind.entries, formatKind, { it.name.toDisplayWords() }) {
            formatKind = it
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.Start),
        ) {
            SecondaryButton(onClick = onCancel) { Text("Cancel") }
            PrimaryButton(
                onClick = {
                    val preservedNumberFormat =
                        (existing?.numberFormat ?: PivotNumberFormat()).copy(kind = formatKind)
                    val calculation =
                        when (kind) {
                            CalculationKind.RowFormula ->
                                WorksheetCalculation.RowFormula(
                                    id,
                                    label.trim(),
                                    formula.trim(),
                                    numberFormat = preservedNumberFormat,
                                )
                            CalculationKind.GroupFormula ->
                                WorksheetCalculation.GroupFormula(
                                    id,
                                    label.trim(),
                                    formula.trim(),
                                    groupColumn.ifBlank { null },
                                    preservedNumberFormat,
                                )
                            CalculationKind.Aggregate ->
                                WorksheetCalculation.Aggregate(
                                    id,
                                    label.trim(),
                                    aggregateFn,
                                    source.takeUnless {
                                        aggregateFn == WorksheetAggregateFn.Count && it.isBlank()
                                    },
                                    groupColumn.ifBlank { null },
                                    preservedNumberFormat,
                                )
                            CalculationKind.Window ->
                                WorksheetCalculation.Window(
                                    id = id,
                                    label = label.trim(),
                                    fn = windowFn,
                                    source =
                                        config.calculations
                                            .firstOrNull { it.id == source }
                                            ?.let { WorksheetValueRef.Calculation(it.id) }
                                            ?: WorksheetValueRef.Column(source),
                                    grain = grain,
                                    groupColumn = groupColumn.ifBlank { null },
                                    restartColumns =
                                        windowRestartColumns(groupColumns, groupColumn, grain),
                                    offset = offset.toIntOrNull()?.coerceAtLeast(1) ?: 1,
                                    numberFormat = preservedNumberFormat,
                                )
                        }
                    val requiredSort =
                        if (
                            kind == CalculationKind.Window &&
                                orderedWindow &&
                                config.sorts.isEmpty()
                        ) {
                            WorksheetSort(
                                (calculation as WorksheetCalculation.Window).source,
                                SortDir.Asc,
                            )
                        } else null
                    onSave(calculation, requiredSort)
                },
                enabled = enabled,
            ) {
                Text(if (existing == null) "Add" else "Apply")
            }
        }
    }
}

internal data class WorksheetCalculationEditorSelection(
    val source: String,
    val groupColumn: String,
    val grain: WorksheetGrain,
)

internal fun reconcileWorksheetCalculationEditorSelection(
    selection: WorksheetCalculationEditorSelection,
    sourceOptions: List<String>?,
    groupColumns: List<String>,
): WorksheetCalculationEditorSelection =
    selection.copy(
        source =
            sourceOptions?.let { selection.source.takeIf { source -> source in it }.orEmpty() }
                ?: selection.source,
        groupColumn = selection.groupColumn.takeIf { it in groupColumns }.orEmpty(),
        grain = if (groupColumns.isEmpty()) WorksheetGrain.DetailRows else selection.grain,
    )

internal enum class CalculationKind(val tabLabel: String) {
    RowFormula("Row"),
    Aggregate("Summary"),
    GroupFormula("Group"),
    Window("Quick"),
}

private val calculationTabOrder =
    listOf(
        CalculationKind.Window,
        CalculationKind.RowFormula,
        CalculationKind.Aggregate,
        CalculationKind.GroupFormula,
    )

internal fun calculationKind(calculation: WorksheetCalculation?): CalculationKind =
    when (calculation) {
        is WorksheetCalculation.RowFormula -> CalculationKind.RowFormula
        is WorksheetCalculation.Aggregate -> CalculationKind.Aggregate
        is WorksheetCalculation.GroupFormula -> CalculationKind.GroupFormula
        is WorksheetCalculation.Window -> CalculationKind.Window
        null -> CalculationKind.Window
    }

internal fun sourceColumn(calculation: WorksheetCalculation?): String? =
    when (calculation) {
        is WorksheetCalculation.Aggregate -> calculation.sourceColumn
        is WorksheetCalculation.Window ->
            when (val source = calculation.source) {
                is WorksheetValueRef.Column -> source.column
                is WorksheetValueRef.Calculation -> source.id
            }
        else -> null
    }

internal fun groupColumn(calculation: WorksheetCalculation?): String? =
    when (calculation) {
        is WorksheetCalculation.Aggregate -> calculation.groupColumn
        is WorksheetCalculation.GroupFormula -> calculation.groupColumn
        is WorksheetCalculation.Window -> calculation.groupColumn
        else -> null
    }

internal fun cycleSort(sorts: List<WorksheetSort>, target: WorksheetValueRef): List<WorksheetSort> {
    val existing = sorts.firstOrNull { it.target == target }
    return when (existing?.dir) {
        null -> sorts + WorksheetSort(target, SortDir.Asc)
        SortDir.Asc -> sorts.map { if (it.target == target) it.copy(dir = SortDir.Desc) else it }
        SortDir.Desc -> sorts.filterNot { it.target == target }
    }
}

internal fun calculationSummary(
    calculation: WorksheetCalculation,
    columnLabels: Map<String, String> = emptyMap(),
    tables: List<TableRef> = emptyList(),
): String =
    when (calculation) {
        is WorksheetCalculation.RowFormula -> calculation.formula
        is WorksheetCalculation.Aggregate -> {
            val source =
                calculation.sourceColumn?.let { columnLabels[it] ?: displayColumnLabel(it, tables) }
                    ?: "rows"
            "${calculation.fn.name.toDisplayWords()} · $source"
        }
        is WorksheetCalculation.GroupFormula -> calculation.formula
        is WorksheetCalculation.Window ->
            "${calculation.fn.name.toDisplayWords()} · ${calculation.grain.name.toDisplayWords()}"
    }

internal fun filterOps(type: String): List<WorksheetFilterOp> =
    when {
        isNumericType(type) || isTemporalType(type) ->
            listOf(
                WorksheetFilterOp.Members,
                WorksheetFilterOp.Equals,
                WorksheetFilterOp.NotEquals,
                WorksheetFilterOp.GreaterThan,
                WorksheetFilterOp.GreaterThanOrEqual,
                WorksheetFilterOp.LessThan,
                WorksheetFilterOp.LessThanOrEqual,
                WorksheetFilterOp.Between,
                WorksheetFilterOp.IsNull,
                WorksheetFilterOp.IsNotNull,
            )
        else ->
            listOf(
                WorksheetFilterOp.Members,
                WorksheetFilterOp.Contains,
                WorksheetFilterOp.Equals,
                WorksheetFilterOp.NotEquals,
                WorksheetFilterOp.StartsWith,
                WorksheetFilterOp.EndsWith,
                WorksheetFilterOp.IsNull,
                WorksheetFilterOp.IsNotNull,
            )
    }

internal fun defaultFilterOp(type: String): WorksheetFilterOp =
    if (isNumericType(type) || isTemporalType(type)) WorksheetFilterOp.Equals
    else WorksheetFilterOp.Contains

internal fun isNumericType(type: String): Boolean = classifyColumn(type).isNumeric()

internal fun isTemporalType(type: String): Boolean = classifyColumn(type).isTemporal()

internal fun groupingLabel(grouping: PivotGrouping): String =
    when (grouping) {
        PivotGrouping.Exact -> "Exact values"
        is PivotGrouping.Date -> dateUnitLabel(grouping.unit)
        is PivotGrouping.NumberBin -> "Number bins"
    }

internal fun dateUnitLabel(unit: DateGroupUnit): String =
    when (unit) {
        DateGroupUnit.Year -> "Year"
        DateGroupUnit.Quarter -> "Quarter"
        DateGroupUnit.Month -> "Month"
        DateGroupUnit.IsoWeek -> "ISO week"
        DateGroupUnit.Day -> "Day"
    }

internal fun sameGroupingKind(left: PivotGrouping, right: PivotGrouping): Boolean =
    when (left) {
        is PivotGrouping.Date if right is PivotGrouping.Date -> left.unit == right.unit
        is PivotGrouping.NumberBin if right is PivotGrouping.NumberBin -> true
        else -> left == right
    }

internal fun String.toDisplayWords(): String =
    replace(Regex("([a-z])([A-Z])"), "$1 $2").lowercase().replaceFirstChar(Char::uppercase)

internal fun initialCalculationSource(
    existing: WorksheetCalculation?,
    firstNumericColumn: String,
): String =
    when (existing) {
        null,
        is WorksheetCalculation.RowFormula,
        is WorksheetCalculation.GroupFormula -> firstNumericColumn
        is WorksheetCalculation.Aggregate -> existing.sourceColumn.orEmpty()
        is WorksheetCalculation.Window -> sourceColumn(existing).orEmpty()
    }

internal fun initialCalculationGroupColumn(
    existing: WorksheetCalculation?,
    groupColumns: List<String>,
): String =
    if (existing == null) groupColumns.lastOrNull().orEmpty() else groupColumn(existing).orEmpty()

internal fun windowRestartColumns(
    groupColumns: List<String>,
    groupColumn: String,
    grain: WorksheetGrain,
): List<String> {
    if (groupColumn.isBlank()) return emptyList()
    val index = groupColumns.indexOf(groupColumn)
    if (index < 0) return emptyList()
    return when (grain) {
        WorksheetGrain.GroupRows -> groupColumns.take(index)
        WorksheetGrain.DetailRows -> groupColumns.take(index + 1)
    }
}

internal fun windowSourceCalculationOptions(
    calculations: List<WorksheetCalculation>,
    editingId: String,
    grain: WorksheetGrain? = null,
): List<String> {
    val dependents = mutableSetOf(editingId)
    val rowCalcs = calculations.filterIsInstance<WorksheetCalculation.RowFormula>()
    val groupCalcs = calculations.filter {
        it is WorksheetCalculation.Aggregate || it is WorksheetCalculation.GroupFormula
    }
    fun uniqueIdsByLabel(calcs: List<WorksheetCalculation>): Map<String, String> {
        val counts = calcs.groupingBy { it.label }.eachCount()
        val ids = calcs.mapTo(mutableSetOf()) { it.id }
        return buildMap {
            calcs.forEach { calc ->
                if (counts[calc.label] == 1 && calc.label !in ids) put(calc.label, calc.id)
            }
        }
    }
    val rowIdByLabel = uniqueIdsByLabel(rowCalcs)
    val groupIdByLabel = uniqueIdsByLabel(groupCalcs)
    val depsById = calculations.associate { calc ->
        val deps =
            when (calc) {
                is WorksheetCalculation.Window ->
                    setOfNotNull((calc.source as? WorksheetValueRef.Calculation)?.id)
                is WorksheetCalculation.RowFormula ->
                    formulaReferences(calc.formula).mapNotNullTo(mutableSetOf()) { ref ->
                        rowCalcs.firstOrNull { it.id == ref }?.id ?: rowIdByLabel[ref]
                    }
                is WorksheetCalculation.GroupFormula ->
                    formulaReferences(calc.formula).mapNotNullTo(mutableSetOf()) { ref ->
                        groupCalcs.firstOrNull { it.id == ref }?.id ?: groupIdByLabel[ref]
                    }
                is WorksheetCalculation.Aggregate -> emptySet()
            }
        calc.id to deps
    }
    var changed = true
    while (changed) {
        changed = false
        calculations.forEach { calc ->
            if (calc.id !in dependents && depsById[calc.id].orEmpty().any { it in dependents }) {
                dependents += calc.id
                changed = true
            }
        }
    }
    return calculations
        .filter { calc ->
            calc.id !in dependents && (grain == null || calc.matchesWindowGrain(grain))
        }
        .map { it.id }
}

private fun WorksheetCalculation.matchesWindowGrain(grain: WorksheetGrain): Boolean =
    when (grain) {
        WorksheetGrain.DetailRows ->
            this is WorksheetCalculation.RowFormula ||
                (this is WorksheetCalculation.Window && this.grain == WorksheetGrain.DetailRows)
        WorksheetGrain.GroupRows ->
            this is WorksheetCalculation.Aggregate ||
                this is WorksheetCalculation.GroupFormula ||
                (this is WorksheetCalculation.Window && this.grain == WorksheetGrain.GroupRows)
    }

internal fun formatWorksheetValue(value: ResultCell, format: PivotNumberFormat?): String =
    formatWorksheetCellNumber(value, format) ?: formatCell(value)

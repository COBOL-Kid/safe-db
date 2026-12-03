package com.safedb.explore

import com.safedb.model.ColumnCategory
import com.safedb.model.QueryResult
import com.safedb.model.QuerySpec
import com.safedb.model.ResultColumn
import com.safedb.model.TableRef
import com.safedb.model.classifyColumn

internal fun caseAlignedLabelTables(
    columns: List<ResultColumn>,
    tables: List<TableRef>,
): List<TableRef> = tables.map { table ->
    val prefix = "${table.alias}__"
    if (columns.any { it.name.startsWith(prefix) }) {
        table
    } else {
        val matchedAlias =
            columns
                .firstOrNull {
                    it.name.length > prefix.length && it.name.startsWith(prefix, ignoreCase = true)
                }
                ?.name
                ?.substring(0, table.alias.length)
        if (matchedAlias != null) table.copy(alias = matchedAlias) else table
    }
}

internal fun resolveColumnSourceTable(columnName: String, tables: List<TableRef>): String? {
    val matchedAlias =
        aliasPrefixOf(
            columnName,
            caseAlignedLabelTables(listOf(ResultColumn(columnName, "")), tables),
        )
    if (matchedAlias != null) {
        return tables.firstOrNull { it.alias.equals(matchedAlias, ignoreCase = true) }?.name
    }
    return if ("__" !in columnName) {
        tables.singleOrNull()?.name
    } else {
        val prefix = columnName.substringBefore("__", missingDelimiterValue = "")
        val byPrefix = tables.firstOrNull { it.alias.equals(prefix, ignoreCase = true) }?.name
        byPrefix ?: tables.singleOrNull()?.name
    }
}

fun resolveRecipeFields(
    recipe: ExploreRecipe,
    sample: QueryResult,
    spec: QuerySpec,
    manual: Map<String, String> = emptyMap(),
): RecipeFieldMapping {
    val labelTables = caseAlignedLabelTables(sample.columns, spec.tables)
    val labels = displayColumnLabels(sample.columns, labelTables)
    val candidates =
        sample.columns.map { column ->
            RecipeField(
                column = column.name,
                label = labels[column.name] ?: displayColumnLabel(column.name),
                dataType = column.dataType,
                sourceTable = resolveColumnSourceTable(column.name, spec.tables),
            )
        }
    val resolved = linkedMapOf<String, String>()
    recipe.requiredFields.forEach { required ->
        val manuallySelected = manual[required.column]
        if (
            manuallySelected != null &&
                candidates.any {
                    it.column == manuallySelected && compatibleTypes(required.dataType, it.dataType)
                }
        ) {
            resolved[required.column] = manuallySelected
            return@forEach
        }
        candidates
            .firstOrNull { candidate ->
                candidate.column == required.column &&
                    compatibleTypes(required.dataType, candidate.dataType) &&
                    (required.sourceTable == null ||
                        candidate.sourceTable.equals(required.sourceTable, ignoreCase = true))
            }
            ?.let {
                resolved[required.column] = it.column
                return@forEach
            }
        val matches = candidates.filter { candidate ->
            candidate.label.equals(required.label, ignoreCase = true) &&
                compatibleTypes(required.dataType, candidate.dataType) &&
                (required.sourceTable == null ||
                    candidate.sourceTable.equals(required.sourceTable, ignoreCase = true))
        }
        if (matches.size == 1) resolved[required.column] = matches.single().column
    }
    return RecipeFieldMapping(
        resolved = resolved,
        unresolved = recipe.requiredFields.filter { it.column !in resolved },
    )
}

fun compatibleTypes(left: String, right: String): Boolean =
    dataTypeFamily(left) == dataTypeFamily(right)

// Keep every persisted column-bearing field in this traversal so discovery and remapping agree.
fun ExploreRecipe.mapColumnReferences(transform: (String) -> String): ExploreRecipe =
    copy(
        pivot = pivot?.mapColumnReferences(transform),
        worksheet = worksheet?.mapColumnReferences(transform),
        visualization = visualization?.mapColumnReferences(transform),
        requiredFields =
            requiredFields.map { field -> field.copy(column = transform(field.column)) },
    )

fun remapRecipe(recipe: ExploreRecipe, mapping: Map<String, String>): ExploreRecipe {
    val labelCounts = recipe.requiredFields.groupingBy { it.label }.eachCount()
    val requiredColumns = recipe.requiredFields.mapTo(mutableSetOf()) { it.column }
    val rowFormulaIds =
        recipe.worksheet
            ?.calculations
            ?.filterIsInstance<WorksheetCalculation.RowFormula>()
            ?.mapTo(mutableSetOf()) { it.id }
            .orEmpty()
    val rowFormulaMapping = buildMap {
        recipe.requiredFields.forEach { field ->
            val target = mapping[field.column] ?: return@forEach
            if (
                labelCounts[field.label] == 1 &&
                    field.label !in mapping &&
                    field.label !in rowFormulaIds &&
                    (field.label == field.column || field.label !in requiredColumns)
            ) {
                put(field.label, target)
            }
        }
        putAll(mapping)
    }
    return recipe.copy(
        pivot = recipe.pivot?.mapColumnReferences { column -> mapping[column] ?: column },
        worksheet =
            recipe.worksheet?.mapColumnReferences(
                transform = { column -> mapping[column] ?: column },
                rowFormulaTransform = { ref -> rowFormulaMapping[ref] ?: ref },
            ),
        visualization =
            recipe.visualization?.mapColumnReferences { column -> mapping[column] ?: column },
        requiredFields =
            recipe.requiredFields.map { field ->
                val nextColumn = mapping[field.column] ?: field.column
                if (nextColumn != field.column) {
                    field.copy(column = nextColumn, sourceTable = null)
                } else {
                    field
                }
            },
    )
}

fun recipeColumnReferences(
    pivot: ExploreConfig?,
    worksheet: WorksheetConfig?,
    visualization: VisualizationConfig?,
): Set<String> {
    val references = linkedSetOf<String>()
    ExploreRecipe(
            id = "references",
            name = "references",
            createdAt = "0",
            updatedAt = "0",
            defaultMode =
                pivot?.let { ExploreMode.Pivot }
                    ?: worksheet?.let { ExploreMode.Worksheet }
                    ?: ExploreMode.Visualization,
            pivot = pivot,
            worksheet = worksheet,
            visualization = visualization,
        )
        .mapColumnReferences { column ->
            references += column
            column
        }
    return references
}

private fun ExploreConfig.mapColumnReferences(transform: (String) -> String): ExploreConfig =
    copy(
        rowDimensions = rowDimensions.map { it.copy(column = transform(it.column)) },
        columnDimensions = columnDimensions.map { it.copy(column = transform(it.column)) },
        measures =
            measures.map { measure ->
                measure.copy(sourceColumn = measure.sourceColumn?.let(transform))
            },
        filters =
            filters.map { filter ->
                when (filter) {
                    is PivotFilter.Members -> filter.copy(column = transform(filter.column))
                    is PivotFilter.Label -> filter.copy(column = transform(filter.column))
                    is PivotFilter.Value -> filter.copy(column = transform(filter.column))
                }
            },
        sort =
            sort?.let { current ->
                current.copy(
                    target =
                        when (val target = current.target) {
                            is ExploreSortTarget.Dimension ->
                                target.copy(column = transform(target.column))
                            is ExploreSortTarget.Measure -> target
                        },
                )
            },
    )

private fun WorksheetConfig.mapColumnReferences(
    transform: (String) -> String,
    rowFormulaTransform: (String) -> String = transform,
): WorksheetConfig =
    copy(
        groups = groups.map { it.copy(column = transform(it.column)) },
        sorts =
            sorts.map { sort -> sort.copy(target = sort.target.mapColumnReferences(transform)) },
        filters = filters.map { it.copy(column = transform(it.column)) },
        columnLayout =
            columnLayout.map { entry ->
                entry.copy(ref = entry.ref.mapColumnReferences(transform))
            },
        calculations =
            calculations.map { calculation ->
                when (calculation) {
                    is WorksheetCalculation.RowFormula ->
                        calculation.copy(
                            formula =
                                mapFormulaReferences(calculation.formula, rowFormulaTransform),
                        )
                    is WorksheetCalculation.Aggregate ->
                        calculation.copy(
                            sourceColumn = calculation.sourceColumn?.let(transform),
                            groupColumn = calculation.groupColumn?.let(transform),
                        )
                    is WorksheetCalculation.GroupFormula ->
                        calculation.copy(groupColumn = calculation.groupColumn?.let(transform))
                    is WorksheetCalculation.Window ->
                        calculation.copy(
                            source = calculation.source.mapColumnReferences(transform),
                            groupColumn = calculation.groupColumn?.let(transform),
                            restartColumns = calculation.restartColumns.map(transform),
                        )
                }
            },
    )

private fun VisualizationConfig.mapColumnReferences(
    transform: (String) -> String,
): VisualizationConfig =
    copy(
        x = x?.copy(column = transform(x.column)),
        values =
            values.map { value -> value.copy(sourceColumn = value.sourceColumn?.let(transform)) },
        series = series?.copy(column = transform(series.column)),
        size = size?.copy(column = transform(size.column)),
        filters =
            filters.map { filter ->
                when (filter) {
                    is PivotFilter.Members -> filter.copy(column = transform(filter.column))
                    is PivotFilter.Label -> filter.copy(column = transform(filter.column))
                    is PivotFilter.Value -> filter.copy(column = transform(filter.column))
                }
            },
    )

private fun WorksheetValueRef.mapColumnReferences(
    transform: (String) -> String,
): WorksheetValueRef =
    when (this) {
        is WorksheetValueRef.Column -> copy(column = transform(column))
        is WorksheetValueRef.Calculation -> this
    }

private fun mapFormulaReferences(formula: String, transform: (String) -> String): String =
    Regex("\\[([^]]+)]").replace(formula) { match ->
        val reference = match.groupValues[1].trim()
        "[${transform(reference)}]"
    }

private fun dataTypeFamily(raw: String): String =
    when (classifyColumn(raw)) {
        ColumnCategory.Integer,
        ColumnCategory.Decimal -> "number"
        ColumnCategory.Date,
        ColumnCategory.DateTime -> "temporal"
        ColumnCategory.Bool -> "boolean"
        ColumnCategory.Binary -> "binary"
        ColumnCategory.Json,
        ColumnCategory.Text,
        ColumnCategory.Other -> "text"
    }

fun recipeCandidateColumns(field: RecipeField, columns: List<ResultColumn>): List<ResultColumn> =
    columns.filter {
        compatibleTypes(field.dataType, it.dataType)
    }

package com.safedb.explore

import com.safedb.model.FilterGroup
import com.safedb.model.QueryResult
import com.safedb.model.QuerySpec
import com.safedb.model.ResultCell
import com.safedb.model.ResultColumn
import com.safedb.model.TableRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ExploreRecipesTest {
    @Test
    fun exactAndUniqueLabelTypeMatchesResolveAutomatically() {
        val recipe =
            recipe(
                listOf(
                    RecipeField("t0__amount", "Amount", "decimal", "orders"),
                    RecipeField("old__status", "Status", "varchar", "orders"),
                ),
            )
        val mapping = resolveRecipeFields(recipe, sample(), spec())

        assertEquals("t0__amount", mapping.resolved["t0__amount"])
        assertEquals("t0__status", mapping.resolved["old__status"])
        assertTrue(mapping.unresolved.isEmpty())
    }

    @Test
    fun ambiguousAndIncompatibleFieldsStayUnresolvedUntilManualMapping() {
        val ambiguousSample =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("t0__amount", "decimal"),
                        ResultColumn("t1__amount", "decimal"),
                    ),
                rows = emptyList(),
                rowCount = 0,
                truncated = false,
                warnings = emptyList(),
            )
        val recipe = recipe(listOf(RecipeField("old__amount", "Amount", "decimal")))

        assertEquals(1, resolveRecipeFields(recipe, ambiguousSample, spec()).unresolved.size)
        assertEquals(
            "t1__amount",
            resolveRecipeFields(
                    recipe,
                    ambiguousSample,
                    spec(),
                    mapOf("old__amount" to "t1__amount"),
                )
                .resolved["old__amount"],
        )
        assertTrue(!compatibleTypes("decimal", "varchar"))
        val incompatibleSample =
            QueryResult(
                columns = listOf(ResultColumn("status", "varchar")),
                rows = emptyList(),
                rowCount = 0,
                truncated = false,
                warnings = emptyList(),
            )
        assertEquals(
            1,
            resolveRecipeFields(
                    recipe,
                    incompatibleSample,
                    spec(),
                    mapOf("old__amount" to "status"),
                )
                .unresolved
                .size,
        )
    }

    @Test
    fun exactAliasesStillRequireCompatibleTypeAndSourceTable() {
        val recipe = recipe(listOf(RecipeField("t0__amount", "Amount", "decimal", "orders")))
        val incompatibleType =
            QueryResult(
                columns = listOf(ResultColumn("t0__amount", "varchar")),
                rows = emptyList(),
                rowCount = 0,
                truncated = false,
                warnings = emptyList(),
            )
        val differentSource =
            QuerySpec(
                tables = listOf(TableRef("public", "refunds", "t0")),
                columns = emptyList(),
                joins = emptyList(),
                filters = FilterGroup.empty(),
                limit = 100,
            )

        assertEquals(1, resolveRecipeFields(recipe, incompatibleType, spec()).unresolved.size)
        assertEquals(1, resolveRecipeFields(recipe, sample(), differentSource).unresolved.size)
    }

    @Test
    fun remapRewritesPivotWorksheetAndFormulaReferences() {
        val recipe =
            ExploreRecipe(
                id = "r",
                name = "Mapped",
                createdAt = "1",
                updatedAt = "1",
                defaultMode = ExploreMode.Worksheet,
                pivot = ExploreConfig(rowDimensions = listOf(PivotDimension("old"))),
                worksheet =
                    WorksheetConfig(
                        groups = listOf(WorksheetGroup("g", "old")),
                        columnLayout =
                            listOf(
                                WorksheetColumnLayout(
                                    WorksheetValueRef.Column("old"),
                                    visible = false,
                                ),
                                WorksheetColumnLayout(WorksheetValueRef.Calculation("calc")),
                            ),
                        calculations =
                            listOf(
                                WorksheetCalculation.RowFormula("calc", "Calc", "[old] + 1"),
                                WorksheetCalculation.GroupFormula(
                                    "group",
                                    "Group",
                                    "[sum] / [count]",
                                    groupColumn = "old_group",
                                ),
                                WorksheetCalculation.Aggregate(
                                    "sum",
                                    "Sum",
                                    WorksheetAggregateFn.Sum,
                                    "old",
                                    "old_group",
                                ),
                                WorksheetCalculation.Window(
                                    "window",
                                    "Window",
                                    WorksheetWindowFn.RunningTotal,
                                    WorksheetValueRef.Column("old"),
                                    groupColumn = "old_group",
                                    restartColumns = listOf("old_restart"),
                                ),
                            ),
                    ),
            )

        val mapped =
            remapRecipe(
                recipe,
                mapOf("old" to "new", "old_group" to "new_group", "old_restart" to "new_restart"),
            )

        assertEquals("new", mapped.pivot?.rowDimensions?.single()?.column)
        assertEquals("new", mapped.worksheet?.groups?.single()?.column)
        assertEquals(WorksheetValueRef.Column("new"), mapped.worksheet?.columnLayout?.first()?.ref)
        assertEquals(
            WorksheetValueRef.Calculation("calc"),
            mapped.worksheet?.columnLayout?.last()?.ref,
        )
        val calculations = mapped.worksheet!!.calculations
        assertEquals("[new] + 1", (calculations[0] as WorksheetCalculation.RowFormula).formula)
        assertEquals(
            "[sum] / [count]",
            (calculations[1] as WorksheetCalculation.GroupFormula).formula,
        )
        assertEquals(
            "new_group",
            (calculations[1] as WorksheetCalculation.GroupFormula).groupColumn,
        )
        assertEquals("new_group", (calculations[2] as WorksheetCalculation.Aggregate).groupColumn)
        assertEquals(
            "new_restart",
            (calculations[3] as WorksheetCalculation.Window).restartColumns.single(),
        )
    }

    @Test
    fun remapRewritesVisualizationReferences() {
        val recipe =
            ExploreRecipe(
                id = "v",
                name = "Chart",
                createdAt = "1",
                updatedAt = "1",
                defaultMode = ExploreMode.Visualization,
                visualization =
                    VisualizationConfig(
                        chartType = ChartType.Scatter,
                        x = VisualizationField("old"),
                        values =
                            listOf(
                                VisualizationMeasure(
                                    "value",
                                    MeasureFn.Sum,
                                    "old",
                                    aggregate = false,
                                ),
                            ),
                        series = VisualizationField("old_series"),
                        size = VisualizationField("old_size"),
                        filters = listOf(PivotFilter.Members("f", "old", "Amount")),
                    ),
            )

        val mapped =
            remapRecipe(
                recipe,
                mapOf("old" to "new", "old_series" to "new_series", "old_size" to "new_size"),
            )

        assertEquals("new", mapped.visualization?.x?.column)
        assertEquals("new", mapped.visualization?.values?.single()?.sourceColumn)
        assertEquals("new_series", mapped.visualization?.series?.column)
        assertEquals("new_size", mapped.visualization?.size?.column)
        assertEquals("new", mapped.visualization?.filters?.single()?.column)
    }

    @Test
    fun recipeFieldsIncludesEveryVisualizationChannel() {
        val visualization =
            VisualizationConfig(
                chartType = ChartType.Scatter,
                x = VisualizationField("t0__amount"),
                values =
                    listOf(
                        VisualizationMeasure(
                            "value",
                            MeasureFn.Sum,
                            "t0__amount",
                            aggregate = false,
                        ),
                    ),
                series = VisualizationField("t0__status"),
                size = VisualizationField("t0__amount"),
                filters = listOf(PivotFilter.Members("f", "t0__status", "Status")),
            )

        val fields = recipeFields(sample(), spec(), null, null, visualization)

        assertEquals(setOf("t0__amount", "t0__status"), fields.map { it.column }.toSet())
    }

    @Test
    fun recipeFieldsUsesTheSameTraversalAsRemapping() {
        val pivot =
            ExploreConfig(
                rowDimensions = listOf(PivotDimension("t0__status")),
                measures = listOf(PivotMeasure("sum", MeasureFn.Sum, "t0__amount")),
            )
        val worksheet =
            WorksheetConfig(
                calculations =
                    listOf(
                        WorksheetCalculation.GroupFormula(
                            "g",
                            "Group",
                            "[sum] / [count]",
                            groupColumn = "t0__status",
                        ),
                    ),
            )
        val visualization = VisualizationConfig(x = VisualizationField("t0__status"))

        val fields = recipeFields(sample(), spec(), pivot, worksheet, visualization)

        assertEquals(setOf("t0__amount", "t0__status"), fields.map { it.column }.toSet())
    }

    @Test
    fun resolveRecipeFieldsMatchesAliasesAndSourceTablesCaseInsensitivelyWithUnaliasedSingleTableFallback() {
        val recipe =
            recipe(
                listOf(
                    RecipeField("orders__status", "status", "varchar", "orders"),
                    RecipeField("orders__total", "total", "decimal", "orders"),
                ),
            )

        // Oracle/Db2 Builder query with uppercased columns and alias t0 -> ORDERS.
        val upperBuilderSample =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("t0__STATUS", "varchar"),
                        ResultColumn("t0__TOTAL", "decimal"),
                    ),
                rows = emptyList(),
                rowCount = 0,
                truncated = false,
                warnings = emptyList(),
            )
        val upperOrdersSpec =
            QuerySpec(
                tables = listOf(TableRef("SAFEDB", "ORDERS", "t0")),
                columns = emptyList(),
                joins = emptyList(),
                filters = FilterGroup.empty(),
                limit = 100,
            )
        val builderResolved = resolveRecipeFields(recipe, upperBuilderSample, upperOrdersSpec)
        assertTrue(builderResolved.unresolved.isEmpty())
        assertEquals("t0__STATUS", builderResolved.resolved["orders__status"])
        assertEquals("t0__TOTAL", builderResolved.resolved["orders__total"])

        // Mixed-case alias: O__STATUS vs TableRef(..., alias = "o").
        val mixedAliasSample =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("O__STATUS", "varchar"),
                        ResultColumn("O__TOTAL", "decimal"),
                    ),
                rows = emptyList(),
                rowCount = 0,
                truncated = false,
                warnings = emptyList(),
            )
        val lowerAliasSpec =
            QuerySpec(
                tables = listOf(TableRef("SAFEDB", "ORDERS", "o")),
                columns = emptyList(),
                joins = emptyList(),
                filters = FilterGroup.empty(),
                limit = 100,
            )
        val aliasResolved = resolveRecipeFields(recipe, mixedAliasSample, lowerAliasSpec)
        assertTrue(aliasResolved.unresolved.isEmpty())
        assertEquals("O__STATUS", aliasResolved.resolved["orders__status"])
        assertEquals("O__TOTAL", aliasResolved.resolved["orders__total"])

        // Unaliased single-table SQL query (e.g. SELECT status, total FROM ORDERS).
        val unaliasedSample =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("STATUS", "varchar"),
                        ResultColumn("TOTAL", "decimal"),
                    ),
                rows = emptyList(),
                rowCount = 0,
                truncated = false,
                warnings = emptyList(),
            )
        val sqlOrdersSpec =
            QuerySpec(
                tables = listOf(TableRef("SAFEDB", "ORDERS", "ORDERS")),
                columns = emptyList(),
                joins = emptyList(),
                filters = FilterGroup.empty(),
                limit = 100,
            )
        val sqlResolved = resolveRecipeFields(recipe, unaliasedSample, sqlOrdersSpec)
        assertTrue(sqlResolved.unresolved.isEmpty())
        assertEquals("STATUS", sqlResolved.resolved["orders__status"])
        assertEquals("TOTAL", sqlResolved.resolved["orders__total"])

        // Multi-table unaliased SQL or different table keeps sourceTable mismatch unresolved.
        val multiTableSpec =
            QuerySpec(
                tables =
                    listOf(
                        TableRef("SAFEDB", "ORDERS", "ORDERS"),
                        TableRef("SAFEDB", "CUSTOMERS", "CUSTOMERS"),
                    ),
                columns = emptyList(),
                joins = emptyList(),
                filters = FilterGroup.empty(),
                limit = 100,
            )
        assertEquals(
            2,
            resolveRecipeFields(recipe, unaliasedSample, multiTableSpec).unresolved.size,
        )
        val refundsSpec =
            QuerySpec(
                tables = listOf(TableRef("SAFEDB", "REFUNDS", "REFUNDS")),
                columns = emptyList(),
                joins = emptyList(),
                filters = FilterGroup.empty(),
                limit = 100,
            )
        assertEquals(2, resolveRecipeFields(recipe, unaliasedSample, refundsSpec).unresolved.size)
    }

    @Test
    fun recipeFieldsAndRemapRecipeHandleBuilderDisplayLabelsAndExcludeCollisions() {
        val worksheet =
            WorksheetConfig(
                calculations =
                    listOf(
                        WorksheetCalculation.RowFormula("c1", "Doubled", "[amount] * 2"),
                    ),
            )
        val fields = recipeFields(sample(), spec(), null, worksheet, null)
        assertEquals(
            listOf(RecipeField("t0__amount", "amount", "decimal", "orders")),
            fields,
        )

        // Joined tables with duplicate leaf labels use table.column disambiguation.
        val joinedSpec =
            QuerySpec(
                tables =
                    listOf(
                        TableRef("public", "orders", "t0"),
                        TableRef("public", "customers", "t1"),
                    ),
                columns = emptyList(),
                joins = emptyList(),
                filters = FilterGroup.empty(),
                limit = 100,
            )
        val joinedSample =
            QueryResult(
                columns =
                    listOf(
                        ResultColumn("t0__id", "int"),
                        ResultColumn("t1__id", "int"),
                    ),
                rows = emptyList(),
                rowCount = 0,
                truncated = false,
                warnings = emptyList(),
            )
        val joinedWorksheet =
            WorksheetConfig(
                calculations =
                    listOf(
                        WorksheetCalculation.RowFormula(
                            "sum_id",
                            "Sum IDs",
                            "[orders.id] + [customers.id]",
                        ),
                    ),
            )
        val joinedFields = recipeFields(joinedSample, joinedSpec, null, joinedWorksheet, null)
        assertEquals(setOf("t0__id", "t1__id"), joinedFields.map { it.column }.toSet())

        val sourceRecipe =
            ExploreRecipe(
                id = "r1",
                name = "Doubled Amount",
                createdAt = "1",
                updatedAt = "1",
                defaultMode = ExploreMode.Worksheet,
                worksheet = worksheet,
                requiredFields = fields,
            )
        val remapped = remapRecipe(sourceRecipe, mapOf("t0__amount" to "t0__price"))
        val remappedFormula =
            (remapped.worksheet!!.calculations.single() as WorksheetCalculation.RowFormula).formula
        assertEquals("[t0__price] * 2", remappedFormula)

        val targetSample =
            QueryResult(
                columns = listOf(ResultColumn("t0__price", "decimal")),
                rows = listOf(listOf(ResultCell.FloatCell(15.0))),
                rowCount = 1,
                truncated = false,
                warnings = emptyList(),
            )
        val preview =
            applyWorksheet(
                targetSample,
                remapped.worksheet,
                listOf(TableRef("public", "orders", "t0")),
            )
        assertEquals(0, preview.calculationErrorCount)
        assertEquals(30.0, (preview.rows.single().cells[1].value as ResultCell.FloatCell).value)

        // Collision exclusions:
        // 1) Duplicate field.label across two requiredFields is not rewritten.
        val dupLabelRecipe =
            ExploreRecipe(
                id = "dup",
                name = "Dup",
                createdAt = "1",
                updatedAt = "1",
                defaultMode = ExploreMode.Worksheet,
                worksheet =
                    WorksheetConfig(
                        calculations =
                            listOf(WorksheetCalculation.RowFormula("c1", "Calc", "[amount] + 1")),
                    ),
                requiredFields =
                    listOf(
                        RecipeField("t0__amount", "amount", "decimal"),
                        RecipeField("t1__amount", "amount", "decimal"),
                    ),
            )
        val dupMapped = remapRecipe(dupLabelRecipe, mapOf("t0__amount" to "t0__price"))
        assertEquals(
            "[amount] + 1",
            (dupMapped.worksheet!!.calculations.single() as WorksheetCalculation.RowFormula)
                .formula,
        )

        // 2) Explicit mapping key matching field.label takes precedence over label remapping.
        val explicitKeyRecipe =
            ExploreRecipe(
                id = "exp",
                name = "Explicit",
                createdAt = "1",
                updatedAt = "1",
                defaultMode = ExploreMode.Worksheet,
                worksheet =
                    WorksheetConfig(
                        calculations =
                            listOf(WorksheetCalculation.RowFormula("c1", "Calc", "[amount] + 1")),
                    ),
                requiredFields = listOf(RecipeField("t0__amount", "amount", "decimal")),
            )
        val explicitMapped =
            remapRecipe(
                explicitKeyRecipe,
                mapOf("t0__amount" to "t0__price", "amount" to "explicit_col"),
            )
        assertEquals(
            "[explicit_col] + 1",
            (explicitMapped.worksheet!!.calculations.single() as WorksheetCalculation.RowFormula)
                .formula,
        )

        // 3) field.label matching a RowFormula.id is not rewritten, and
        // 4) field.label matching another requiredField.column is not rewritten.
        val collisionRecipe =
            ExploreRecipe(
                id = "col",
                name = "Collisions",
                createdAt = "1",
                updatedAt = "1",
                defaultMode = ExploreMode.Worksheet,
                worksheet =
                    WorksheetConfig(
                        calculations =
                            listOf(
                                WorksheetCalculation.RowFormula(
                                    "amount",
                                    "Base",
                                    "[t0__amount] * 2",
                                ),
                                WorksheetCalculation.RowFormula(
                                    "c2",
                                    "UsesBoth",
                                    "[amount] + [raw_other]",
                                ),
                            ),
                    ),
                requiredFields =
                    listOf(
                        RecipeField("t0__amount", "amount", "decimal"),
                        RecipeField("t0__other", "raw_other", "decimal"),
                        RecipeField("raw_other", "other_label", "decimal"),
                    ),
            )
        val collisionMapped =
            remapRecipe(
                collisionRecipe,
                mapOf("t0__amount" to "t0__price", "t0__other" to "t0__new_other"),
            )
        val c2Formula =
            (collisionMapped.worksheet!!.calculations[1] as WorksheetCalculation.RowFormula).formula
        assertEquals("[amount] + [raw_other]", c2Formula)
    }

    @Test
    fun typeCompatibilityDelegatesToCatalogClassificationAndRemapClearsStaleSourceTable() {
        assertTrue(compatibleTypes("serial", "int4"))
        assertTrue(compatibleTypes("bigserial", "bigint unsigned"))
        assertTrue(!compatibleTypes("point", "int"))
        assertTrue(compatibleTypes("raw", "varbinary"))

        val mixedSpec =
            QuerySpec(
                tables = listOf(TableRef("SAFEDB", "ORDERS", "o")),
                columns = emptyList(),
                joins = emptyList(),
                filters = FilterGroup.empty(),
                limit = 100,
            )
        val mixedSample =
            QueryResult(
                columns = listOf(ResultColumn("O__STATUS", "varchar")),
                rows = emptyList(),
                rowCount = 0,
                truncated = false,
                warnings = emptyList(),
            )
        val savedFields =
            recipeFields(
                mixedSample,
                mixedSpec,
                ExploreConfig(rowDimensions = listOf(PivotDimension("O__STATUS"))),
                null,
                null,
            )
        assertEquals("STATUS", savedFields.single().label)
        assertEquals("ORDERS", savedFields.single().sourceTable)

        val original =
            recipe(listOf(RecipeField("t0__amount", "Amount", "decimal", "orders")))
                .copy(
                    pivot =
                        ExploreConfig(
                            measures = listOf(PivotMeasure("s", MeasureFn.Sum, "t0__amount")),
                        ),
                )
        val remapped = remapRecipe(original, mapOf("t0__amount" to "t0__price"))
        val refundsSpec =
            QuerySpec(
                tables = listOf(TableRef("public", "refunds", "t0")),
                columns = emptyList(),
                joins = emptyList(),
                filters = FilterGroup.empty(),
                limit = 100,
            )
        val refundsSample =
            QueryResult(
                columns = listOf(ResultColumn("t0__price", "decimal")),
                rows = emptyList(),
                rowCount = 0,
                truncated = false,
                warnings = emptyList(),
            )
        val reResolved = resolveRecipeFields(remapped, refundsSample, refundsSpec)
        assertTrue(reResolved.unresolved.isEmpty())
        assertEquals("t0__price", reResolved.resolved["t0__price"])
    }

    private fun recipe(fields: List<RecipeField>) =
        ExploreRecipe(
            id = "r",
            name = "Recipe",
            createdAt = "1",
            updatedAt = "1",
            defaultMode = ExploreMode.Pivot,
            pivot = ExploreConfig(),
            requiredFields = fields,
        )

    private fun sample() =
        QueryResult(
            columns =
                listOf(
                    ResultColumn("t0__amount", "decimal"),
                    ResultColumn("t0__status", "varchar"),
                ),
            rows = emptyList(),
            rowCount = 0,
            truncated = false,
            warnings = emptyList(),
        )

    private fun spec() =
        QuerySpec(
            tables = listOf(TableRef("public", "orders", "t0")),
            columns = emptyList(),
            joins = emptyList(),
            filters = FilterGroup.empty(),
            limit = 100,
        )
}

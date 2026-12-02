package com.safedb.query

import com.safedb.model.BindValue
import com.safedb.model.CURRENT_SCHEMA_VERSION
import com.safedb.model.ColumnCategory
import com.safedb.model.ColumnInfo
import com.safedb.model.ColumnSel
import com.safedb.model.CompiledQuery
import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.ExplainResult
import com.safedb.model.FilterGroup
import com.safedb.model.FilterLiteral
import com.safedb.model.FilterNode
import com.safedb.model.FilterOp
import com.safedb.model.FilterSpec
import com.safedb.model.FilterValue
import com.safedb.model.ForeignKeyInfo
import com.safedb.model.GroupConnector
import com.safedb.model.GroupSpec
import com.safedb.model.IndexInfo
import com.safedb.model.JoinSpec
import com.safedb.model.LiteralKind
import com.safedb.model.MAX_RESULT_BYTES
import com.safedb.model.NormalizedQueryPlan
import com.safedb.model.Outcome
import com.safedb.model.QueryResult
import com.safedb.model.QuerySpec
import com.safedb.model.RESULT_TRUNCATED_WARNING
import com.safedb.model.ResultCell
import com.safedb.model.ResultColumn
import com.safedb.model.Schema
import com.safedb.model.Settings
import com.safedb.model.SortDirection
import com.safedb.model.SortSpec
import com.safedb.model.TableInfo
import com.safedb.model.TableRef
import com.safedb.model.byteBudgetTruncationWarning
import com.safedb.model.classifyColumn
import com.safedb.model.parseDateTimeLiteral
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString

class QueryEngineTest {
    @Test
    fun validateRejectsEmptyTables() {
        val spec = sampleSpec().copy(tables = emptyList())
        val err = validate(spec, sampleSchema(), emptyList()).unwrapErr()
        assertTrue(err.contains("At least one table"))
    }

    @Test
    fun validateRejectsBlockedSystemSchema() {
        val spec =
            sampleSpec()
                .copy(
                    tables = listOf(TableRef(schema = "pg_catalog", name = "users", alias = "t0")),
                )
        val err = validate(spec, sampleSchema(), emptyList()).unwrapErr()
        assertTrue(err.contains("blocked"))
        assertTrue(err.contains("system/catalog schema"))
    }

    @Test
    fun validateRejectsDb2CatalogSchemas() {
        for (schema in
            listOf(
                "SYSCAT",
                "SYSIBM",
                "SYSSTAT",
                "SYSFUN",
                "SYSTOOLS",
                "SYSIBMADM",
                "SYSIBMINTERNAL",
                "syscat",
            )) {
            val spec =
                sampleSpec()
                    .copy(tables = listOf(TableRef(schema = schema, name = "users", alias = "t0")))
            val err = validate(spec, sampleSchema(), emptyList()).unwrapErr()
            assertTrue(err.contains("blocked"), schema)
            assertTrue(err.contains("system/catalog schema"), schema)
        }
    }

    @Test
    fun validateRejectsCustomBlockedSchemaCaseInsensitive() {
        val spec =
            sampleSpec()
                .copy(tables = listOf(TableRef(schema = "Audit", name = "users", alias = "t0")))
        val err = validate(spec, sampleSchema(), listOf("audit")).unwrapErr()
        assertTrue(err.contains("blocked"))
        assertFalse(err.contains("system/catalog schema"))
    }

    @Test
    fun isSchemaBlockedMatchesValidateRules() {
        assertTrue(isSchemaBlocked("pg_catalog", emptyList()))
        assertTrue(isSchemaBlocked("Audit", listOf("audit")))
        assertFalse(isSchemaBlocked("public", listOf("audit")))
    }

    @Test
    fun validateRejectsJoinOnNonIndexedColumn() {
        val spec =
            sampleSpec()
                .copy(
                    tables =
                        sampleSpec().tables +
                            TableRef(schema = "public", name = "categories", alias = "t1"),
                    joins =
                        listOf(
                            JoinSpec(
                                leftAlias = "t0",
                                leftColumn = "name",
                                rightAlias = "t1",
                                rightColumn = "id",
                            ),
                        ),
                )
        val err = validate(spec, sampleSchema(), emptyList()).unwrapErr()
        assertTrue(err.contains("leading key"))
    }

    @Test
    fun validateAcceptsJoinOnIndexedColumns() {
        val spec =
            sampleSpec()
                .copy(
                    tables =
                        sampleSpec().tables +
                            TableRef(schema = "public", name = "categories", alias = "t1"),
                    joins =
                        listOf(
                            JoinSpec(
                                leftAlias = "t0",
                                leftColumn = "id",
                                rightAlias = "t1",
                                rightColumn = "id",
                            ),
                        ),
                )
        val (_, outcome) = validate(spec, sampleSchema(), emptyList()).unwrap()
        assertTrue(outcome.warnings.isEmpty())
    }

    @Test
    fun validateAndCompileAcceptCompleteCompositeForeignKeyJoin() {
        val child =
            TableInfo(
                schema = "public",
                name = "line_items",
                columns =
                    listOf(
                        ColumnInfo("order_id", "int", false, true, true, ColumnCategory.Integer),
                        ColumnInfo("store_id", "int", false, true, false, ColumnCategory.Integer),
                    ),
                indexes = listOf(IndexInfo("line_items_order_idx", listOf("order_id", "store_id"))),
                foreignKeys =
                    listOf(
                        ForeignKeyInfo(
                            name = "line_items_order_fkey",
                            columns = listOf("order_id", "store_id"),
                            referencedSchema = "public",
                            referencedTable = "orders",
                            referencedColumns = listOf("id", "store_id"),
                        ),
                    ),
            )
        val parent =
            TableInfo(
                schema = "public",
                name = "orders",
                columns =
                    listOf(
                        ColumnInfo("id", "int", false, true, true, ColumnCategory.Integer),
                        ColumnInfo("store_id", "int", false, true, false, ColumnCategory.Integer),
                    ),
                indexes =
                    listOf(
                        IndexInfo(
                            "orders_pkey",
                            listOf("id", "store_id"),
                            isPrimary = true,
                            isUnique = true,
                        ),
                    ),
            )
        val spec =
            QuerySpec(
                tables =
                    listOf(
                        TableRef("public", "line_items", "t0"),
                        TableRef("public", "orders", "t1"),
                    ),
                columns = listOf(ColumnSel("t0", "order_id")),
                joins =
                    listOf(
                        JoinSpec("t0", "order_id", "t1", "id"),
                        JoinSpec("t0", "store_id", "t1", "store_id"),
                    ),
                filters = FilterGroup.empty(),
                limit = 100,
            )

        val sql =
            compileValidated(
                    validatedQuery(spec, Schema(listOf(child, parent))),
                    Dialect.Postgres,
                )
                .unwrap()
                .sql

        assertTrue(sql.contains("\"t0\".\"order_id\" = \"t1\".\"id\""))
        assertTrue(sql.contains("\"t0\".\"store_id\" = \"t1\".\"store_id\""))
    }

    @Test
    fun validateErrorsOnDisconnectedTables() {
        val spec =
            sampleSpec()
                .copy(
                    tables =
                        sampleSpec().tables +
                            TableRef(schema = "public", name = "categories", alias = "t1"),
                )
        val err = validate(spec, sampleSchema(), emptyList()).unwrapErr()
        assertTrue(err.contains("connected by joins"))
    }

    @Test
    fun validateDefaultsZeroLimitAndKeepsLargeLimits() {
        var spec = sampleSpec().copy(limit = 0)
        val (normalized, outcome) = validate(spec, sampleSchema(), emptyList()).unwrap()
        assertEquals(DEFAULT_LIMIT, normalized.limit)
        assertFalse(normalized.uncapped)
        assertTrue(outcome.warnings.any { it.contains("defaulted") })

        val keptUncapped =
            validate(spec.copy(uncapped = true), sampleSchema(), emptyList()).unwrap()
        assertEquals(0, keptUncapped.first.limit)
        assertTrue(keptUncapped.first.uncapped)
        assertTrue(keptUncapped.second.warnings.none { it.contains("defaulted") })
        assertTrue(keptUncapped.second.warnings.any { it.contains("useful for reporting") })

        spec = sampleSpec().copy(limit = 5_000)
        var result = validate(spec, sampleSchema(), emptyList()).unwrap()
        assertEquals(5_000, result.first.limit)
        assertTrue(result.second.warnings.any { it.contains("useful for reporting") })

        spec = sampleSpec().copy(limit = 20_000)
        result = validate(spec, sampleSchema(), emptyList()).unwrap()
        assertEquals(20_000, result.first.limit)
        assertTrue(result.second.warnings.any { it.contains("useful for reporting") })
        assertFalse(result.second.warnings.any { it.contains("capped") })
    }

    @Test
    fun validateWarnsWhenNoColumnsSelected() {
        val spec = sampleSpec().copy(columns = emptyList())
        val outcome = validate(spec, sampleSchema(), emptyList()).unwrap().second
        assertTrue(outcome.warnings.any { it.contains("No columns selected") })
    }

    @Test
    fun validateQueryRejectsLikeEscapeOnNonLikeOperator() {
        val spec =
            sampleSpec()
                .copy(
                    filters =
                        sampleSpec()
                            .filters
                            .copy(
                                children =
                                    sampleSpec().filters.children +
                                        FilterNode.Leaf(
                                            leaf(
                                                    FilterOp.Eq,
                                                    FilterValue.Single(lit(LiteralKind.Int, "1")),
                                                )
                                                .copy(likeEscape = true),
                                        ),
                            ),
                )
        val err = validateQuery(spec, sampleSchema(), emptyList()).unwrapErr()
        assertTrue(err.contains("likeEscape"))
        assertTrue(err.contains("LIKE"))
    }

    @Test
    fun validateRejectsFilterMissingValue() {
        val spec =
            sampleSpec()
                .copy(
                    filters =
                        sampleSpec()
                            .filters
                            .copy(
                                children =
                                    sampleSpec().filters.children +
                                        FilterNode.Leaf(leaf(FilterOp.Eq, null)),
                            ),
                )
        val err = validate(spec, sampleSchema(), emptyList()).unwrapErr()
        assertTrue(err.contains("requires a value"))
    }

    @Test
    fun validateRejectsIlikeOnNumericColumn() {
        val spec =
            sampleSpec()
                .copy(
                    filters =
                        sampleSpec()
                            .filters
                            .copy(
                                children =
                                    sampleSpec().filters.children +
                                        FilterNode.Leaf(
                                            leafOn(
                                                "id",
                                                FilterOp.Ilike,
                                                FilterValue.Single(lit(LiteralKind.Text, "foo")),
                                            ),
                                        ),
                            ),
                )
        val err = validate(spec, sampleSchema(), emptyList()).unwrapErr()
        assertTrue(err.contains("not applicable"))
    }

    @Test
    fun validateAcceptsIsEmptyOnTextColumn() {
        val spec =
            sampleSpec()
                .copy(
                    filters =
                        sampleSpec()
                            .filters
                            .copy(
                                children =
                                    sampleSpec().filters.children +
                                        FilterNode.Leaf(leafOn("name", FilterOp.IsEmpty, null)),
                            ),
                )
        val outcome = validate(spec, sampleSchema(), emptyList()).unwrap().second
        assertTrue(outcome.warnings.none { it.contains("not applicable") })
    }

    @Test
    fun validateWarnsWhenFilteringNonIndexedColumn() {
        val spec =
            sampleSpec()
                .copy(
                    filters =
                        sampleSpec()
                            .filters
                            .copy(
                                children =
                                    sampleSpec().filters.children +
                                        listOf(
                                            FilterNode.Leaf(
                                                leafOn(
                                                    "name",
                                                    FilterOp.Eq,
                                                    FilterValue.Single(
                                                        lit(LiteralKind.Text, "Alice"),
                                                    ),
                                                ),
                                            ),
                                            FilterNode.Leaf(
                                                leafOn(
                                                    "name",
                                                    FilterOp.Like,
                                                    FilterValue.Single(lit(LiteralKind.Text, "A%")),
                                                ),
                                            ),
                                        ),
                            ),
                )
        val outcome = validate(spec, sampleSchema(), emptyList()).unwrap().second
        val warnings = outcome.warnings.filter { it.contains("non-indexed field 'users.name'") }
        assertEquals(1, warnings.size)
        assertTrue(warnings[0].contains("row limit and timeout"))
    }

    @Test
    fun textFilterChoicesOfferFriendlyPatternsInsteadOfRawLikeOperators() {
        val offered = opsForColumn("varchar")

        assertTrue(FilterOp.Contains in offered)
        assertTrue(FilterOp.ContainsIgnoreCase in offered)
        assertTrue(FilterOp.NotContains in offered)
        assertTrue(FilterOp.StartsWith in offered)
        assertTrue(FilterOp.EndsWith in offered)
        assertFalse(FilterOp.Like in offered)
        assertFalse(FilterOp.NotLike in offered)
        assertFalse(FilterOp.Ilike in offered)
        assertEquals("contains", opLabel(FilterOp.Contains))
        assertEquals("contains (case-insensitive)", opLabel(FilterOp.ContainsIgnoreCase))
        assertEquals("does not contain", opLabel(FilterOp.NotContains))
        assertEquals("starts with", opLabel(FilterOp.StartsWith))
        assertEquals("ends with", opLabel(FilterOp.EndsWith))
    }

    @Test
    fun friendlyTextPatternsCompileWithExpectedOperatorsAndBoundValues() {
        val cases =
            listOf(
                Triple(FilterOp.Contains, "LIKE", "%chair%"),
                Triple(FilterOp.NotContains, "NOT LIKE", "%chair%"),
                Triple(FilterOp.StartsWith, "LIKE", "chair%"),
                Triple(FilterOp.EndsWith, "LIKE", "%chair"),
            )

        for ((op, sqlOperator, expectedValue) in cases) {
            val spec = textFilterSpec(op, "chair")
            val compiled = compileValidated(validatedQuery(spec), Dialect.Postgres).unwrap()

            assertTrue(compiled.sql.contains("\"t0\".\"name\" $sqlOperator \$1 ESCAPE '!'"))
            assertEquals(listOf(BindValue.Text(expectedValue)), compiled.params)
        }
    }

    @Test
    fun friendlyTextPatternsEscapeWildcardsAcrossDialects() {
        val validated = validatedQuery(textFilterSpec(FilterOp.Contains, "50%_!"))
        val expectedSql =
            mapOf(
                Dialect.Postgres to "\"t0\".\"name\" LIKE \$1 ESCAPE '!'",
                Dialect.MySql to "`t0`.`name` LIKE ? ESCAPE '!'",
                Dialect.Mssql to "[t0].[name] LIKE @P1 ESCAPE '!'",
                Dialect.Oracle to "\"t0\".\"name\" LIKE :1 ESCAPE '!'",
                Dialect.Db2 to "\"t0\".\"name\" LIKE ? ESCAPE '!'",
            )

        for ((dialect, fragment) in expectedSql) {
            val compiled = compileValidated(validated, dialect).unwrap()

            assertTrue(compiled.sql.contains(fragment))
            assertEquals(listOf(BindValue.Text("%50!%!_!!%")), compiled.params)
        }
    }

    @Test
    fun caseInsensitiveContainsEscapesWildcardsAcrossDialects() {
        val validated = validatedQuery(textFilterSpec(FilterOp.ContainsIgnoreCase, "50%_!"))
        val expectedSql =
            mapOf(
                Dialect.Postgres to "\"t0\".\"name\" ILIKE \$1 ESCAPE '!'",
                Dialect.MySql to "LOWER(`t0`.`name`) LIKE LOWER(?) ESCAPE '!'",
                Dialect.Mssql to "LOWER([t0].[name]) LIKE LOWER(@P1) ESCAPE '!'",
                Dialect.Oracle to "UPPER(\"t0\".\"name\") LIKE UPPER(:1) ESCAPE '!'",
                Dialect.Db2 to "UPPER(\"t0\".\"name\") LIKE UPPER(?) ESCAPE '!'",
            )

        for ((dialect, fragment) in expectedSql) {
            val compiled = compileValidated(validated, dialect).unwrap()

            assertTrue(compiled.sql.contains(fragment))
            assertEquals(listOf(BindValue.Text("%50!%!_!!%")), compiled.params)
        }
    }

    @Test
    fun friendlyTextPatternsRejectMissingOrNonTextValuesDuringCompilation() {
        val missingValue =
            textFilterSpec(FilterOp.Contains, "chair")
                .copy(
                    filters =
                        FilterGroup(
                            children =
                                listOf(
                                    FilterNode.Leaf(
                                        FilterSpec(
                                            tableAlias = "t0",
                                            column = "name",
                                            op = FilterOp.Contains,
                                            value = null,
                                        ),
                                    ),
                                ),
                        ),
                )
        assertTrue(
            compileValidated(handValidated(missingValue), Dialect.Postgres)
                .unwrapErr()
                .contains("single text value"),
        )

        val nonTextValue =
            textFilterSpec(FilterOp.Contains, "chair")
                .copy(
                    filters =
                        FilterGroup(
                            children =
                                listOf(
                                    FilterNode.Leaf(
                                        FilterSpec(
                                            tableAlias = "t0",
                                            column = "name",
                                            op = FilterOp.Contains,
                                            value =
                                                FilterValue.Single(
                                                    FilterLiteral(LiteralKind.Int, "1"),
                                                ),
                                        ),
                                    ),
                                ),
                        ),
                )
        assertTrue(
            compileValidated(handValidated(nonTextValue), Dialect.Postgres)
                .unwrapErr()
                .contains("text value"),
        )
    }

    @Test
    fun legacyRawLikeOperatorsStillValidateAndCompileUnchanged() {
        val cases =
            listOf(
                Triple(FilterOp.Like, "A%", "LIKE \$1"),
                Triple(FilterOp.NotLike, "B_", "NOT LIKE \$1"),
                Triple(FilterOp.Ilike, "C%", "ILIKE \$1"),
            )

        for ((op, value, fragment) in cases) {
            val spec = textFilterSpec(op, value)
            val compiled = compileValidated(validatedQuery(spec), Dialect.Postgres).unwrap()

            assertTrue(compiled.sql.contains(fragment))
            assertFalse(compiled.sql.contains("ESCAPE '!'"))
            assertEquals(listOf(BindValue.Text(value)), compiled.params)
        }
    }

    @Test
    fun validateAndCompileEmptyInAsAlwaysFalse() {
        val spec =
            sampleSpec()
                .copy(
                    filters =
                        sampleSpec()
                            .filters
                            .copy(
                                children =
                                    sampleSpec().filters.children +
                                        FilterNode.Leaf(
                                            leafOn(
                                                "id",
                                                FilterOp.In,
                                                FilterValue.ListValue(emptyList()),
                                            ),
                                        ),
                            ),
                )
        val compiled = compileValidated(validatedQuery(spec), Dialect.Postgres).unwrap()
        assertTrue(compiled.sql.contains("1=0"))
    }

    @Test
    fun validateRejectsBetweenMissingPair() {
        val spec =
            sampleSpec()
                .copy(
                    filters =
                        sampleSpec()
                            .filters
                            .copy(
                                children =
                                    sampleSpec().filters.children +
                                        FilterNode.Leaf(
                                            leafOn(
                                                "id",
                                                FilterOp.Between,
                                                FilterValue.Single(lit(LiteralKind.Int, "5")),
                                            ),
                                        ),
                            ),
                )
        val err = validate(spec, sampleSchema(), emptyList()).unwrapErr()
        assertTrue(err.contains("range"))
    }

    @Test
    fun validateRejectsNonIntegerValueForIntColumn() {
        val spec =
            sampleSpec()
                .copy(
                    filters =
                        sampleSpec()
                            .filters
                            .copy(
                                children =
                                    sampleSpec().filters.children +
                                        FilterNode.Leaf(
                                            leafOn(
                                                "id",
                                                FilterOp.Eq,
                                                FilterValue.Single(lit(LiteralKind.Int, "abc")),
                                            ),
                                        ),
                            ),
                )
        val err = validate(spec, sampleSchema(), emptyList()).unwrapErr()
        assertTrue(err.contains("not a valid integer"))
    }

    @Test
    fun validateRejectsTextLiteralKindForIntColumn() {
        val spec =
            sampleSpec()
                .copy(
                    filters =
                        sampleSpec()
                            .filters
                            .copy(
                                children =
                                    sampleSpec().filters.children +
                                        FilterNode.Leaf(
                                            leafOn(
                                                "id",
                                                FilterOp.Eq,
                                                FilterValue.Single(lit(LiteralKind.Text, "123")),
                                            ),
                                        ),
                            ),
                )
        val err = validate(spec, sampleSchema(), emptyList()).unwrapErr()
        assertTrue(err.contains("expected Int"), "got: $err")
    }

    @Test
    fun validateAcceptsNestedGroups() {
        val spec =
            sampleSpec()
                .copy(
                    filters =
                        FilterGroup(
                            id = "g0",
                            connector = GroupConnector.And,
                            children =
                                listOf(
                                    FilterNode.Group(
                                        FilterGroup(
                                            id = "g1",
                                            connector = GroupConnector.Or,
                                            children =
                                                listOf(
                                                    FilterNode.Leaf(
                                                        leafOn(
                                                            "id",
                                                            FilterOp.Eq,
                                                            FilterValue.Single(
                                                                lit(LiteralKind.Int, "1"),
                                                            ),
                                                        ),
                                                    ),
                                                    FilterNode.Leaf(
                                                        leafOn(
                                                            "id",
                                                            FilterOp.Eq,
                                                            FilterValue.Single(
                                                                lit(LiteralKind.Int, "2"),
                                                            ),
                                                        ),
                                                    ),
                                                ),
                                        ),
                                    ),
                                ),
                        ),
                )
        val outcome = validate(spec, sampleSchema(), emptyList()).unwrap().second
        assertTrue(outcome.warnings.isEmpty())
    }

    @Test
    fun validateWarnsOnEmptyGroup() {
        val spec =
            sampleSpec()
                .copy(
                    filters =
                        sampleSpec()
                            .filters
                            .copy(
                                children =
                                    sampleSpec().filters.children +
                                        FilterNode.Group(
                                            FilterGroup(
                                                id = "g-empty",
                                                connector = GroupConnector.Or,
                                                children = emptyList(),
                                            ),
                                        ),
                            ),
                )
        val outcome = validate(spec, sampleSchema(), emptyList()).unwrap().second
        assertTrue(outcome.warnings.any { it.contains("no conditions") })
    }

    @Test
    fun validateRejectsExcessiveNesting() {
        val spec = sampleSpec().copy(filters = buildDeepFilterGroup(MAX_FILTER_DEPTH + 2))
        val err = validate(spec, sampleSchema(), emptyList()).unwrapErr()
        assertTrue(err.contains("maximum depth"))
    }

    @Test
    fun classifyColumnCoversCommonTypes() {
        assertEquals(ColumnCategory.Integer, classifyColumn("int"))
        assertEquals(ColumnCategory.Integer, classifyColumn("INTEGER"))
        assertEquals(ColumnCategory.Integer, classifyColumn("int2"))
        assertEquals(ColumnCategory.Integer, classifyColumn("int4"))
        assertEquals(ColumnCategory.Integer, classifyColumn("int8"))
        assertEquals(ColumnCategory.Integer, classifyColumn("INT4"))
        assertEquals(ColumnCategory.Integer, classifyColumn("smallserial"))
        assertEquals(ColumnCategory.Integer, classifyColumn("serial2"))
        assertEquals(ColumnCategory.Integer, classifyColumn("serial4"))
        assertEquals(ColumnCategory.Integer, classifyColumn("serial8"))
        assertEquals(ColumnCategory.Integer, classifyColumn("int unsigned"))
        assertEquals(ColumnCategory.Integer, classifyColumn("bigint unsigned"))
        assertEquals(ColumnCategory.Decimal, classifyColumn("decimal(10,2) unsigned"))
        assertEquals(ColumnCategory.Decimal, classifyColumn("number"))
        assertEquals(ColumnCategory.Decimal, classifyColumn("NUMBER"))
        assertEquals(ColumnCategory.Text, classifyColumn("varchar"))
        assertEquals(ColumnCategory.Text, classifyColumn("VARCHAR2"))
        assertEquals(ColumnCategory.Text, classifyColumn("DBCLOB"))
        assertEquals(ColumnCategory.Integer, classifyColumn("INTEGER "))
        assertEquals(ColumnCategory.Date, classifyColumn("DATE    "))
        assertEquals(ColumnCategory.DateTime, classifyColumn("TIMESTMP"))
        assertEquals(ColumnCategory.DateTime, classifyColumn("TIMESTZ"))
        assertEquals(ColumnCategory.Text, classifyColumn("VARG"))
        assertEquals(ColumnCategory.Binary, classifyColumn("VARBIN"))
        assertEquals(ColumnCategory.Text, classifyColumn("GRAPHIC"))
        assertEquals(ColumnCategory.Text, classifyColumn("VARGRAPHIC"))
        assertEquals(ColumnCategory.Text, classifyColumn("LONG VARCHAR"))
        assertEquals(ColumnCategory.Text, classifyColumn("LONGVAR"))
        assertEquals(ColumnCategory.Text, classifyColumn("LONGVARG"))
        assertEquals(ColumnCategory.Text, classifyColumn("varchar for bit data"))
        assertEquals(ColumnCategory.Text, classifyColumn("character large object"))
        assertEquals(ColumnCategory.Text, classifyColumn("nvarchar for bit data"))
        assertEquals(ColumnCategory.Other, classifyColumn("geometry"))
        assertEquals(ColumnCategory.Decimal, classifyColumn("DECFLOAT"))
        assertEquals(ColumnCategory.Bool, classifyColumn("boolean"))
        assertEquals(ColumnCategory.Date, classifyColumn("date"))
        assertEquals(ColumnCategory.DateTime, classifyColumn("timestamp without time zone"))
        assertEquals(ColumnCategory.DateTime, classifyColumn("datetime"))
        assertEquals(LiteralKind.Int, literalKindForColumn("int"))
        assertTrue(opsForColumn("int").contains(FilterOp.Between))
    }

    @Test
    fun resultTruncatedWarningConstantMatchesByteBudgetTruncationWarning() {
        assertEquals(RESULT_TRUNCATED_WARNING, byteBudgetTruncationWarning())
        assertTrue(RESULT_TRUNCATED_WARNING.contains(MAX_RESULT_BYTES.toString()))
    }

    @Test
    fun inListAtMaxSizeIsAccepted() {
        val values = (0 until MAX_IN_LIST_SIZE).map { lit(LiteralKind.Int, it.toString()) }
        val spec =
            sampleSpec()
                .copy(
                    filters =
                        sampleSpec()
                            .filters
                            .copy(
                                children =
                                    sampleSpec().filters.children +
                                        FilterNode.Leaf(
                                            leafOn(
                                                "id",
                                                FilterOp.In,
                                                FilterValue.ListValue(values),
                                            ),
                                        ),
                            ),
                )
        validate(spec, sampleSchema(), emptyList()).unwrap()
    }

    @Test
    fun inListOverMaxSizeIsRejected() {
        val values = (0..MAX_IN_LIST_SIZE).map { lit(LiteralKind.Int, it.toString()) }
        val spec =
            sampleSpec()
                .copy(
                    filters =
                        sampleSpec()
                            .filters
                            .copy(
                                children =
                                    sampleSpec().filters.children +
                                        FilterNode.Leaf(
                                            leafOn(
                                                "id",
                                                FilterOp.In,
                                                FilterValue.ListValue(values),
                                            ),
                                        ),
                            ),
                )
        val err = validate(spec, sampleSchema(), emptyList()).unwrapErr()
        assertTrue(err.contains("too many values"))
    }

    @Test
    fun distinctCompilesInDialectCorrectKeywordOrder() {
        val distinct = validatedQuery(sampleSpec().copy(distinct = true))

        assertTrue(
            compileValidated(distinct, Dialect.Postgres)
                .unwrap()
                .sql
                .startsWith("SELECT DISTINCT "),
        )
        assertTrue(
            compileValidated(distinct, Dialect.MySql).unwrap().sql.startsWith("SELECT DISTINCT "),
        )
        assertTrue(
            compileValidated(distinct, Dialect.Oracle).unwrap().sql.startsWith("SELECT DISTINCT "),
        )
        assertTrue(
            compileValidated(distinct, Dialect.Mssql)
                .unwrap()
                .sql
                .startsWith("SELECT DISTINCT TOP 101 "),
        )
        assertFalse(
            compileValidated(validatedQuery(sampleSpec()), Dialect.Postgres)
                .unwrap()
                .sql
                .startsWith("SELECT DISTINCT "),
        )
    }

    @Test
    fun sortsAreValidatedQuotedAndCompiledBeforeLimitInPriorityOrder() {
        val spec =
            sampleSpec()
                .copy(
                    sorts =
                        listOf(
                            SortSpec("t0", "name", SortDirection.Desc),
                            SortSpec("t0", "id", SortDirection.Asc),
                        ),
                )

        val sql = compileValidated(validatedQuery(spec), Dialect.Postgres).unwrap().sql

        assertTrue(sql.contains("ORDER BY \"t0\".\"name\" DESC, \"t0\".\"id\" ASC"))
        assertTrue(sql.indexOf("ORDER BY") < sql.indexOf("LIMIT 101"))
    }

    @Test
    fun validationRejectsUnknownAndDuplicateSortColumns() {
        val unknownAlias = sampleSpec().copy(sorts = listOf(SortSpec("missing", "id")))
        assertTrue(
            validate(unknownAlias, sampleSchema(), emptyList())
                .unwrapErr()
                .contains("unknown table alias"),
        )

        val duplicate =
            sampleSpec()
                .copy(
                    sorts = listOf(SortSpec("t0", "id"), SortSpec("t0", "id", SortDirection.Desc)),
                )
        assertTrue(
            validate(duplicate, sampleSchema(), emptyList()).unwrapErr().contains("duplicated"),
        )
    }

    @Test
    fun distinctValidationRequiresSortColumnsInExplicitProjection() {
        val unselectedSort =
            sampleSpec().copy(distinct = true, sorts = listOf(SortSpec("t0", "name")))

        assertEquals(
            listOf(SortSpec("t0", "name")),
            distinctSortProjectionConflicts(unselectedSort),
        )
        assertTrue(
            validate(unselectedSort, sampleSchema(), emptyList())
                .unwrapErr()
                .contains("must be explicitly selected"),
        )

        val selectedSort =
            unselectedSort.copy(columns = unselectedSort.columns + ColumnSel("t0", "name"))
        assertTrue(distinctSortProjectionConflicts(selectedSort).isEmpty())
        validate(selectedSort, sampleSchema(), emptyList()).unwrap()

        val allColumns = unselectedSort.copy(columns = emptyList())
        assertTrue(distinctSortProjectionConflicts(allColumns).isEmpty())
        validate(allColumns, sampleSchema(), emptyList()).unwrap()
    }

    @Test
    fun groupsAreValidatedQuotedAndCompiledBeforeOrderAndLimitInPriorityOrder() {
        val spec =
            sampleSpec()
                .copy(
                    columns = listOf(ColumnSel("t0", "id"), ColumnSel("t0", "name")),
                    groups = listOf(GroupSpec("t0", "name"), GroupSpec("t0", "id")),
                    sorts = listOf(SortSpec("t0", "name")),
                )

        val validated = validatedQuery(spec)
        val sql = compileValidated(validated, Dialect.Postgres).unwrap().sql

        assertTrue(sql.contains("GROUP BY \"t0\".\"name\", \"t0\".\"id\""))
        assertTrue(sql.indexOf("GROUP BY") < sql.indexOf("ORDER BY"))
        assertTrue(sql.indexOf("ORDER BY") < sql.indexOf("LIMIT 101"))

        val mysql = compileValidated(validated, Dialect.MySql).unwrap().sql
        assertTrue(mysql.contains("GROUP BY `t0`.`name`, `t0`.`id`"))
        assertTrue(mysql.indexOf("GROUP BY") < mysql.indexOf("ORDER BY"))
    }

    @Test
    fun validationRejectsInvalidGroupingAndUngroupedSorts() {
        val unknownAlias = sampleSpec().copy(groups = listOf(GroupSpec("missing", "id")))
        assertTrue(
            validate(unknownAlias, sampleSchema(), emptyList())
                .unwrapErr()
                .contains("unknown table alias"),
        )

        val missingOutput =
            sampleSpec().copy(groups = listOf(GroupSpec("t0", "id")), columns = emptyList())
        assertTrue(
            validate(missingOutput, sampleSchema(), emptyList())
                .unwrapErr()
                .contains("explicitly selected"),
        )

        val ungroupedOutput = sampleSpec().copy(groups = listOf(GroupSpec("t0", "name")))
        assertTrue(
            validate(ungroupedOutput, sampleSchema(), emptyList())
                .unwrapErr()
                .contains("must appear in GROUP BY"),
        )

        val ungroupedSort =
            sampleSpec()
                .copy(
                    groups = listOf(GroupSpec("t0", "id")),
                    sorts = listOf(SortSpec("t0", "name")),
                )
        assertTrue(
            validate(ungroupedSort, sampleSchema(), emptyList())
                .unwrapErr()
                .contains("Sort column"),
        )

        val duplicate =
            sampleSpec().copy(groups = listOf(GroupSpec("t0", "id"), GroupSpec("t0", "id")))
        assertTrue(
            validate(duplicate, sampleSchema(), emptyList()).unwrapErr().contains("duplicated"),
        )
    }

    @Test
    fun dialectValidationRejectsNonComparableGroupAndSortTypes() {
        val jsonColumn =
            ColumnInfo(
                name = "payload",
                dataType = "json",
                nullable = true,
                isIndexed = false,
                category = ColumnCategory.Json,
            )
        val users = sampleSchema().tables.first()
        val schema =
            sampleSchema().copy(tables = listOf(users.copy(columns = users.columns + jsonColumn)))
        val grouped =
            sampleSpec()
                .copy(
                    columns = listOf(ColumnSel("t0", "payload")),
                    groups = listOf(GroupSpec("t0", "payload")),
                )
        val sorted = sampleSpec().copy(sorts = listOf(SortSpec("t0", "payload")))

        assertTrue(
            validate(grouped, schema, emptyList(), Dialect.Postgres)
                .unwrapErr()
                .contains("cannot be grouped by PostgreSQL"),
        )
        assertTrue(
            validate(sorted, schema, emptyList(), Dialect.Postgres)
                .unwrapErr()
                .contains("cannot be sorted by PostgreSQL"),
        )
        val notes =
            jsonColumn.copy(
                name = "notes",
                dataType = "LONG VARCHAR",
                category = ColumnCategory.Text,
            )
        val db2Schema =
            sampleSchema().copy(tables = listOf(users.copy(columns = users.columns + notes)))
        val db2Grouped =
            sampleSpec()
                .copy(
                    columns = listOf(ColumnSel("t0", "notes")),
                    groups = listOf(GroupSpec("t0", "notes")),
                )
        assertTrue(
            validate(db2Grouped, db2Schema, emptyList(), Dialect.Db2)
                .unwrapErr()
                .contains("cannot be grouped by Db2"),
        )
        assertTrue(supportsGroupingAndSorting("jsonb", Dialect.Postgres))
        assertFalse(supportsGroupingAndSorting("CLOB", Dialect.Oracle))
        assertFalse(supportsGroupingAndSorting("ntext", Dialect.Mssql))
        assertFalse(supportsGroupingAndSorting("LONG VARCHAR", Dialect.Db2))
        assertFalse(supportsGroupingAndSorting("long vargraphic", Dialect.Db2))
        assertFalse(supportsGroupingAndSorting("LONGVAR", Dialect.Db2))
        assertFalse(supportsGroupingAndSorting("LONGVARG", Dialect.Db2))
    }

    @Test
    fun olderSerializedQueryWithoutSortsOrGroupsUsesEmptyDefaults() {
        val decoded =
            com.safedb.model.SafeDbJson.lenient.decodeFromString<QuerySpec>(
                """{"tables":[],"columns":[],"joins":[],"filters":{"children":[]},"limit":100}""",
            )

        assertTrue(decoded.sorts.isEmpty())
        assertTrue(decoded.groups.isEmpty())
        assertFalse(decoded.distinct)
        assertEquals(100, decoded.limit)
        assertFalse(decoded.uncapped)
    }

    @Test
    fun postgresCompilesMaxIntLimitWithoutAddingOne() {
        val spec = twoTableSpec().copy(limit = Int.MAX_VALUE)
        val compiled = compileValidated(validatedQuery(spec), Dialect.Postgres).unwrap()
        assertFalse(spec.uncapped)
        assertTrue(compiled.sql.endsWith("LIMIT 2147483647"))
        assertFalse(compiled.sql.contains("2147483648"))
    }

    @Test
    fun uncappedCompilesWithoutRowLimitClause() {
        val spec = twoTableSpec().copy(limit = 50, uncapped = true)
        for (dialect in Dialect.entries) {
            val sql = compileValidated(validatedQuery(spec), dialect).unwrap().sql
            assertFalse(sql.contains("LIMIT"), sql)
            assertFalse(sql.contains("TOP "), sql)
            assertFalse(sql.contains("FETCH FIRST"), sql)
        }
    }

    @Test
    fun twoTableQueryCompilesExactSqlAcrossDialects() {
        val validated = validatedQuery(twoTableSpec())
        val expectedSql =
            mapOf(
                Dialect.Postgres to
                    """
                    SELECT "t0"."id" AS "t0__id"
                    FROM "public"."products" AS "t0"
                    INNER JOIN "public"."categories" AS "t1" ON "t0"."category_id" = "t1"."id"
                    WHERE "t0"."name" = $1 AND "t0"."deleted_at" IS NULL
                    LIMIT 51
                    """
                        .trimIndent(),
                Dialect.MySql to
                    """
                    SELECT `t0`.`id` AS `t0__id`
                    FROM `public`.`products` AS `t0`
                    INNER JOIN `public`.`categories` AS `t1` ON `t0`.`category_id` = `t1`.`id`
                    WHERE `t0`.`name` = ? AND `t0`.`deleted_at` IS NULL
                    LIMIT 51
                    """
                        .trimIndent(),
                Dialect.Mssql to
                    """
                    SELECT TOP 51 [t0].[id] AS [t0__id]
                    FROM [public].[products] AS [t0]
                    INNER JOIN [public].[categories] AS [t1] ON [t0].[category_id] = [t1].[id]
                    WHERE [t0].[name] = @P1 AND [t0].[deleted_at] IS NULL
                    """
                        .trimIndent(),
                Dialect.Oracle to
                    """
                    SELECT "t0"."id" AS "t0__id"
                    FROM "public"."products" "t0"
                    INNER JOIN "public"."categories" "t1" ON "t0"."category_id" = "t1"."id"
                    WHERE "t0"."name" = :1 AND "t0"."deleted_at" IS NULL
                    FETCH FIRST 51 ROWS ONLY
                    """
                        .trimIndent(),
                Dialect.Db2 to
                    """
                    SELECT "t0"."id" AS "t0__id"
                    FROM "public"."products" AS "t0"
                    INNER JOIN "public"."categories" AS "t1" ON "t0"."category_id" = "t1"."id"
                    WHERE "t0"."name" = ? AND "t0"."deleted_at" IS NULL
                    FETCH FIRST 51 ROWS ONLY
                    """
                        .trimIndent(),
            )

        for ((dialect, sql) in expectedSql) {
            val compiled = compileValidated(validated, dialect).unwrap()
            assertEquals(sql, compiled.sql)
            assertEquals(1, compiled.params.size)
        }
    }

    @Test
    fun emptyColumnsExpandToEveryColumnWithResultAliases() {
        val spec =
            twoTableSpec()
                .copy(
                    columns = emptyList(),
                    joins = emptyList(),
                    tables = listOf(twoTableSpec().tables[0]),
                    filters =
                        FilterGroup(
                            id = "g0",
                            connector = GroupConnector.And,
                            children = emptyList(),
                        ),
                )
        val compiled = compileValidated(validatedQuery(spec), Dialect.Postgres).unwrap()

        val projection =
            sampleSchema()
                .tables
                .first { it.name == "products" }
                .columns
                .joinToString(", ") { "\"t0\".\"${it.name}\" AS \"t0__${it.name}\"" }
        assertTrue(compiled.sql.startsWith("SELECT $projection\n"), compiled.sql)
        assertFalse(compiled.sql.contains("*"))
    }

    @Test
    fun nestedGroupsEmitParens() {
        val spec =
            QuerySpec(
                tables = listOf(TableRef(schema = "public", name = "products", alias = "t0")),
                columns = listOf(ColumnSel(tableAlias = "t0", column = "id")),
                joins = emptyList(),
                filters =
                    FilterGroup(
                        id = "g0",
                        connector = GroupConnector.And,
                        children =
                            listOf(
                                FilterNode.Group(
                                    FilterGroup(
                                        id = "g1",
                                        connector = GroupConnector.Or,
                                        children =
                                            listOf(
                                                FilterNode.Leaf(
                                                    FilterSpec(
                                                        id = "l0",
                                                        tableAlias = "t0",
                                                        column = "id",
                                                        op = FilterOp.Eq,
                                                        value =
                                                            FilterValue.Single(
                                                                lit(LiteralKind.Int, "1"),
                                                            ),
                                                    ),
                                                ),
                                                FilterNode.Leaf(
                                                    FilterSpec(
                                                        id = "l1",
                                                        tableAlias = "t0",
                                                        column = "id",
                                                        op = FilterOp.Eq,
                                                        value =
                                                            FilterValue.Single(
                                                                lit(LiteralKind.Int, "2"),
                                                            ),
                                                    ),
                                                ),
                                            ),
                                    ),
                                ),
                            ),
                    ),
                limit = 100,
                schemaVersion = CURRENT_SCHEMA_VERSION,
            )
        val compiled = compileValidated(validatedQuery(spec), Dialect.Postgres).unwrap()
        assertTrue(compiled.sql.contains("WHERE (\"t0\".\"id\" = \$1 OR \"t0\".\"id\" = \$2)"))
        assertEquals(2, compiled.params.size)
    }

    @Test
    fun inCompilesMultiplePlaceholders() {
        val spec =
            QuerySpec(
                tables = listOf(TableRef(schema = "public", name = "products", alias = "t0")),
                columns = listOf(ColumnSel(tableAlias = "t0", column = "id")),
                joins = emptyList(),
                filters =
                    FilterGroup(
                        id = "g0",
                        connector = GroupConnector.And,
                        children =
                            listOf(
                                FilterNode.Leaf(
                                    FilterSpec(
                                        id = "l0",
                                        tableAlias = "t0",
                                        column = "id",
                                        op = FilterOp.In,
                                        value =
                                            FilterValue.ListValue(
                                                listOf(
                                                    lit(LiteralKind.Int, "1"),
                                                    lit(LiteralKind.Int, "2"),
                                                    lit(LiteralKind.Int, "3"),
                                                ),
                                            ),
                                    ),
                                ),
                            ),
                    ),
                limit = 100,
                schemaVersion = CURRENT_SCHEMA_VERSION,
            )
        val compiled = compileValidated(validatedQuery(spec), Dialect.Postgres).unwrap()
        assertTrue(compiled.sql.contains("\"t0\".\"id\" IN (\$1, \$2, \$3)"))
        assertEquals(3, compiled.params.size)
    }

    @Test
    fun notInCompiles() {
        val spec =
            QuerySpec(
                tables = listOf(TableRef(schema = "public", name = "products", alias = "t0")),
                columns = listOf(ColumnSel(tableAlias = "t0", column = "id")),
                joins = emptyList(),
                filters =
                    FilterGroup(
                        id = "g0",
                        connector = GroupConnector.And,
                        children =
                            listOf(
                                FilterNode.Leaf(
                                    FilterSpec(
                                        id = "l0",
                                        tableAlias = "t0",
                                        column = "id",
                                        op = FilterOp.NotIn,
                                        value =
                                            FilterValue.ListValue(
                                                listOf(
                                                    lit(LiteralKind.Int, "4"),
                                                    lit(LiteralKind.Int, "5"),
                                                ),
                                            ),
                                    ),
                                ),
                            ),
                    ),
                limit = 100,
                schemaVersion = CURRENT_SCHEMA_VERSION,
            )
        val compiled = compileValidated(validatedQuery(spec), Dialect.Postgres).unwrap()
        assertTrue(compiled.sql.contains("\"t0\".\"id\" NOT IN (\$1, \$2)"))
    }

    @Test
    fun betweenCompilesTwoPlaceholders() {
        val spec =
            QuerySpec(
                tables = listOf(TableRef(schema = "public", name = "products", alias = "t0")),
                columns = listOf(ColumnSel(tableAlias = "t0", column = "price")),
                joins = emptyList(),
                filters =
                    FilterGroup(
                        id = "g0",
                        connector = GroupConnector.And,
                        children =
                            listOf(
                                FilterNode.Leaf(
                                    FilterSpec(
                                        id = "l0",
                                        tableAlias = "t0",
                                        column = "price",
                                        op = FilterOp.Between,
                                        value =
                                            FilterValue.Pair(
                                                lit(LiteralKind.Int, "10"),
                                                lit(LiteralKind.Int, "100"),
                                            ),
                                    ),
                                ),
                            ),
                    ),
                limit = 100,
                schemaVersion = CURRENT_SCHEMA_VERSION,
            )
        val compiled = compileValidated(validatedQuery(spec), Dialect.Postgres).unwrap()
        assertTrue(compiled.sql.contains("\"t0\".\"price\" BETWEEN \$1 AND \$2"))
        assertEquals(2, compiled.params.size)
    }

    @Test
    fun runQueryCoreTruncatesResultsToLimit() = runBlocking {
        val def = sampleConnection("c1")
        val spec = sampleSpec().copy(limit = 1)
        val runner =
            MockRunner(
                explainResult = availablePlan(0.0),
                execute =
                    Outcome.ok(
                        QueryResult(
                            columns = emptyList(),
                            rows = listOf(emptyList(), emptyList(), emptyList()),
                            rowCount = 3,
                            truncated = false,
                            warnings = listOf("adapter warning"),
                        ),
                    ),
            )

        val result =
            when (val outcome = runQueryCore(runner, def, spec, sampleSchema(), sampleSettings())) {
                is QueryCoreOutcome.Success -> outcome.result
                is QueryCoreOutcome.Failure -> error(outcome.error.message)
            }

        assertEquals(1, result.rowCount)
        assertTrue(result.truncated)
        assertEquals(listOf("adapter warning"), result.warnings)
    }

    @Test
    fun runQueryCoreUncappedKeepsRowsWhenAdapterDidNotTruncate() = runBlocking {
        val def = sampleConnection("c1")
        val spec = sampleSpec().copy(limit = 1, uncapped = true)
        val runner =
            MockRunner(
                explainResult = availablePlan(0.0),
                execute =
                    Outcome.ok(
                        QueryResult(
                            columns = emptyList(),
                            rows = listOf(emptyList(), emptyList(), emptyList()),
                            rowCount = 3,
                            truncated = false,
                            warnings = listOf("adapter warning"),
                        ),
                    ),
            )

        val result =
            when (val outcome = runQueryCore(runner, def, spec, sampleSchema(), sampleSettings())) {
                is QueryCoreOutcome.Success -> outcome.result
                is QueryCoreOutcome.Failure -> error(outcome.error.message)
            }

        assertEquals(3, result.rowCount)
        assertEquals(3, result.rows.size)
        assertFalse(result.truncated)
        assertTrue(result.warnings.any { it.contains("useful for reporting") })
        assertTrue(result.warnings.contains("adapter warning"))
    }

    @Test
    fun runQueryCoreUncappedPreservesAdapterTruncation() = runBlocking {
        val def = sampleConnection("c1")
        val spec = sampleSpec().copy(limit = 1, uncapped = true)
        val runner =
            MockRunner(
                explainResult = availablePlan(0.0),
                execute =
                    Outcome.ok(
                        QueryResult(
                            columns = emptyList(),
                            rows = listOf(emptyList(), emptyList(), emptyList()),
                            rowCount = 3,
                            truncated = true,
                            warnings = listOf("adapter warning"),
                        ),
                    ),
            )

        val result =
            when (val outcome = runQueryCore(runner, def, spec, sampleSchema(), sampleSettings())) {
                is QueryCoreOutcome.Success -> outcome.result
                is QueryCoreOutcome.Failure -> error(outcome.error.message)
            }

        assertEquals(3, result.rowCount)
        assertEquals(3, result.rows.size)
        assertTrue(result.truncated)
        assertTrue(result.warnings.any { it.contains("useful for reporting") })
        assertTrue(result.warnings.contains("adapter warning"))
    }

    @Test
    fun runQueryCoreSuccessCarriesNormalizedHistorySpec() = runBlocking {
        val def = sampleConnection("c1")
        val spec = sampleSpec().copy(limit = 20_000)
        val runner = MockRunner(explainResult = availablePlan(0.0))

        val success =
            when (val outcome = runQueryCore(runner, def, spec, sampleSchema(), sampleSettings())) {
                is QueryCoreOutcome.Success -> outcome
                is QueryCoreOutcome.Failure -> error(outcome.error.message)
            }

        assertEquals(20_000, success.historySpec.limit)
        assertEquals(20_000, spec.limit)
    }

    @Test
    fun runQueryCoreDoesNotUseRawPlannerCostAsRiskInput() = runBlocking {
        val def = sampleConnection("c1")
        val spec = sampleSpec()
        val settings = sampleSettings()
        val runner = MockRunner(explainResult = availablePlan(Double.MAX_VALUE))

        val success =
            when (val outcome = runQueryCore(runner, def, spec, sampleSchema(), settings)) {
                is QueryCoreOutcome.Success -> outcome
                is QueryCoreOutcome.Failure -> error(outcome.error.message)
            }

        assertEquals(100, success.historySpec.limit)
        assertEquals(Double.MAX_VALUE, success.riskEvaluation.optimizerCost)
        assertEquals(1, runner.executeCalls)
    }

    @Test
    fun runQueryCoreRiskGateCarriesNormalizedHistorySpec() = runBlocking {
        val def = sampleConnection("c1")
        val spec = textFilterSpec(FilterOp.Contains, "term").copy(limit = 20_000)
        val settings =
            sampleSettings().copy(queryRiskGate = com.safedb.model.QueryRiskGate.Cautious)
        val runner = MockRunner(explainResult = availablePlan(5.0))

        val failure =
            when (val outcome = runQueryCore(runner, def, spec, sampleSchema(), settings)) {
                is QueryCoreOutcome.Success -> error("expected failure")
                is QueryCoreOutcome.Failure -> outcome.error
            }

        assertTrue(failure.error is QueryError.RiskGate)
        assertEquals(20_000, failure.historySpec?.limit)
    }

    @Test
    fun resultCellTextTruncatesOnUtf8ByteBoundary() {
        val value = "a".repeat(com.safedb.model.MAX_CELL_BYTES - 1) + "é"
        val cell = ResultCell.text(value) as ResultCell.TextCell

        assertTrue(cell.value.truncated)
        assertEquals(
            com.safedb.model.MAX_CELL_BYTES - 1,
            cell.value.text.toByteArray(Charsets.UTF_8).size,
        )
        assertTrue(cell.value.text.endsWith("a"))
    }

    @Test
    fun queryResultCapsAggregatePayloadAndReportsBothTruncationCauses() {
        val cell = ResultCell.text("x".repeat(com.safedb.model.MAX_CELL_BYTES + 1))
        val rows = List(11) { listOf(cell) }

        val result = QueryResult.fromRows(listOf(ResultColumn.of("payload", "text")), rows)

        assertTrue(result.truncated)
        assertTrue(result.rows.size in 1 until rows.size)
        assertEquals(result.rows.size, result.rowCount)
        assertEquals(
            listOf(
                "One or more cells exceeded ${com.safedb.model.MAX_CELL_BYTES} bytes and were truncated",
                "Result exceeded ${com.safedb.model.MAX_RESULT_BYTES} encoded bytes and was truncated",
            ),
            result.warnings,
        )
    }

    @Test
    fun queryResultKeepsNonFiniteFloatsInsideTheByteBudget() {
        val rows =
            listOf(
                listOf(ResultCell.float(1.0)),
                listOf(ResultCell.float(Double.NaN)),
                listOf(ResultCell.float(Double.POSITIVE_INFINITY)),
                listOf(ResultCell.float(Double.NEGATIVE_INFINITY)),
                listOf(ResultCell.float(2.0)),
            )

        val result = QueryResult.fromRows(listOf(ResultColumn.of("value", "float8")), rows)

        assertFalse(result.truncated)
        assertEquals(rows, result.rows)
        assertEquals(rows.size, result.rowCount)
        assertEquals(emptyList(), result.warnings)
    }

    @Test
    fun queryResultDropsAnOverBudgetFirstRow() {
        val cell = ResultCell.text("x".repeat(com.safedb.model.MAX_CELL_BYTES))
        val overflowing = List(10) { cell }
        val later = listOf(ResultCell.text("later"))

        val result =
            QueryResult.fromRows(
                listOf(ResultColumn.of("payload", "text")),
                listOf(overflowing, later),
            )

        assertTrue(result.truncated)
        assertEquals(0, result.rowCount)
        assertEquals(emptyList(), result.rows)
        assertEquals(
            listOf(
                "Result exceeded ${com.safedb.model.MAX_RESULT_BYTES} encoded bytes and was truncated",
            ),
            result.warnings,
        )
    }

    @Test
    fun queryResultIgnoresCellTruncationOnARejectedRow() {
        val kept = listOf(ResultCell.text("ok"))
        val filler = ResultCell.text("x".repeat(com.safedb.model.MAX_CELL_BYTES))
        val truncated = ResultCell.text("y".repeat(com.safedb.model.MAX_CELL_BYTES + 1))
        val rejected = List(9) { filler } + truncated

        val result =
            QueryResult.fromRows(
                listOf(ResultColumn.of("payload", "text")),
                listOf(kept, rejected),
            )

        assertTrue(result.truncated)
        assertEquals(1, result.rowCount)
        assertEquals(listOf(kept), result.rows)
        assertEquals(
            listOf(
                "Result exceeded ${com.safedb.model.MAX_RESULT_BYTES} encoded bytes and was truncated",
            ),
            result.warnings,
        )
    }

    @Test
    fun offsetDateTimeLiteralIsRejectedNotNormalized() {
        // Normalizing to UTC would compare a different wall-clock value than the database does
        // against a local timestamp column.
        for (input in listOf("2026-07-01T12:30:00-05:00", "2026-07-01T12:30:00Z")) {
            val result = parseDateTimeLiteral(input)
            assertTrue(result.isFailure, "expected rejection for $input")
            assertTrue(result.exceptionOrNull()!!.message!!.contains("offset"))
        }
        assertEquals(
            "2026-07-01T12:30",
            parseDateTimeLiteral("2026-07-01T12:30:00").getOrThrow().toString(),
        )
    }

    @Test
    fun dateTimeLiteralsAcceptDateOnlyAndSpaceSeparatedLocalValues() {
        assertEquals(
            "2025-01-01T00:00",
            parseDateTimeLiteral("2025-01-01").getOrThrow().toString(),
        )
        assertEquals(
            "2025-01-01T09:30",
            parseDateTimeLiteral("2025-01-01 09:30").getOrThrow().toString(),
        )
        assertEquals(
            "2025-01-01T09:30:05",
            parseDateTimeLiteral("2025-01-01 09:30:05").getOrThrow().toString(),
        )
        val failure = parseDateTimeLiteral("01/01/2025").exceptionOrNull()!!.message!!
        assertTrue(failure.contains("YYYY-MM-DD"))
        assertTrue(failure.contains("YYYY-MM-DD HH:MM"))
        assertTrue(failure.contains("YYYY-MM-DDTHH:MM"))
    }

    @Test
    fun validateFiltersRejectsOversizeTextBadTypedLiteralsBadNodeIdsAndMismatchedShapes() {
        val typedTable =
            TableInfo(
                schema = "public",
                name = "typed",
                columns =
                    listOf(
                        ColumnInfo("id", "int", nullable = false),
                        ColumnInfo("txt", "text", nullable = true),
                        ColumnInfo("flt", "double precision", nullable = true),
                        ColumnInfo("flag", "boolean", nullable = true),
                        ColumnInfo("d", "date", nullable = true),
                        ColumnInfo("ts", "timestamp", nullable = true),
                    ),
                indexes = emptyList(),
            )
        val typedSchema = Schema(listOf(typedTable))
        val baseSpec =
            sampleSpec()
                .copy(
                    tables = listOf(TableRef("public", "typed", "t0")),
                    columns = listOf(ColumnSel("t0", "id")),
                )

        fun runValidate(vararg nodes: FilterNode): String =
            validateQuery(
                    baseSpec.copy(
                        filters = FilterGroup("root", GroupConnector.And, nodes.toList()),
                    ),
                    typedSchema,
                    emptyList(),
                )
                .unwrapErr()

        assertTrue(
            runValidate(
                    FilterNode.Leaf(
                        leafOn(
                            "txt",
                            FilterOp.Eq,
                            FilterValue.Single(
                                lit(LiteralKind.Text, "x".repeat(MAX_TEXT_LITERAL_LEN + 1)),
                            ),
                        ),
                    ),
                )
                .contains("exceeds maximum length"),
        )
        assertTrue(
            runValidate(
                    FilterNode.Leaf(
                        leafOn(
                            "flt",
                            FilterOp.Eq,
                            FilterValue.Single(lit(LiteralKind.Decimal, "nanx")),
                        ),
                    ),
                )
                .contains("not a valid decimal"),
        )
        assertTrue(
            runValidate(
                    FilterNode.Leaf(
                        leafOn(
                            "flag",
                            FilterOp.Eq,
                            FilterValue.Single(lit(LiteralKind.Bool, "maybe")),
                        ),
                    ),
                )
                .contains("not a valid boolean"),
        )
        assertTrue(
            runValidate(
                    FilterNode.Leaf(
                        leafOn(
                            "d",
                            FilterOp.Eq,
                            FilterValue.Single(lit(LiteralKind.Date, "2025-99-99")),
                        ),
                    ),
                )
                .contains("for 't0.d'"),
        )
        assertTrue(
            runValidate(
                    FilterNode.Leaf(
                        leafOn(
                            "ts",
                            FilterOp.Eq,
                            FilterValue.Single(lit(LiteralKind.DateTime, "not-a-timestamp")),
                        ),
                    ),
                )
                .contains("for 't0.ts'"),
        )
        assertTrue(
            runValidate(
                    FilterNode.Leaf(
                        FilterSpec(
                            id = "  ",
                            tableAlias = "t0",
                            column = "id",
                            op = FilterOp.IsNull,
                        ),
                    ),
                )
                .contains("non-empty stable id"),
        )
        assertTrue(
            runValidate(
                    FilterNode.Leaf(FilterSpec("dup", "t0", "id", FilterOp.IsNull)),
                    FilterNode.Leaf(FilterSpec("dup", "t0", "id", FilterOp.IsNotNull)),
                )
                .contains("Duplicate filter node id"),
        )
        assertTrue(
            runValidate(
                    FilterNode.Leaf(
                        leafOn(
                            "id",
                            FilterOp.IsNull,
                            FilterValue.Single(lit(LiteralKind.Int, "1")),
                        ),
                    ),
                )
                .contains("should not have a value"),
        )
        assertTrue(
            runValidate(
                    FilterNode.Leaf(
                        leafOn(
                            "id",
                            FilterOp.Eq,
                            FilterValue.ListValue(listOf(lit(LiteralKind.Int, "1"))),
                        ),
                    ),
                )
                .contains("expects a single value"),
        )
        assertTrue(
            runValidate(
                    FilterNode.Leaf(
                        leafOn(
                            "id",
                            FilterOp.In,
                            FilterValue.Single(lit(LiteralKind.Int, "1")),
                        ),
                    ),
                )
                .contains("expects a list of values"),
        )
        assertTrue(
            runValidate(
                    FilterNode.Leaf(
                        leafOn(
                            "id",
                            FilterOp.Between,
                            FilterValue.Single(lit(LiteralKind.Int, "1")),
                        ),
                    ),
                )
                .contains("expects a range (from/to)"),
        )
    }

    @Test
    fun checkJoinConnectivityAcceptsReverseDirectionJoin() {
        val spec =
            QuerySpec(
                tables =
                    listOf(
                        TableRef("public", "users", "t0"),
                        TableRef("public", "categories", "t1"),
                    ),
                columns = listOf(ColumnSel("t0", "id")),
                joins = listOf(JoinSpec("t1", "id", "t0", "category_id")),
                filters = FilterGroup.empty(),
                limit = 100,
                schemaVersion = CURRENT_SCHEMA_VERSION,
            )
        assertTrue(checkJoinConnectivity(spec))
    }

    private fun sampleConnection(id: String) =
        ConnectionDef(
            id = id,
            name = "Conn $id",
            dialect = Dialect.Postgres,
            host = "localhost",
            port = 5432,
            database = "demo",
            username = "user",
        )

    private fun sampleSettings() = Settings(blockedSchemas = emptyList())

    private fun sampleSchema() =
        Schema(
            tables =
                listOf(
                    TableInfo(
                        schema = "public",
                        name = "users",
                        columns =
                            listOf(
                                ColumnInfo(
                                    name = "id",
                                    dataType = "int",
                                    nullable = false,
                                    isIndexed = true,
                                    joinEligible = true,
                                    category = ColumnCategory.Integer,
                                ),
                                ColumnInfo(
                                    name = "name",
                                    dataType = "text",
                                    nullable = true,
                                    isIndexed = false,
                                    joinEligible = false,
                                    category = ColumnCategory.Text,
                                ),
                                ColumnInfo(
                                    name = "category_id",
                                    dataType = "int",
                                    nullable = true,
                                    isIndexed = true,
                                    joinEligible = true,
                                    category = ColumnCategory.Integer,
                                ),
                            ),
                        indexes =
                            listOf(
                                IndexInfo(
                                    name = "users_pkey",
                                    columns = listOf("id"),
                                    supportsEquality = true,
                                    isUnique = true,
                                    isPrimary = true,
                                ),
                                IndexInfo(
                                    name = "users_category_id_idx",
                                    columns = listOf("category_id"),
                                    supportsEquality = true,
                                    isUnique = false,
                                    isPrimary = false,
                                ),
                            ),
                    ),
                    TableInfo(
                        schema = "public",
                        name = "categories",
                        columns =
                            listOf(
                                ColumnInfo(
                                    name = "id",
                                    dataType = "int",
                                    nullable = false,
                                    isIndexed = true,
                                    joinEligible = true,
                                    category = ColumnCategory.Integer,
                                ),
                                ColumnInfo(
                                    name = "name",
                                    dataType = "text",
                                    nullable = true,
                                    isIndexed = false,
                                    joinEligible = false,
                                    category = ColumnCategory.Text,
                                ),
                            ),
                        indexes =
                            listOf(
                                IndexInfo(
                                    name = "categories_pkey",
                                    columns = listOf("id"),
                                    supportsEquality = true,
                                    isUnique = true,
                                    isPrimary = true,
                                ),
                            ),
                    ),
                    TableInfo(
                        schema = "public",
                        name = "products",
                        columns =
                            listOf(
                                ColumnInfo(
                                    name = "id",
                                    dataType = "int",
                                    nullable = false,
                                    isIndexed = true,
                                    joinEligible = true,
                                    category = ColumnCategory.Integer,
                                ),
                                ColumnInfo(
                                    name = "name",
                                    dataType = "text",
                                    nullable = true,
                                    isIndexed = false,
                                    joinEligible = false,
                                    category = ColumnCategory.Text,
                                ),
                                ColumnInfo(
                                    name = "category_id",
                                    dataType = "int",
                                    nullable = true,
                                    isIndexed = true,
                                    joinEligible = true,
                                    category = ColumnCategory.Integer,
                                ),
                                ColumnInfo(
                                    name = "price",
                                    dataType = "int",
                                    nullable = true,
                                    isIndexed = false,
                                    joinEligible = false,
                                    category = ColumnCategory.Integer,
                                ),
                                ColumnInfo(
                                    name = "deleted_at",
                                    dataType = "timestamp",
                                    nullable = true,
                                    isIndexed = false,
                                    joinEligible = false,
                                    category = ColumnCategory.DateTime,
                                ),
                            ),
                        indexes =
                            listOf(
                                IndexInfo(
                                    name = "products_pkey",
                                    columns = listOf("id"),
                                    supportsEquality = true,
                                    isUnique = true,
                                    isPrimary = true,
                                ),
                                IndexInfo(
                                    name = "products_category_id_idx",
                                    columns = listOf("category_id"),
                                    supportsEquality = true,
                                ),
                            ),
                    ),
                ),
        )

    private fun validatedQuery(spec: QuerySpec, schema: Schema = sampleSchema()): ValidatedQuery =
        validateQuery(spec, schema, emptyList()).unwrap().first

    // Compilation-failure cases carry values validation rejects, so they bypass validateQuery.
    private fun handValidated(spec: QuerySpec): ValidatedQuery =
        ValidatedQuery(
            spec,
            spec.columns.map {
                ValidatedColumn(it.tableAlias, it.column, "${it.tableAlias}__${it.column}")
            },
        )

    private fun sampleSpec() =
        QuerySpec(
            tables = listOf(TableRef(schema = "public", name = "users", alias = "t0")),
            columns = listOf(ColumnSel(tableAlias = "t0", column = "id")),
            joins = emptyList(),
            filters = FilterGroup.empty(),
            limit = 100,
            schemaVersion = CURRENT_SCHEMA_VERSION,
        )

    private fun textFilterSpec(op: FilterOp, value: String): QuerySpec =
        sampleSpec()
            .copy(
                filters =
                    FilterGroup(
                        id = "g0",
                        children =
                            listOf(
                                FilterNode.Leaf(
                                    FilterSpec(
                                        id = "text-pattern",
                                        tableAlias = "t0",
                                        column = "name",
                                        op = op,
                                        value =
                                            FilterValue.Single(
                                                FilterLiteral(LiteralKind.Text, value),
                                            ),
                                    ),
                                ),
                            ),
                    ),
            )

    private fun lit(kind: LiteralKind, text: String) = FilterLiteral(kind = kind, text = text)

    private fun leaf(op: FilterOp, value: FilterValue?) =
        FilterSpec(
            id = java.util.UUID.randomUUID().toString(),
            tableAlias = "t0",
            column = "id",
            op = op,
            value = value,
        )

    private fun leafOn(column: String, op: FilterOp, value: FilterValue?) =
        FilterSpec(
            id = java.util.UUID.randomUUID().toString(),
            tableAlias = "t0",
            column = column,
            op = op,
            value = value,
        )

    private fun twoTableSpec() =
        QuerySpec(
            tables =
                listOf(
                    TableRef(schema = "public", name = "products", alias = "t0"),
                    TableRef(schema = "public", name = "categories", alias = "t1"),
                ),
            columns = listOf(ColumnSel(tableAlias = "t0", column = "id")),
            joins =
                listOf(
                    JoinSpec(
                        leftAlias = "t0",
                        leftColumn = "category_id",
                        rightAlias = "t1",
                        rightColumn = "id",
                    ),
                ),
            filters =
                FilterGroup(
                    id = "g0",
                    connector = GroupConnector.And,
                    children =
                        listOf(
                            FilterNode.Leaf(
                                FilterSpec(
                                    id = "l0",
                                    tableAlias = "t0",
                                    column = "name",
                                    op = FilterOp.Eq,
                                    value = FilterValue.Single(lit(LiteralKind.Text, "widget")),
                                ),
                            ),
                            FilterNode.Leaf(
                                FilterSpec(
                                    id = "l1",
                                    tableAlias = "t0",
                                    column = "deleted_at",
                                    op = FilterOp.IsNull,
                                ),
                            ),
                        ),
                ),
            limit = 50,
            schemaVersion = CURRENT_SCHEMA_VERSION,
        )

    private fun buildDeepFilterGroup(levels: Int): FilterGroup {
        var current =
            FilterGroup(
                id = "g-${levels - 1}",
                connector = GroupConnector.And,
                children = emptyList(),
            )
        for (i in levels - 2 downTo 0) {
            current =
                FilterGroup(
                    id = "g-$i",
                    connector = GroupConnector.And,
                    children = listOf(FilterNode.Group(current)),
                )
        }
        return current
    }

    private class MockRunner(
        private var explainResult: ExplainResult = availablePlan(0.0),
        private var execute: Outcome<QueryResult> =
            Outcome.ok(
                QueryResult(
                    columns = emptyList(),
                    rows = emptyList(),
                    rowCount = 0,
                    truncated = false,
                    warnings = emptyList(),
                ),
            ),
    ) : QueryRunner {
        var executeCalls = 0

        override suspend fun explain(compiled: CompiledQuery, timeoutMs: Int): ExplainResult =
            explainResult

        override suspend fun executeQuery(
            compiled: CompiledQuery,
            timeoutMs: Int,
        ): Outcome<QueryResult> {
            executeCalls++
            return execute
        }
    }
}

private fun availablePlan(cost: Double): ExplainResult =
    ExplainResult.Available(NormalizedQueryPlan(rawOptimizerCost = cost))

private fun <T> Outcome<T>.unwrap(): T =
    when (this) {
        is Outcome.Ok -> value
        is Outcome.Err -> throw AssertionError("expected Ok, got Err: $message")
    }

private fun <T> Outcome<T>.unwrapErr(): String =
    when (this) {
        is Outcome.Err -> message
        is Outcome.Ok -> throw AssertionError("expected Err, got Ok")
    }

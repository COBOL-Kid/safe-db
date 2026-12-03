package com.safedb.adapter

import com.safedb.model.CompiledQuery
import com.safedb.model.Dialect
import com.safedb.model.EvidenceConfidence
import com.safedb.model.ExplainResult
import com.safedb.model.IndexCapabilities
import com.safedb.model.QueryResult
import com.safedb.model.Schema
import com.safedb.model.SortDirection
import com.zaxxer.hikari.HikariDataSource
import java.util.UUID

internal fun oracleEncodeConnectQueryValue(value: String): String =
    buildString(value.length) {
        for (byte in value.toByteArray()) {
            val ch = byte.toInt().toChar()
            if (isSafeOracleConnectChar(ch)) append(ch) else append("%${"%02X".format(byte)}")
        }
    }

private fun isSafeOracleConnectChar(ch: Char): Boolean = ch.isLetterOrDigit() || ch in "-_./"

private fun isOracleConnectChar(ch: Char): Boolean =
    ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '.' || ch == '-' || ch == '_'

private fun isOracleIpv6Host(field: String): Boolean {
    val candidate =
        if (field.startsWith('[') && field.endsWith(']')) {
            field.substring(1, field.length - 1)
        } else {
            field
        }
    return ':' in candidate &&
        candidate.all {
            it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.'
        }
}

internal fun oracleValidateConnectField(
    field: String,
    label: String,
    allowIpv6: Boolean = label.equals("Host", ignoreCase = true),
): Result<Unit> {
    if (field.isEmpty()) return Result.failure(IllegalArgumentException("$label must not be empty"))
    if (allowIpv6 && isOracleIpv6Host(field)) return Result.success(Unit)
    if (field.any { !isOracleConnectChar(it) }) {
        return Result.failure(IllegalArgumentException("$label contains invalid characters"))
    }
    return Result.success(Unit)
}

object OracleAdapter {
    private val blockedOwners =
        setOf(
            "SYS",
            "SYSTEM",
            "OUTLN",
            "DBSNMP",
            "APPQOSSYS",
            "DBSFWUSER",
            "ORACLE_OCM",
            "ANONYMOUS",
            $$"XS$NULL",
            "GSMADMIN_INTERNAL",
            "AUDSYS",
            "DVSYS",
            "LBACSYS",
            "REMOTE_SCHEDULER_AGENT",
            "WMSYS",
            "XDB",
            "CTXSYS",
            "ORDSYS",
            "ORDPLUGINS",
            "SI_INFORMTN_SCHEMA",
            "MDSYS",
            "OLAPSYS",
            "MDDATA",
            "SPATIAL_WFS_ADMIN_USR",
            "SPATIAL_CSW_ADMIN_USR",
            "SYSMAN",
            "APEX_030200",
            "FLOWS_FILES",
            "APEX_PUBLIC_USER",
            "ORDDATA",
            "APEX_040000",
            "APEX_040200",
        )

    fun encodeConnectQueryValue(value: String): String = oracleEncodeConnectQueryValue(value)

    fun validateConnectField(field: String, label: String): Result<Unit> =
        oracleValidateConnectField(field, label)

    fun test(dataSource: HikariDataSource): String =
        probeVersion(dataSource, $$"SELECT banner FROM v$version WHERE banner LIKE 'Oracle%'")

    fun introspect(dataSource: HikariDataSource): Schema {
        dataSource.connection.use { conn ->
            val blocked = blockedOwners.joinToString(",") { "'$it'" }
            val tables =
                conn.metadataRows(
                    "SELECT owner, table_name FROM all_tables WHERE owner NOT IN ($blocked) ORDER BY owner, table_name",
                ) { rs ->
                    MetadataTableKey(readString(rs, "owner"), readString(rs, "table_name"))
                }
            val columns =
                conn.metadataRows(
                    "SELECT owner, table_name, column_name, data_type, nullable FROM all_tab_columns " +
                        "WHERE owner NOT IN ($blocked) ORDER BY owner, table_name, column_id",
                ) { rs ->
                    columnRow(
                        rs,
                        schemaLabel = "owner",
                        nullableLabel = "nullable",
                        nullableValue = "Y",
                    )
                }
            val indexes =
                conn.metadataRows(
                    """
                SELECT aic.table_owner, aic.table_name, aic.index_name, aic.column_name, aic.descend,
                       aie.column_expression,
                       CASE WHEN ai.uniqueness = 'UNIQUE' THEN 1 ELSE 0 END AS is_unique,
                       CASE WHEN aic.index_name LIKE 'SYS_%' AND ai.uniqueness = 'UNIQUE' THEN 1 ELSE 0 END AS is_primary
                FROM all_ind_columns aic
                JOIN all_indexes ai ON aic.index_owner = ai.owner AND aic.index_name = ai.index_name
                LEFT JOIN all_ind_expressions aie
                  ON aie.index_owner = aic.index_owner
                 AND aie.index_name = aic.index_name
                 AND aie.table_owner = aic.table_owner
                 AND aie.table_name = aic.table_name
                 AND aie.column_position = aic.column_position
                WHERE aic.table_owner NOT IN ($blocked)
                ORDER BY aic.table_owner, aic.table_name, ai.uniqueness DESC, aic.index_name, aic.column_position
                """
                        .trimIndent(),
                ) { rs ->
                    MetadataIndex(
                        MetadataTableKey(
                            readString(rs, "table_owner"),
                            readString(rs, "table_name"),
                        ),
                        readString(rs, "index_name"),
                        readString(rs, "column_name").takeIf {
                            rs.getString("column_expression") == null
                        },
                        "NORMAL",
                        true,
                        rs.getInt("is_unique") == 1,
                        rs.getInt("is_primary") == 1,
                        direction =
                            when (readString(rs, "descend")) {
                                "ASC" -> SortDirection.Asc
                                "DESC" -> SortDirection.Desc
                                else -> null
                            },
                        capabilities =
                            IndexCapabilities(
                                equality = true,
                                ordering = true,
                                specializedText = null,
                                expressionKeys = true,
                                partialPredicate = false,
                                includedColumns = false,
                            ),
                        partial = false,
                        expression = rs.getString("column_expression") != null,
                    )
                }
            val foreignKeys =
                conn.metadataRows(
                    """
                SELECT child.owner AS table_schema, child.table_name, child.constraint_name,
                       child_cols.column_name, parent.owner AS referenced_schema,
                       parent.table_name AS referenced_table, parent_cols.column_name AS referenced_column
                FROM all_constraints child
                JOIN all_cons_columns child_cols ON child.owner = child_cols.owner AND child.constraint_name = child_cols.constraint_name
                JOIN all_constraints parent ON child.r_owner = parent.owner AND child.r_constraint_name = parent.constraint_name
                JOIN all_cons_columns parent_cols ON parent.owner = parent_cols.owner
                  AND parent.constraint_name = parent_cols.constraint_name AND parent_cols.position = child_cols.position
                WHERE child.constraint_type = 'R' AND child.owner NOT IN ($blocked)
                ORDER BY child.owner, child.table_name, child.constraint_name, child_cols.position
                """
                        .trimIndent(),
                ) { rs ->
                    foreignKeyRow(rs)
                }
            val tableSizes =
                conn.tableSizes(
                    "SELECT owner, table_name, num_rows FROM all_tables WHERE owner NOT IN ($blocked)",
                    rowEstimateLabel = "num_rows",
                    confidence = EvidenceConfidence.Low,
                    schemaLabel = "owner",
                )
            return assembleSchema(tables, columns, indexes, foreignKeys, tableSizes)
        }
    }

    fun executeQuery(
        dataSource: HikariDataSource,
        compiled: CompiledQuery,
        timeoutMs: Int,
    ): QueryResult =
        dataSource.connection.use { conn ->
            conn.createStatement().use { it.execute("SET TRANSACTION READ ONLY") }
            try {
                val result =
                    prepareStatement(conn, compiled, Dialect.Oracle).use { ps ->
                        ps.queryTimeout = jdbcQueryTimeoutSeconds(timeoutMs)
                        ps.executeQuery().use { rs ->
                            decodeQueryResult(rs, compiled.sql, Dialect.Oracle)
                        }
                    }
                // Close the cursor before COMMIT so a budget stop does not drain unread rows.
                conn.createStatement().use { it.execute("COMMIT") }
                result
            } catch (e: Exception) {
                runCatching { conn.createStatement().use { it.execute("ROLLBACK") } }
                throw e
            }
        }

    fun explain(
        dataSource: HikariDataSource,
        compiled: CompiledQuery,
        timeoutMs: Int,
    ): ExplainResult {
        // PLAN_TABLE statement IDs remain limited to 30 bytes on supported Oracle versions.
        val statementId = "safedb_${UUID.randomUUID().toString().replace("-", "").take(23)}"
        return dataSource.connection.use { conn ->
            val explainSql = "EXPLAIN PLAN SET STATEMENT_ID = '$statementId' FOR ${compiled.sql}"
            prepareStatement(conn, compiled.copy(sql = explainSql), Dialect.Oracle).use { ps ->
                ps.queryTimeout = jdbcQueryTimeoutSeconds(timeoutMs)
                ps.execute()
            }
            var cleanupFailure: Throwable? = null
            val planRows =
                try {
                    conn
                        .prepareStatement(
                            """
                            SELECT id, parent_id, operation, options, object_owner, object_name, object_alias, cardinality, cost
                                                    FROM plan_table WHERE statement_id = ? ORDER BY id
                            """
                                .trimIndent(),
                        )
                        .use { ps ->
                            ps.queryTimeout = jdbcQueryTimeoutSeconds(timeoutMs)
                            ps.setString(1, statementId)
                            ps.executeQuery().use { rs ->
                                buildList {
                                    while (rs.next()) {
                                        add(
                                            OraclePlanRow(
                                                id = rs.getInt(1),
                                                parentId =
                                                    rs.getObject(2)?.let { (it as Number).toInt() },
                                                operation = rs.getString(3).orEmpty(),
                                                options = rs.getString(4).orEmpty(),
                                                owner = rs.getString(5),
                                                objectName = rs.getString(6),
                                                alias =
                                                    rs.getString(7)
                                                        ?.substringBefore('@')
                                                        ?.trim('"'),
                                                rows =
                                                    rs.getObject(8)?.let {
                                                        (it as Number).toLong()
                                                    },
                                                cost =
                                                    rs.getObject(9)?.let {
                                                        (it as Number).toDouble()
                                                    },
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                } finally {
                    runCatching {
                        conn.prepareStatement("DELETE FROM plan_table WHERE statement_id = ?").use {
                            it.queryTimeout = jdbcQueryTimeoutSeconds(timeoutMs)
                            it.setString(1, statementId)
                            it.execute()
                        }
                    }
                        .onFailure { cleanupFailure = it }
                }
            if (cleanupFailure != null) {
                ExplainResult.Unavailable(
                    com.safedb.model.PlanUnavailableReason.CleanupFailure,
                    "Oracle PLAN_TABLE cleanup failed; plan evidence was discarded",
                )
            } else {
                val normalized = normalizeOraclePlan(planRows)
                if (normalized == null) {
                    ExplainResult.Unavailable(
                        com.safedb.model.PlanUnavailableReason.UnsupportedShape,
                        "Oracle PLAN_TABLE returned no plan rows",
                    )
                } else {
                    ExplainResult.Available(normalized)
                }
            }
        }
    }
}

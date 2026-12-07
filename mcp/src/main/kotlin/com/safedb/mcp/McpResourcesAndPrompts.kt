package com.safedb.mcp

import com.safedb.adapter.ConnectionFailedException
import com.safedb.model.InvalidConnectionException
import com.safedb.secrets.PasswordNotFoundException
import com.safedb.service.ConnectionNotFoundException
import com.safedb.service.SafeDbService
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.GetPromptResult
import io.modelcontextprotocol.kotlin.sdk.types.McpException
import io.modelcontextprotocol.kotlin.sdk.types.PromptArgument
import io.modelcontextprotocol.kotlin.sdk.types.PromptMessage
import io.modelcontextprotocol.kotlin.sdk.types.RPCError
import io.modelcontextprotocol.kotlin.sdk.types.ReadResourceResult
import io.modelcontextprotocol.kotlin.sdk.types.Role
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.TextResourceContents
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val CONNECTIONS_RESOURCE_URI = "safedb://connections"

internal const val CONNECTION_TABLES_RESOURCE_TEMPLATE =
    "safedb://connections/{connection_id}/tables"

internal const val RESULT_SUMMARY_RESOURCE_TEMPLATE = "safedb://results/{result_id}/summary"

internal const val EXPLORE_DATABASE_PROMPT = "explore-database"

internal const val ANALYZE_RESULT_PROMPT = "analyze-result"

private const val APPLICATION_JSON = "application/json"

private const val RESOURCE_CONNECTION_FAILED_CODE = -32003

internal fun registerMcpResourcesAndPrompts(
    server: Server,
    service: SafeDbService,
    schemaCache: SchemaCache,
    resultStore: ResultStore,
) {
    server.addResource(
        uri = CONNECTIONS_RESOURCE_URI,
        name = "connections",
        description = "Saved safe-db connections (no secrets)",
        mimeType = APPLICATION_JSON,
    ) { _ ->
        runMcpResource("Failed to list connections") {
            val page =
                paginateList(
                    service.listConnections().map { it.toSummary() },
                    offset = 0,
                    limit = LIST_MAX_LIMIT,
                )
            ReadResourceResult(
                contents =
                    listOf(
                        jsonResource(
                            CONNECTIONS_RESOURCE_URI,
                            toolJson.encodeToString(
                                ConnectionListResult(
                                    connections = page.items,
                                    totalCount = page.totalCount,
                                    truncated = page.truncated,
                                ),
                            ),
                        ),
                    ),
            )
        }
    }

    server.addResourceTemplate(
        uriTemplate = CONNECTION_TABLES_RESOURCE_TEMPLATE,
        name = "connection-tables",
        description = "Visible tables for a saved safe-db connection",
        mimeType = APPLICATION_JSON,
    ) { _, variables ->
        runMcpResource("Failed to read connection tables") {
            val connectionId =
                variables["connection_id"]?.takeIf { it.isNotBlank() }
                    ?: throw McpException(
                        RPCError.ErrorCode.RESOURCE_NOT_FOUND,
                        "Connection not found",
                    )
            val tables =
                visibleCatalog(service, schemaCache, connectionId, refresh = false).getOrElse {
                    throw McpException(
                        RPCError.ErrorCode.RESOURCE_NOT_FOUND,
                        "Connection not found",
                    )
                }
            val page =
                paginateList(
                    tables.map { it.toSummary() },
                    offset = 0,
                    limit = LIST_MAX_LIMIT,
                )
            ReadResourceResult(
                contents =
                    listOf(
                        jsonResource(
                            CONNECTION_TABLES_RESOURCE_TEMPLATE.replace(
                                "{connection_id}",
                                connectionId,
                            ),
                            toolJson.encodeToString(
                                TableListResult(
                                    tables = page.items,
                                    totalCount = page.totalCount,
                                    truncated = page.truncated,
                                ),
                            ),
                        ),
                    ),
            )
        }
    }

    server.addResourceTemplate(
        uriTemplate = RESULT_SUMMARY_RESOURCE_TEMPLATE,
        name = "result-summary",
        description = "Column summary of a fetched safe-db result sample",
        mimeType = APPLICATION_JSON,
    ) { _, variables ->
        runMcpResource("Failed to read result summary") {
            val resultId =
                variables["result_id"]?.takeIf { it.isNotBlank() }
                    ?: throw McpException(
                        RPCError.ErrorCode.RESOURCE_NOT_FOUND,
                        "Result not found",
                    )
            val entry =
                resultStore.getEntry(resultId)
                    ?: throw McpException(
                        RPCError.ErrorCode.RESOURCE_NOT_FOUND,
                        "Result not found",
                    )
            val summary = buildResultSummary(resultId, entry.result)
            ReadResourceResult(
                contents =
                    listOf(
                        jsonResource(
                            RESULT_SUMMARY_RESOURCE_TEMPLATE.replace("{result_id}", resultId),
                            toolJson.encodeToString(summary),
                        ),
                    ),
            )
        }
    }

    server.addPrompt(
        name = EXPLORE_DATABASE_PROMPT,
        description =
            "Guided workflow to inspect a connection's schema, discover join paths, assess " +
                "risk, and run a safe SELECT",
        arguments =
            listOf(
                PromptArgument(
                    name = "connection_id",
                    description = "Optional connection id from list_connections",
                    required = false,
                ),
            ),
    ) { request ->
        userWorkflowPrompt(
            description = "Explore a safe-db connection safely",
            value = request.arguments?.get("connection_id"),
            presentPrefix = { "Explore safe-db connection '$it'. " },
            missingPrefix =
                "Explore a safe-db connection. Start with list_connections to choose a " +
                    "connection_id. ",
            body =
                "Call list_tables with connection_id and note the schema names. Use " +
                    "describe_table for columns, indexes, and foreign keys. Use " +
                    "find_join_paths to discover indexed or foreign-key join paths. Use " +
                    "search_catalog when the table name is unknown. Then assess_query the " +
                    "intended SELECT and inspect the risk summary and confirmation reasons. " +
                    "Finally run_query with a bounded SELECT and page the sample with " +
                    "get_result_rows or summarize_result. Never send a password or " +
                    "connection URL.",
        )
    }

    server.addPrompt(
        name = ANALYZE_RESULT_PROMPT,
        description =
            "Guided workflow to summarize, pivot, filter, or export a fetched result_id " +
                "sample in memory",
        arguments =
            listOf(
                PromptArgument(
                    name = "result_id",
                    description = "result_id from a successful run_query receipt",
                    required = false,
                ),
            ),
    ) { request ->
        userWorkflowPrompt(
            description = "Analyze a fetched result sample in memory",
            value = request.arguments?.get("result_id"),
            presentPrefix = { "Analyze safe-db result '$it'. " },
            missingPrefix =
                "Analyze a safe-db result. Start with run_query to obtain a result_id. ",
            body =
                "Use summarize_result for column null counts, ranges, and distinct values. " +
                    "Use pivot_result to group and aggregate the sample, or " +
                    "filter_result_rows to filter, sort, and page it. Use apply_recipe with " +
                    "a recipe_id from list_recipes to apply a saved Explore layout. Use " +
                    "export_result to write the sample to CSV. Work from the in-memory " +
                    "sample and do not re-run the original query unless more rows are " +
                    "required.",
        )
    }
}

private fun userWorkflowPrompt(
    description: String,
    value: String?,
    presentPrefix: (String) -> String,
    missingPrefix: String,
    body: String,
): GetPromptResult {
    val resolved = value?.takeIf { it.isNotBlank() }
    return GetPromptResult(
        description = description,
        messages =
            listOf(
                PromptMessage(
                    Role.User,
                    TextContent(
                        text =
                            buildString {
                                if (resolved != null) {
                                    append(presentPrefix(resolved))
                                } else {
                                    append(missingPrefix)
                                }
                                append(body)
                            },
                    ),
                ),
            ),
    )
}

private suspend fun runMcpResource(
    fallback: String,
    block: suspend () -> ReadResourceResult,
): ReadResourceResult =
    try {
        block()
    } catch (error: CancellationException) {
        throw error
    } catch (error: McpException) {
        throw error
    } catch (_: ConnectionNotFoundException) {
        throw McpException(RPCError.ErrorCode.RESOURCE_NOT_FOUND, "Connection not found")
    } catch (error: InvalidConnectionException) {
        throw McpException(
            RESOURCE_CONNECTION_FAILED_CODE,
            error.message?.takeIf(String::isNotBlank) ?: fallback,
            buildJsonObject { put("error", "connection_failed") },
        )
    } catch (error: ConnectionFailedException) {
        throw McpException(
            RESOURCE_CONNECTION_FAILED_CODE,
            error.message ?: fallback,
            buildJsonObject { put("error", "connection_failed") },
        )
    } catch (error: PasswordNotFoundException) {
        throw McpException(
            RESOURCE_CONNECTION_FAILED_CODE,
            error.message ?: fallback,
            buildJsonObject { put("error", "connection_failed") },
        )
    } catch (error: Exception) {
        val className = error::class.simpleName ?: error.javaClass.name
        System.err.println("[safe-db-mcp] $fallback ($className)")
        throw McpException(RPCError.ErrorCode.INTERNAL_ERROR, fallback)
    }

private fun jsonResource(uri: String, text: String): TextResourceContents =
    TextResourceContents(text = text, uri = uri, mimeType = APPLICATION_JSON)

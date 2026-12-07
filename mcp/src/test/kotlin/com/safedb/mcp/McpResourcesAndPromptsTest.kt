package com.safedb.mcp

import com.safedb.adapter.ConnectionFailedException
import com.safedb.explore.ExploreConfig
import com.safedb.explore.ExploreMode
import com.safedb.explore.ExploreRecipe
import com.safedb.explore.PivotDimension
import com.safedb.explore.PivotMeasure
import com.safedb.model.ColumnInfo
import com.safedb.model.Dialect
import com.safedb.model.InvalidConnectionException
import com.safedb.model.Schema
import com.safedb.model.TableInfo
import com.safedb.secrets.PasswordNotFoundException
import com.safedb.service.ConnectionNotFoundException
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.types.GetPromptRequest
import io.modelcontextprotocol.kotlin.sdk.types.GetPromptRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.GetPromptResult
import io.modelcontextprotocol.kotlin.sdk.types.ListPromptsRequest
import io.modelcontextprotocol.kotlin.sdk.types.ListResourceTemplatesRequest
import io.modelcontextprotocol.kotlin.sdk.types.ListResourcesRequest
import io.modelcontextprotocol.kotlin.sdk.types.McpException
import io.modelcontextprotocol.kotlin.sdk.types.RPCError
import io.modelcontextprotocol.kotlin.sdk.types.ReadResourceRequest
import io.modelcontextprotocol.kotlin.sdk.types.ReadResourceRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.TextResourceContents
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class McpResourcesAndPromptsTest {
    @Test
    fun listsStaticResourcesAndTemplates() = runBlocking {
        val service = resourcesService()
        withTempMcpClient(service) { client ->
            val resources = client.listResources(ListResourcesRequest()).resources
            assertEquals(listOf(CONNECTIONS_RESOURCE_URI), resources.map { it.uri })
            assertEquals("connections", resources.single().name)
            assertEquals("application/json", resources.single().mimeType)

            val templates =
                client.listResourceTemplates(ListResourceTemplatesRequest()).resourceTemplates
            assertEquals(
                listOf(
                    CONNECTION_TABLES_RESOURCE_TEMPLATE,
                    RESULT_SUMMARY_RESOURCE_TEMPLATE,
                ),
                templates.map { it.uriTemplate },
            )
        }
    }

    @Test
    fun readsConnectionsAndConnectionTables() = runBlocking {
        val service = resourcesService()
        withTempMcpClient(service) { client ->
            val connectionsEnvelope =
                Json.parseToJsonElement(client.readText(CONNECTIONS_RESOURCE_URI)).jsonObject
            assertEquals("1", connectionsEnvelope.getValue("total_count").jsonPrimitive.content)
            assertEquals("false", connectionsEnvelope.getValue("truncated").jsonPrimitive.content)
            assertFalse(connectionsEnvelope.containsKey("next_offset"))
            val connections = connectionsEnvelope.getValue("connections").jsonArray
            assertEquals(1, connections.size)
            val connection = connections.single().jsonObject
            assertEquals("c1", connection.getValue("id").jsonPrimitive.content)
            assertEquals("Demo", connection.getValue("name").jsonPrimitive.content)
            assertEquals("Postgres", connection.getValue("dialect").jsonPrimitive.content)
            assertEquals("app", connection.getValue("database").jsonPrimitive.content)

            val tablesEnvelope =
                Json.parseToJsonElement(client.readText("safedb://connections/c1/tables"))
                    .jsonObject
            assertEquals("3", tablesEnvelope.getValue("total_count").jsonPrimitive.content)
            assertEquals("false", tablesEnvelope.getValue("truncated").jsonPrimitive.content)
            assertFalse(tablesEnvelope.containsKey("next_offset"))
            val tables = tablesEnvelope.getValue("tables").jsonArray
            val names = tables.map { it.jsonObject.getValue("name").jsonPrimitive.content }
            assertEquals(listOf("events", "customers", "orders"), names)
            assertTrue(
                tables.none {
                    it.jsonObject.getValue("schema").jsonPrimitive.content == "pg_catalog"
                },
            )
            val customers =
                tables
                    .first { it.jsonObject.getValue("name").jsonPrimitive.content == "customers" }
                    .jsonObject
            assertEquals(
                "public.customers",
                customers.getValue("qualified_name").jsonPrimitive.content,
            )
            assertEquals("2", customers.getValue("column_count").jsonPrimitive.content)
            assertEquals("Small", customers.getValue("size_class").jsonPrimitive.content)

            val missingConnection =
                assertFailsWith<McpException> {
                    client.readText("safedb://connections/missing/tables")
                }
            assertEquals(RPCError.ErrorCode.RESOURCE_NOT_FOUND, missingConnection.code)
            assertEquals("Connection not found", missingConnection.message)
        }
    }

    @Test
    fun connectionTablesResourceHidesDb2InternalCatalogTables() = runBlocking {
        val service = db2ResourcesService()
        withTempMcpClient(service) { client ->
            val tables =
                Json.parseToJsonElement(client.readText("safedb://connections/c1/tables"))
                    .jsonObject
                    .getValue("tables")
                    .jsonArray
            assertEquals(
                listOf("CUSTOMERS"),
                tables.map { it.jsonObject.getValue("name").jsonPrimitive.content },
            )
        }
    }

    @Test
    fun readsAResultSummaryResource() = runBlocking {
        val service = resourcesService()
        withTempMcpClient(service) { client ->
            val resultId =
                client
                    .callTool(
                        "run_query",
                        mapOf(
                            "connection_id" to "c1",
                            "sql" to "SELECT id, email FROM public.customers",
                        ),
                    )
                    .let { result ->
                        Json.parseToJsonElement((result.content.single() as TextContent).text)
                            .jsonObject
                            .getValue("result_id")
                            .jsonPrimitive
                            .content
                    }
            val summary =
                Json.parseToJsonElement(client.readText("safedb://results/$resultId/summary"))
                    .jsonObject
            assertEquals(resultId, summary.getValue("result_id").jsonPrimitive.content)
            assertEquals("2", summary.getValue("row_count").jsonPrimitive.content)
            val columns = summary.getValue("columns").jsonArray
            assertEquals(2, columns.size)
            assertEquals("id", columns[0].jsonObject.getValue("name").jsonPrimitive.content)
            assertEquals(
                "email",
                columns[1].jsonObject.getValue("name").jsonPrimitive.content,
            )

            val missing =
                assertFailsWith<McpException> {
                    client.readText("safedb://results/missing/summary")
                }
            assertEquals(RPCError.ErrorCode.RESOURCE_NOT_FOUND, missing.code)
            assertEquals("Result not found", missing.message)
        }
    }

    @Test
    fun listsPromptsAndRendersTheirWorkflows() = runBlocking {
        val service = resourcesService()
        withTempMcpClient(service) { client ->
            val prompts = client.listPrompts(ListPromptsRequest()).prompts
            assertEquals(
                listOf(ANALYZE_RESULT_PROMPT, EXPLORE_DATABASE_PROMPT),
                prompts.map { it.name }.sorted(),
            )
            val explore = prompts.first { it.name == EXPLORE_DATABASE_PROMPT }
            assertEquals(false, explore.arguments?.single()?.required)
            assertEquals("connection_id", explore.arguments?.single()?.name)
            val analyze = prompts.first { it.name == ANALYZE_RESULT_PROMPT }
            assertEquals(false, analyze.arguments?.single()?.required)
            assertEquals("result_id", analyze.arguments?.single()?.name)

            val withConnection =
                client.getPrompt(
                    GetPromptRequest(
                        GetPromptRequestParams(
                            name = EXPLORE_DATABASE_PROMPT,
                            arguments = mapOf("connection_id" to "c1"),
                        ),
                    ),
                )
            assertTrue(promptText(withConnection).contains("c1"))
            assertTrue(promptText(withConnection).contains("list_tables"))

            val withoutConnection =
                client.getPrompt(
                    GetPromptRequest(GetPromptRequestParams(name = EXPLORE_DATABASE_PROMPT)),
                )
            assertTrue(promptText(withoutConnection).contains("list_connections"))

            val analyzeResult =
                client.getPrompt(
                    GetPromptRequest(
                        GetPromptRequestParams(
                            name = ANALYZE_RESULT_PROMPT,
                            arguments = mapOf("result_id" to "result-1"),
                        ),
                    ),
                )
            assertTrue(promptText(analyzeResult).contains("result-1"))
            assertTrue(promptText(analyzeResult).contains("pivot_result"))

            val analyzeWithoutResult =
                client.getPrompt(
                    GetPromptRequest(GetPromptRequestParams(name = ANALYZE_RESULT_PROMPT)),
                )
            assertTrue(promptText(analyzeWithoutResult).contains("run_query"))
        }
    }

    @Test
    fun connectionsAndTablesResourcesCapAtListMaxLimit() = runBlocking {
        val service = RecordingSafeDbService()
        repeat(LIST_MAX_LIMIT + 5) { index ->
            service.connections += sampleMcpConnection(id = "c$index", name = "Conn $index")
        }
        val columns = listOf(ColumnInfo(name = "id", dataType = "int", nullable = false))
        service.schemas["c0"] =
            Schema(
                tables =
                    (1..(LIST_MAX_LIMIT + 5)).map { index ->
                        TableInfo(
                            schema = "public",
                            name = "table_$index",
                            columns = columns,
                            indexes = emptyList(),
                        )
                    },
            )
        withTempMcpClient(service) { client ->
            val connections =
                Json.parseToJsonElement(client.readText(CONNECTIONS_RESOURCE_URI)).jsonObject
            assertEquals(LIST_MAX_LIMIT, connections.getValue("connections").jsonArray.size)
            assertEquals(
                (LIST_MAX_LIMIT + 5).toString(),
                connections.getValue("total_count").jsonPrimitive.content,
            )
            assertEquals("true", connections.getValue("truncated").jsonPrimitive.content)
            assertFalse(connections.containsKey("next_offset"))

            val tables =
                Json.parseToJsonElement(client.readText("safedb://connections/c0/tables"))
                    .jsonObject
            assertEquals(LIST_MAX_LIMIT, tables.getValue("tables").jsonArray.size)
            assertEquals(
                (LIST_MAX_LIMIT + 5).toString(),
                tables.getValue("total_count").jsonPrimitive.content,
            )
            assertEquals("true", tables.getValue("truncated").jsonPrimitive.content)
            assertFalse(tables.containsKey("next_offset"))
        }
    }

    @Test
    fun connectionTablesResourceMapsConnectionAndCredentialFailures(): Unit = runBlocking {
        val service = resourcesService()
        withTempMcpClient(service) { client ->
            service.schemaError = ConnectionNotFoundException()
            val notFound =
                assertFailsWith<McpException> { client.readText("safedb://connections/c1/tables") }
            assertEquals(RPCError.ErrorCode.RESOURCE_NOT_FOUND, notFound.code)
            assertEquals("Connection not found", notFound.message)

            service.schemaError = ConnectionFailedException("TLS handshake failed")
            val failed =
                assertFailsWith<McpException> { client.readText("safedb://connections/c1/tables") }
            assertEquals(-32003, failed.code)
            assertEquals("TLS handshake failed", failed.message)
            assertEquals(
                "connection_failed",
                failed.data?.jsonObject?.get("error")?.jsonPrimitive?.content,
            )

            service.schemaError =
                PasswordNotFoundException("Password not found for this connection.")
            val missingPassword =
                assertFailsWith<McpException> { client.readText("safedb://connections/c1/tables") }
            assertEquals(-32003, missingPassword.code)
            assertEquals("Password not found for this connection.", missingPassword.message)
            assertEquals(
                "connection_failed",
                missingPassword.data?.jsonObject?.get("error")?.jsonPrimitive?.content,
            )

            val toolMissingPassword = client.callTool("list_tables", mapOf("connection_id" to "c1"))
            assertTrue(toolMissingPassword.isError == true)
            val toolError =
                Json.parseToJsonElement((toolMissingPassword.content.single() as TextContent).text)
                    .jsonObject
            assertEquals(ERROR_CONNECTION, toolError.getValue("error").jsonPrimitive.content)
            assertEquals(
                "Password not found for this connection.",
                toolError.getValue("message").jsonPrimitive.content,
            )

            service.schemaError =
                InvalidConnectionException(
                    "Driver parameter 'loggerLevel' is not supported for PostgreSQL",
                )
            val invalidConnection =
                assertFailsWith<McpException> { client.readText("safedb://connections/c1/tables") }
            assertEquals(-32003, invalidConnection.code)
            assertEquals(
                "Driver parameter 'loggerLevel' is not supported for PostgreSQL",
                invalidConnection.message,
            )
            assertEquals(
                "connection_failed",
                invalidConnection.data?.jsonObject?.get("error")?.jsonPrimitive?.content,
            )
        }
    }

    @Test
    fun resourcesSanitizeUnexpectedErrorsAndLogOnlyClassName(): Unit = runBlocking {
        val stderrBuffer = ByteArrayOutputStream()
        val previousErr = System.err
        System.setErr(PrintStream(stderrBuffer))
        try {
            val failingListService =
                object : RecordingSafeDbService() {
                    override suspend fun listConnections() =
                        throw IllegalStateException("/secret/connections.json token=abc")
                }
            withTempMcpClient(failingListService) { client ->
                val listError =
                    assertFailsWith<McpException> { client.readText(CONNECTIONS_RESOURCE_URI) }
                assertEquals(RPCError.ErrorCode.INTERNAL_ERROR, listError.code)
                assertEquals("Failed to list connections", listError.message)
                assertNull(listError.data)
                assertFalse(listError.message.orEmpty().contains("/secret"))
                assertFalse(listError.message.orEmpty().contains("token=abc"))
            }

            val failingSchemaService =
                resourcesService().apply {
                    schemaError = IllegalStateException("/secret/schema.json token=xyz")
                }
            withTempMcpClient(failingSchemaService) { client ->
                val tablesError =
                    assertFailsWith<McpException> {
                        client.readText("safedb://connections/c1/tables")
                    }
                assertEquals(RPCError.ErrorCode.INTERNAL_ERROR, tablesError.code)
                assertEquals("Failed to read connection tables", tablesError.message)
                assertNull(tablesError.data)
                assertFalse(tablesError.message.orEmpty().contains("/secret"))
                assertFalse(tablesError.message.orEmpty().contains("token=xyz"))
            }
        } finally {
            System.setErr(previousErr)
        }
        val logged = stderrBuffer.toString(Charsets.UTF_8)
        assertTrue(logged.contains("IllegalStateException"))
        assertFalse(logged.contains("/secret/"))
        assertFalse(logged.contains("token=abc"))
        assertFalse(logged.contains("token=xyz"))
    }
}

private suspend fun Client.readText(uri: String): String {
    val result = readResource(ReadResourceRequest(ReadResourceRequestParams(uri = uri)))
    return (result.contents.single() as TextResourceContents).text
}

private fun promptText(result: GetPromptResult): String =
    (result.messages.single().content as TextContent).text

private fun db2ResourcesService(): RecordingSafeDbService {
    val service = RecordingSafeDbService()
    service.connections += sampleMcpConnection(dialect = Dialect.Db2)
    val columns = listOf(ColumnInfo(name = "id", dataType = "int", nullable = false))
    service.schemas["c1"] =
        Schema(
            tables =
                listOf(
                    TableInfo(
                        schema = "DB2INST1",
                        name = "CUSTOMERS",
                        columns = columns,
                        indexes = emptyList(),
                    ),
                    TableInfo(
                        schema = "DB2INST1",
                        name = "EXPLAIN_INSTANCE",
                        columns = columns,
                        indexes = emptyList(),
                    ),
                    TableInfo(
                        schema = "DB2INST1",
                        name = "ADVISE_INDEX",
                        columns = columns,
                        indexes = emptyList(),
                    ),
                ),
        )
    return service
}

private fun resourcesService(): RecordingSafeDbService {
    val service = RecordingSafeDbService()
    service.connections += sampleMcpConnection()
    service.schemas["c1"] = sampleMcpSchema()
    service.runQueryResult =
        com.safedb.service.QueryRunResult(sampleMcpQueryResult(), allowedMcpRisk())
    service.exploreRecipes +=
        ExploreRecipe(
            id = "r1",
            name = "By region",
            createdAt = "1",
            updatedAt = "2",
            defaultMode = ExploreMode.Pivot,
            pivot =
                ExploreConfig(
                    rowDimensions = listOf(PivotDimension("region")),
                    measures = listOf(PivotMeasure.countRows()),
                ),
        )
    return service
}

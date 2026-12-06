package com.safedb.mcp

import com.safedb.explore.ExploreRecipe
import com.safedb.model.ColumnInfo
import com.safedb.model.ColumnSel
import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.FilterGroup
import com.safedb.model.ForeignKeyInfo
import com.safedb.model.HistoryEntry
import com.safedb.model.IndexInfo
import com.safedb.model.QueryResult
import com.safedb.model.QueryRiskGate
import com.safedb.model.QuerySpec
import com.safedb.model.ResultCell
import com.safedb.model.ResultColumn
import com.safedb.model.SavedQuery
import com.safedb.model.Schema
import com.safedb.model.Settings
import com.safedb.model.TableInfo
import com.safedb.model.TableRef
import com.safedb.model.TableSizeClass
import com.safedb.model.TableSizeEstimate
import com.safedb.model.TransportSecurity
import com.safedb.model.TransportSecurityMode
import com.safedb.persist.restrictToOwnerReadWrite
import com.safedb.query.QUERY_RISK_SCORE_VERSION
import com.safedb.query.QueryExecutionConfirmation
import com.safedb.query.QueryPlanStatus
import com.safedb.query.QueryRiskAssessment
import com.safedb.query.QueryRiskDecision
import com.safedb.query.QueryRiskEvaluation
import com.safedb.query.QueryRiskSeverity
import com.safedb.query.RiskDecisionReason
import com.safedb.query.RiskGateState
import com.safedb.service.ConnectionNotFoundException
import com.safedb.service.FakeSafeDbServiceSupport
import com.safedb.service.QueryAssessmentResult
import com.safedb.service.QueryRunRequest
import com.safedb.service.QueryRunResult
import com.safedb.service.ResolvedQueryAssessment
import com.safedb.service.ResolvedQueryRun
import com.safedb.service.SafeDbService
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StdioClientTransport
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.StdioServerTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal const val PIPE_BUFFER = 64 * 1024

internal fun sampleMcpConnection(
    id: String = "c1",
    name: String = "Demo",
    dialect: Dialect = Dialect.Postgres,
    database: String = "app",
): ConnectionDef =
    ConnectionDef(
        id = id,
        name = name,
        dialect = dialect,
        host = "localhost",
        port = 5432,
        database = database,
        username = "readonly",
        transportSecurity = TransportSecurity(mode = TransportSecurityMode.Disabled),
    )

internal open class RecordingSafeDbService : FakeSafeDbServiceSupport() {
    val connections = mutableListOf<ConnectionDef>()
    val passwords = mutableMapOf<String, String>()
    val schemas = mutableMapOf<String, Schema>()
    val schemaCalls = mutableListOf<String>()
    var settings: Settings = Settings()
    var testResult: String = "ok"
    var testError: String? = null
    var tested: Pair<ConnectionDef, String?>? = null
    var createError: Exception? = null
    var schemaError: Exception? = null
    val runQueryRequests = mutableListOf<QueryRunRequest>()
    var runQueryWithSchemaCalls = 0
    var runQueryWithSchemaError: Exception? = null
    var runQueryResult: QueryRunResult? = null
    var runQueryError: Exception? = null
    var runQueryHandler: ((QueryRunRequest) -> QueryRunResult)? = null
    val assessQueryRequests = mutableListOf<QueryRunRequest>()
    var assessQueryWithSchemaCalls = 0
    var assessQueryResult: QueryAssessmentResult? = null
    var assessQueryError: Exception? = null
    var assessQueryHandler: ((QueryRunRequest) -> QueryAssessmentResult)? = null
    val savedQueries = mutableListOf<SavedQuery>()
    val exploreRecipes = mutableListOf<ExploreRecipe>()
    val historyEntries = mutableListOf<HistoryEntry>()

    override suspend fun testConnection(def: ConnectionDef, password: String?): String {
        tested = def to password
        testError?.let { throw IllegalStateException(it) }
        return testResult
    }

    override suspend fun createConnection(def: ConnectionDef, password: String): ConnectionDef {
        createError?.let { throw it }
        require(connections.none { it.id == def.id }) { "Connection already exists" }
        connections += def
        passwords[def.id] = password
        return def
    }

    override suspend fun listConnections(): List<ConnectionDef> = connections.toList()

    override suspend fun deleteConnection(id: String) {
        connections.removeAll { it.id == id }
        passwords.remove(id)
    }

    override suspend fun getSchema(connectionId: String): Schema {
        schemaCalls += connectionId
        schemaError?.let { throw it }
        if (connections.none { it.id == connectionId }) {
            throw ConnectionNotFoundException()
        }
        return schemas[connectionId] ?: throw ConnectionNotFoundException()
    }

    override suspend fun getSettings(): Settings = settings

    override suspend fun saveSettings(settings: Settings) {
        this.settings = settings
    }

    override suspend fun runQuery(request: QueryRunRequest): QueryRunResult {
        runQueryRequests += request
        runQueryHandler?.let {
            return it(request)
        }
        runQueryError?.let { throw it }
        return runQueryResult ?: throw UnsupportedOperationException("runQuery")
    }

    override suspend fun runQueryWithSchema(
        connectionId: String,
        confirmation: QueryExecutionConfirmation?,
        resolveSpec: (ConnectionDef, Schema, Settings) -> QuerySpec,
    ): ResolvedQueryRun {
        runQueryWithSchemaCalls++
        runQueryWithSchemaError?.let { throw it }
        return super.runQueryWithSchema(connectionId, confirmation, resolveSpec)
    }

    override suspend fun assessQuery(request: QueryRunRequest): QueryAssessmentResult {
        assessQueryRequests += request
        assessQueryHandler?.let {
            return it(request)
        }
        assessQueryError?.let { throw it }
        return assessQueryResult ?: throw UnsupportedOperationException("assessQuery")
    }

    override suspend fun assessQueryWithSchema(
        connectionId: String,
        resolveSpec: (ConnectionDef, Schema, Settings) -> QuerySpec,
    ): ResolvedQueryAssessment {
        assessQueryWithSchemaCalls++
        return super.assessQueryWithSchema(connectionId, resolveSpec)
    }

    override suspend fun listSavedQueries(): List<SavedQuery> = savedQueries.toList()

    override suspend fun saveSavedQuery(query: SavedQuery) {
        savedQueries.removeAll { it.id == query.id }
        savedQueries += query
    }

    override suspend fun deleteSavedQuery(id: String) {
        savedQueries.removeAll { it.id == id }
    }

    override suspend fun listExploreRecipes(): List<ExploreRecipe> = exploreRecipes.toList()

    override suspend fun listHistory(): List<HistoryEntry> = historyEntries.toList()
}

internal fun sampleMcpQuerySpec(): QuerySpec =
    QuerySpec(
        tables = listOf(TableRef(schema = "public", name = "customers", alias = "customers")),
        columns = listOf(ColumnSel("customers", "id"), ColumnSel("customers", "email")),
        filters = FilterGroup(id = "g1"),
        limit = 10,
    )

internal fun sampleMcpQueryResult(
    rowCount: Int = 2,
    truncated: Boolean = false,
    warnings: List<String> = emptyList(),
    rows: List<List<ResultCell>>? = null,
): QueryResult {
    val columns = listOf(ResultColumn("id", "int"), ResultColumn("email", "text"))
    val resolvedRows =
        rows
            ?: (1..rowCount).map { index ->
                listOf(
                    ResultCell.integer(index.toLong()),
                    ResultCell.text("user$index@example.com"),
                )
            }
    return QueryResult(
        columns = columns,
        rows = resolvedRows,
        rowCount = rowCount,
        truncated = truncated,
        warnings = warnings,
    )
}

internal fun allowedMcpRisk(
    state: RiskGateState = RiskGateState.Allowed,
    severity: QueryRiskSeverity = QueryRiskSeverity.Minimal,
    score: Int = 0,
    reasons: List<RiskDecisionReason> = emptyList(),
    planStatus: QueryPlanStatus = QueryPlanStatus.Available,
): QueryRiskEvaluation =
    QueryRiskEvaluation(
        staticAssessment = null,
        finalAssessment =
            QueryRiskAssessment(
                scoreVersion = QUERY_RISK_SCORE_VERSION,
                queryFingerprint = "fp",
                score = score,
                severity = severity,
                categoryScores = emptyMap(),
                signals = emptyList(),
                uncertainties = emptyList(),
            ),
        planStatus = planStatus,
        decision =
            QueryRiskDecision(
                queryFingerprint = "fp",
                state = state,
                effectiveGate = QueryRiskGate.Standard,
                blockingBand = QueryRiskSeverity.High,
                reasons = reasons,
            ),
        optimizerCost = 1.0,
    )

internal fun sampleMcpRunResult(
    rowCount: Int = 2,
    truncated: Boolean = false,
    warnings: List<String> = emptyList(),
): QueryRunResult =
    QueryRunResult(sampleMcpQueryResult(rowCount, truncated, warnings), allowedMcpRisk())

internal fun sampleMcpAssessment(
    columns: List<ResultColumn> = sampleMcpQueryResult().columns,
    compiledSql: String = "SELECT customers.id, customers.email FROM public.customers",
    parameterCount: Int = 0,
    warnings: List<String> = emptyList(),
    risk: QueryRiskEvaluation = allowedMcpRisk(),
): QueryAssessmentResult =
    QueryAssessmentResult(
        normalizedSpec = sampleMcpQuerySpec(),
        columns = columns,
        compiledSql = compiledSql,
        parameterCount = parameterCount,
        warnings = warnings,
        riskEvaluation = risk,
    )

internal fun CallToolResult.text(): String = (content.single() as TextContent).text

internal fun CallToolResult.json(): JsonObject = Json.parseToJsonElement(text()).jsonObject

internal fun assertError(result: CallToolResult, code: String, message: String) {
    assertEquals(true, result.isError)
    assertEquals(code, result.json().getValue("error").jsonPrimitive.content)
    assertEquals(message, result.json().getValue("message").jsonPrimitive.content)
}

internal fun queryService(): RecordingSafeDbService {
    val service = RecordingSafeDbService()
    service.connections += sampleMcpConnection()
    service.passwords["c1"] = "should-not-leak"
    service.schemas["c1"] = sampleMcpSchema()
    service.settings = Settings(blockedSchemas = listOf("audit"))
    service.runQueryResult = sampleMcpRunResult()
    return service
}

internal fun sampleExploreQueryResult(): QueryResult =
    QueryResult(
        columns =
            listOf(
                ResultColumn("region", "text"),
                ResultColumn("amount", "int"),
                ResultColumn("created", "text"),
            ),
        rows =
            listOf(
                listOf(
                    ResultCell.text("east"),
                    ResultCell.integer(10),
                    ResultCell.text("2024-01-05"),
                ),
                listOf(
                    ResultCell.text("east"),
                    ResultCell.integer(20),
                    ResultCell.text("2024-02-15"),
                ),
                listOf(
                    ResultCell.text("west"),
                    ResultCell.integer(30),
                    ResultCell.text("2024-03-10"),
                ),
                listOf(
                    ResultCell.text("west"),
                    ResultCell.integer(40),
                    ResultCell.text("2024-04-20"),
                ),
                listOf(
                    ResultCell.text("north"),
                    ResultCell.integer(50),
                    ResultCell.text("2025-01-01"),
                ),
            ),
        rowCount = 5,
        truncated = false,
        warnings = emptyList(),
    )

internal fun exploreSampleService(): RecordingSafeDbService {
    val service = RecordingSafeDbService()
    service.connections += sampleMcpConnection()
    service.passwords["c1"] = "should-not-leak"
    service.schemas["c1"] = sampleMcpSchema()
    service.runQueryResult = QueryRunResult(sampleExploreQueryResult(), allowedMcpRisk())
    return service
}

internal suspend fun storeExploreResult(client: Client): String {
    val receipt =
        client
            .callTool(
                "run_query",
                mapOf(
                    "connection_id" to "c1",
                    "sql" to "SELECT id, email FROM public.customers",
                ),
            )
            .json()
    return receipt.getValue("result_id").jsonPrimitive.content
}

internal fun sampleMcpSchema(): Schema =
    Schema(
        tables =
            listOf(
                TableInfo(
                    schema = "public",
                    name = "customers",
                    columns =
                        listOf(
                            ColumnInfo(name = "id", dataType = "int", nullable = false),
                            ColumnInfo(name = "email", dataType = "text", nullable = true),
                        ),
                    indexes =
                        listOf(
                            IndexInfo(
                                name = "customers_pkey",
                                columns = listOf("id"),
                                kind = "btree",
                                isUnique = true,
                                isPrimary = true,
                            ),
                        ),
                    tableSize = TableSizeEstimate(sizeClass = TableSizeClass.Small),
                ),
                TableInfo(
                    schema = "public",
                    name = "orders",
                    columns =
                        listOf(
                            ColumnInfo(
                                name = "id",
                                dataType = "int",
                                nullable = false,
                                joinEligible = true,
                            ),
                            ColumnInfo(name = "customer_id", dataType = "int", nullable = false),
                        ),
                    indexes =
                        listOf(
                            IndexInfo(
                                name = "orders_pkey",
                                columns = listOf("id"),
                                includedColumns = listOf("customer_id"),
                                kind = "btree",
                                isUnique = true,
                                isPrimary = true,
                            ),
                        ),
                    foreignKeys =
                        listOf(
                            ForeignKeyInfo(
                                name = "orders_customer_fk",
                                columns = listOf("customer_id"),
                                referencedSchema = "public",
                                referencedTable = "customers",
                                referencedColumns = listOf("id"),
                            ),
                        ),
                    tableSize = TableSizeEstimate(sizeClass = TableSizeClass.Medium),
                ),
                TableInfo(
                    schema = "audit",
                    name = "events",
                    columns = listOf(ColumnInfo(name = "id", dataType = "int", nullable = false)),
                    indexes = emptyList(),
                    tableSize = TableSizeEstimate(sizeClass = TableSizeClass.Large),
                ),
                TableInfo(
                    schema = "pg_catalog",
                    name = "pg_class",
                    columns = listOf(ColumnInfo(name = "oid", dataType = "oid", nullable = false)),
                    indexes = emptyList(),
                ),
            ),
    )

internal class BufferCliIo(
    private val lines: ArrayDeque<String> = ArrayDeque(),
    private val passwords: ArrayDeque<String> = ArrayDeque(),
    override val supportsColor: Boolean = false,
) : CliIo {
    val stdout = StringBuilder()
    val stderr = StringBuilder()
    val prompts = mutableListOf<String>()
    val passwordPrompts = mutableListOf<String>()

    override fun print(line: String) {
        stdout.appendLine(line)
    }

    override fun printErr(line: String) {
        stderr.appendLine(line)
    }

    override fun readLine(prompt: String): String? {
        prompts += prompt
        return lines.removeFirstOrNull()
    }

    override fun readPassword(prompt: String): String? {
        passwordPrompts += prompt
        return passwords.removeFirstOrNull()
    }
}

internal class ScriptedCliIo(
    override val supportsColor: Boolean = false,
    block: Script.() -> Unit,
) : CliIo {
    sealed interface Step {
        val expectedPromptSubstring: String

        data class Line(
            override val expectedPromptSubstring: String,
            val reply: String?,
        ) : Step

        data class Secret(
            override val expectedPromptSubstring: String,
            val reply: String?,
        ) : Step
    }

    class Script {
        internal val steps = ArrayDeque<Step>()

        infix fun String.answers(reply: String) {
            steps += Step.Line(this, reply)
        }

        fun eofAt(promptSubstring: String) {
            steps += Step.Line(promptSubstring, null)
        }

        fun secret(promptSubstring: String, reply: String) {
            steps += Step.Secret(promptSubstring, reply)
        }

        fun secretEofAt(promptSubstring: String) {
            steps += Step.Secret(promptSubstring, null)
        }
    }

    private val steps: ArrayDeque<Step> = Script().apply(block).steps
    val stdout = StringBuilder()
    val stderr = StringBuilder()
    val prompts = mutableListOf<String>()
    val passwordPrompts = mutableListOf<String>()

    override fun print(line: String) {
        stdout.appendLine(line)
    }

    override fun printErr(line: String) {
        stderr.appendLine(line)
    }

    override fun readLine(prompt: String): String? {
        prompts += prompt
        val step =
            steps.removeFirstOrNull()
                ?: throw AssertionError(
                    "Unexpected readLine('$prompt') with no scripted steps left",
                )
        if (step !is Step.Line) {
            throw AssertionError(
                "Expected readPassword('${step.expectedPromptSubstring}'), got readLine('$prompt')",
            )
        }
        if (!prompt.contains(step.expectedPromptSubstring)) {
            throw AssertionError(
                "Expected readLine prompt containing '${step.expectedPromptSubstring}', got '$prompt'",
            )
        }
        return step.reply
    }

    override fun readPassword(prompt: String): String? {
        passwordPrompts += prompt
        val step =
            steps.removeFirstOrNull()
                ?: throw AssertionError(
                    "Unexpected readPassword('$prompt') with no scripted steps left",
                )
        if (step !is Step.Secret) {
            throw AssertionError(
                "Expected readLine('${step.expectedPromptSubstring}'), got readPassword('$prompt')",
            )
        }
        if (!prompt.contains(step.expectedPromptSubstring)) {
            throw AssertionError(
                "Expected readPassword prompt containing '${step.expectedPromptSubstring}', got '$prompt'",
            )
        }
        return step.reply
    }

    fun assertExhausted() {
        if (steps.isNotEmpty()) {
            throw AssertionError("Unconsumed scripted CLI steps: $steps")
        }
    }
}

internal fun writeOwnerOnlyPasswordFile(directory: Path, contents: String): Path {
    val path = directory.resolve("password.txt")
    Files.writeString(path, contents)
    restrictToOwnerReadWrite(path)
    return path
}

internal suspend fun Client.deleteConnectionConfirmed(connectionId: String): CallToolResult {
    val pending = callTool("delete_connection", mapOf("connection_id" to connectionId))
    val confirmation =
        Json.parseToJsonElement((pending.content.single() as TextContent).text)
            .jsonObject
            .getValue("confirmation")
    return callTool(
        "delete_connection",
        mapOf("connection_id" to connectionId, "confirmation" to confirmation),
    )
}

internal suspend fun withTempMcpClient(
    service: SafeDbService,
    sharesDesktopStore: Boolean = false,
    block: suspend (Client) -> Unit,
) {
    val dataDir = Files.createTempDirectory("safedb-mcp")
    try {
        withMcpClient(
            createSafeDbMcpServer(
                service,
                resultsDir = dataDir.resolve("results"),
                exportsDir = dataDir.resolve("exports"),
                sharesDesktopStore = sharesDesktopStore,
            ),
            block,
        )
    } finally {
        dataDir.toFile().deleteRecursively()
    }
}

internal inline fun <T> withTempDir(prefix: String = "safedb-mcp-cli", block: (Path) -> T): T {
    val dir = Files.createTempDirectory(prefix)
    try {
        return block(dir)
    } finally {
        dir.toFile().deleteRecursively()
    }
}

internal suspend fun withMcpClient(server: Server, block: suspend (Client) -> Unit) {
    val clientToServer = java.io.PipedInputStream(PIPE_BUFFER)
    val clientOut = java.io.PipedOutputStream(clientToServer)
    val serverToClient = java.io.PipedInputStream(PIPE_BUFFER)
    val serverOut = java.io.PipedOutputStream(serverToClient)
    val serverTransport =
        StdioServerTransport(
            input = clientToServer.asSource().buffered(),
            output = serverOut.asSink().buffered(),
        )
    val clientTransport =
        StdioClientTransport(
            input = serverToClient.asSource().buffered(),
            output = clientOut.asSink().buffered(),
        )
    val client = Client(clientInfo = Implementation(name = "test", version = "0"))
    coroutineScope {
        val sessionJob = launch {
            val session = server.createSafeDbSession(serverTransport)
            val done = Job()
            session.onClose { done.complete() }
            done.join()
        }
        try {
            withTimeout(10_000) {
                client.connect(clientTransport)
                block(client)
            }
        } finally {
            runCatching { client.close() }
            sessionJob.cancelAndJoin()
        }
    }
}

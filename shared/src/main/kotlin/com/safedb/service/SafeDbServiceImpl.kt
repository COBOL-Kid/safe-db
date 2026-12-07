package com.safedb.service

import com.safedb.adapter.Adapter
import com.safedb.adapter.formatQueryExecutionError
import com.safedb.explore.ExploreRecipe
import com.safedb.model.CompiledQuery
import com.safedb.model.ConnectionDef
import com.safedb.model.ExplainResult
import com.safedb.model.HistoryEntry
import com.safedb.model.Outcome
import com.safedb.model.QueryResult
import com.safedb.model.QuerySpec
import com.safedb.model.SavedQuery
import com.safedb.model.Schema
import com.safedb.model.Settings
import com.safedb.query.QueryAssessmentOutcome
import com.safedb.query.QueryCoreOutcome
import com.safedb.query.QueryExecutionConfirmation
import com.safedb.query.QueryRunner
import com.safedb.query.assessQueryCore
import com.safedb.query.runQueryCore
import com.safedb.secrets.SecretsManager
import com.safedb.store.ConfigStore
import com.safedb.store.QueryStore
import com.safedb.store.RecipeStore
import com.safedb.store.SettingsStore
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException

internal fun interface QuerySessionFactory {
    suspend fun open(def: ConnectionDef, password: String): QuerySession
}

internal interface ConnectedAdapter {
    suspend fun test(): String

    suspend fun introspect(): Schema

    suspend fun explain(compiled: CompiledQuery, timeoutMs: Int): ExplainResult

    suspend fun executeQuery(compiled: CompiledQuery, timeoutMs: Int): QueryResult

    fun close()
}

internal fun interface AdapterFactory {
    suspend fun connect(def: ConnectionDef, password: String): ConnectedAdapter
}

private class TimeoutAwareAdapter(private val adapter: Adapter) : ConnectedAdapter {
    override suspend fun test(): String = adapter.test()

    override suspend fun introspect(): Schema = Adapter.introspectWithTimeout(adapter)

    override suspend fun explain(compiled: CompiledQuery, timeoutMs: Int): ExplainResult =
        Adapter.explainWithTimeout(adapter, compiled, timeoutMs)

    override suspend fun executeQuery(compiled: CompiledQuery, timeoutMs: Int): QueryResult =
        adapter.executeQuery(compiled, timeoutMs)

    override fun close() = adapter.close()
}

private object DefaultAdapterFactory : AdapterFactory {
    override suspend fun connect(def: ConnectionDef, password: String): ConnectedAdapter =
        TimeoutAwareAdapter(Adapter.connect(def, password))
}

internal class QuerySession(
    val schema: Schema,
    val runner: QueryRunner,
    private val onClose: suspend () -> Unit = {},
) {
    suspend fun close() = onClose()
}

class SafeDbServiceImpl
internal constructor(
    private val configStore: ConfigStore,
    private val queryStore: QueryStore,
    private val settingsStore: SettingsStore,
    private val querySessionFactory: QuerySessionFactory?,
    private val adapterFactory: AdapterFactory = DefaultAdapterFactory,
    private val recipeStore: RecipeStore? = null,
) : SafeDbService {
    constructor(
        configStore: ConfigStore,
        queryStore: QueryStore,
        settingsStore: SettingsStore,
        recipeStore: RecipeStore? = null,
    ) : this(configStore, queryStore, settingsStore, null, DefaultAdapterFactory, recipeStore)

    override suspend fun testConnection(def: ConnectionDef, password: String?): String {
        def.validate().getOrThrow()
        val resolvedPassword =
            password
                ?: run {
                    val previous =
                        configStore.get(def.id)
                            ?: throw IllegalArgumentException(
                                "A password is required for a new connection",
                            )
                    if (previous.credentialFingerprint() != def.credentialFingerprint()) {
                        throw IllegalArgumentException(
                            "Connection changes require the password to be re-entered before testing",
                        )
                    }
                    SecretsManager.passwordForDefinition(previous).getOrThrow()
                }
        val adapter = adapterFactory.connect(def, resolvedPassword)
        return try {
            adapter.test()
        } finally {
            adapter.close()
        }
    }

    override suspend fun createConnection(def: ConnectionDef, password: String): ConnectionDef {
        require(configStore.get(def.id) == null) { "Connection already exists" }
        persistConnection(def, password)
        return def
    }

    override suspend fun updateConnection(def: ConnectionDef, password: String?) {
        if (configStore.get(def.id) == null) {
            throw ConnectionNotFoundException()
        }
        persistConnection(def, password)
    }

    override suspend fun listConnections(): List<ConnectionDef> = configStore.list()

    override suspend fun deleteConnection(id: String) {
        val previous = configStore.get(id)
        configStore.delete(id)
        SecretsManager.deletePassword(id).onFailure { error ->
            if (previous != null) {
                configStore.save(previous)
            }
            throw IllegalStateException(error.message ?: error.toString())
        }
        val settings = settingsStore.load()
        val clearsDefault = settings.defaultConnectionId == id
        val clearsHistory = id in settings.lastSelectedSchemas
        if (clearsDefault || clearsHistory) {
            settingsStore.save(
                settings.copy(
                    defaultConnectionId = if (clearsDefault) null else settings.defaultConnectionId,
                    defaultSchema = if (clearsDefault) null else settings.defaultSchema,
                    lastSelectedSchemas = settings.lastSelectedSchemas - id,
                ),
            )
        }
    }

    override suspend fun lockCredentials() {
        SecretsManager.lockCredentials()
    }

    override suspend fun getSchema(connectionId: String): Schema {
        val def = configStore.get(connectionId) ?: throw ConnectionNotFoundException()
        def.validate().getOrThrow()
        val password = SecretsManager.passwordForDefinition(def).getOrThrow()
        val adapter = adapterFactory.connect(def, password)
        return try {
            adapter.introspect()
        } finally {
            adapter.close()
        }
    }

    override suspend fun runQuery(request: QueryRunRequest): QueryRunResult =
        withQuerySession(request.connectionId) { def, session, settings ->
            runQueryInSession(
                def,
                session,
                settings,
                request.spec,
                request.confirmation,
                request.historyRecording,
            )
        }

    override suspend fun runQueryWithSchema(
        connectionId: String,
        confirmation: QueryExecutionConfirmation?,
        resolveSpec: (ConnectionDef, Schema, Settings) -> QuerySpec,
    ): ResolvedQueryRun =
        withQuerySession(connectionId) { def, session, settings ->
            val spec = resolveSpec(def, session.schema, settings)
            val result =
                runQueryInSession(
                    def,
                    session,
                    settings,
                    spec,
                    confirmation,
                    QueryHistoryRecording.Always,
                )
            ResolvedQueryRun(def, spec, result)
        }

    override suspend fun assessQuery(request: QueryRunRequest): QueryAssessmentResult =
        withQuerySession(request.connectionId) { def, session, settings ->
            assessQueryInSession(def, session, settings, request.spec)
        }

    override suspend fun assessQueryWithSchema(
        connectionId: String,
        resolveSpec: (ConnectionDef, Schema, Settings) -> QuerySpec,
    ): ResolvedQueryAssessment =
        withQuerySession(connectionId) { def, session, settings ->
            val spec = resolveSpec(def, session.schema, settings)
            val assessment = assessQueryInSession(def, session, settings, spec)
            ResolvedQueryAssessment(def, spec, assessment)
        }

    private suspend fun runQueryInSession(
        def: ConnectionDef,
        session: QuerySession,
        settings: Settings,
        spec: QuerySpec,
        confirmation: QueryExecutionConfirmation?,
        historyRecording: QueryHistoryRecording,
    ): QueryRunResult =
        when (
            val outcome =
                runQueryCore(
                    session.runner,
                    def,
                    spec,
                    session.schema,
                    settings,
                    confirmation,
                )
        ) {
            is QueryCoreOutcome.Success -> {
                if (historyRecording.shouldRecord()) {
                    recordHistory(
                        def.id,
                        def.name,
                        outcome.historySpec,
                        outcome.result,
                        null,
                        outcome.riskEvaluation,
                    )
                }
                QueryRunResult(outcome.result, outcome.riskEvaluation)
            }
            is QueryCoreOutcome.Failure -> {
                if (historyRecording.shouldRecord()) {
                    recordHistory(
                        def.id,
                        def.name,
                        outcome.error.historySpec ?: spec,
                        null,
                        outcome.error,
                        outcome.error.riskEvaluation,
                    )
                }
                throw QueryFailureException(outcome.error)
            }
        }

    private suspend fun assessQueryInSession(
        def: ConnectionDef,
        session: QuerySession,
        settings: Settings,
        spec: QuerySpec,
    ): QueryAssessmentResult =
        when (val outcome = assessQueryCore(session.runner, def, spec, session.schema, settings)) {
            is QueryAssessmentOutcome.Success -> {
                val assessment = outcome.assessment
                QueryAssessmentResult(
                    normalizedSpec = assessment.normalizedSpec,
                    columns = assessment.columns,
                    compiledSql = assessment.compiled.sql,
                    parameterCount = assessment.compiled.params.size,
                    warnings = assessment.warnings,
                    riskEvaluation = assessment.riskEvaluation,
                )
            }
            is QueryAssessmentOutcome.Failure -> throw QueryFailureException(outcome.error)
        }

    private suspend fun <T> withQuerySession(
        connectionId: String,
        block: suspend (def: ConnectionDef, session: QuerySession, settings: Settings) -> T,
    ): T {
        val def = configStore.get(connectionId) ?: throw ConnectionNotFoundException()
        def.validate().getOrThrow()
        val password = SecretsManager.passwordForDefinition(def).getOrThrow()
        val settings = settingsStore.load()
        val session =
            querySessionFactory?.open(def, password) ?: openDefaultQuerySession(def, password)
        return try {
            block(def, session, settings)
        } finally {
            session.close()
        }
    }

    private suspend fun openDefaultQuerySession(
        def: ConnectionDef,
        password: String,
    ): QuerySession {
        val adapter = adapterFactory.connect(def, password)
        val schema =
            try {
                adapter.introspect()
            } catch (error: Throwable) {
                runCatching { adapter.close() }.onFailure(error::addSuppressed)
                throw error
            }
        return QuerySession(
            schema = schema,
            runner = AdapterQueryRunner(adapter),
            onClose = { adapter.close() },
        )
    }

    override suspend fun listSavedQueries(): List<SavedQuery> = queryStore.listSaved()

    override suspend fun saveSavedQuery(query: SavedQuery) = queryStore.saveQuery(query)

    override suspend fun deleteSavedQuery(id: String) = queryStore.deleteSaved(id)

    override suspend fun listExploreRecipes(): List<ExploreRecipe> = recipeStore?.list().orEmpty()

    override suspend fun saveExploreRecipe(recipe: ExploreRecipe) {
        (recipeStore ?: error("Recipe store is unavailable")).save(recipe)
    }

    override suspend fun deleteExploreRecipe(id: String) {
        (recipeStore ?: error("Recipe store is unavailable")).delete(id)
    }

    override suspend fun importExploreRecipe(json: String, nowEpochSec: String): ExploreRecipe =
        (recipeStore ?: error("Recipe store is unavailable")).importJson(json, nowEpochSec)

    override suspend fun exportExploreRecipe(recipe: ExploreRecipe): String =
        (recipeStore ?: error("Recipe store is unavailable")).exportJson(recipe)

    override suspend fun listHistory(): List<HistoryEntry> = queryStore.listHistory()

    override suspend fun clearHistory() = queryStore.clearHistory()

    override suspend fun deleteHistoryEntry(id: String) = queryStore.deleteHistory(id)

    override suspend fun getSettings(): Settings = settingsStore.load()

    override suspend fun saveSettings(settings: Settings) = settingsStore.save(settings)

    private fun persistConnection(def: ConnectionDef, password: String?) {
        def.validate().getOrThrow()
        val existing = configStore.list()
        val previous = existing.firstOrNull { it.id == def.id }
        val normalizedName = def.name.trim()
        if (
            existing.any {
                it.id != def.id && it.name.trim().equals(normalizedName, ignoreCase = true)
            }
        ) {
            throw IllegalArgumentException("A connection named '$normalizedName' already exists")
        }
        if (
            previous != null &&
                previous.credentialFingerprint() != def.credentialFingerprint() &&
                password == null
        ) {
            throw IllegalArgumentException(
                "Endpoint or transport changes require the password to be re-entered",
            )
        }
        if (previous == null && password == null) {
            throw IllegalArgumentException("A password is required when creating a connection")
        }
        configStore.save(def)
        if (password != null) {
            SecretsManager.savePasswordForDefinition(def, password).getOrElse { error ->
                if (previous != null) configStore.save(previous) else configStore.delete(def.id)
                throw IllegalStateException(error.message)
            }
        }
    }

    private fun recordHistory(
        connectionId: String,
        connectionName: String,
        spec: QuerySpec,
        result: QueryResult?,
        error: com.safedb.query.QueryCoreError?,
        riskEvaluation: com.safedb.query.QueryRiskEvaluation? = null,
    ) {
        runCatching {
            queryStore.addHistory(
                HistoryEntry(
                    id = UUID.randomUUID().toString(),
                    connectionId = connectionId,
                    connectionName = connectionName,
                    spec = spec,
                    rowCount = result?.rowCount ?: 0,
                    warnings = result?.warnings ?: error?.warnings.orEmpty(),
                    error = error?.message,
                    timestamp = Instant.now().epochSecond.toString(),
                    riskScoreVersion = riskEvaluation?.finalAssessment?.scoreVersion,
                    riskStaticScore = riskEvaluation?.staticAssessment?.score,
                    riskFinalScore = riskEvaluation?.finalAssessment?.score,
                    riskSeverity = riskEvaluation?.finalAssessment?.severity?.name,
                    riskSignalCodes =
                        riskEvaluation
                            ?.finalAssessment
                            ?.signals
                            .orEmpty()
                            .map { it.code.name }
                            .distinct(),
                    riskUncertaintyCodes =
                        riskEvaluation
                            ?.finalAssessment
                            ?.uncertainties
                            .orEmpty()
                            .map { it.code }
                            .distinct(),
                    riskPlanStatus = riskEvaluation?.planStatus?.name,
                    riskPlanReason = riskEvaluation?.planUnavailableReason?.name,
                    riskGateState = riskEvaluation?.decision?.state?.name,
                    riskOptimizerCost = riskEvaluation?.optimizerCost,
                    riskConfirmationCodes =
                        riskEvaluation
                            ?.confirmationRequirement
                            ?.confirmation
                            ?.reasonCodes
                            .orEmpty()
                            .map { it.name }
                            .sorted(),
                    riskConfirmationAccepted =
                        riskEvaluation?.confirmationRequirement?.let {
                            riskEvaluation.confirmationAccepted
                        },
                ),
            )
        }
    }

    private class AdapterQueryRunner(private val adapter: ConnectedAdapter) : QueryRunner {
        override suspend fun explain(compiled: CompiledQuery, timeoutMs: Int): ExplainResult =
            adapter.explain(compiled, timeoutMs)

        override suspend fun executeQuery(
            compiled: CompiledQuery,
            timeoutMs: Int,
        ): Outcome<QueryResult> =
            try {
                Outcome.ok(adapter.executeQuery(compiled, timeoutMs))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Outcome.err(formatQueryExecutionError(error, timeoutMs))
            }
    }
}

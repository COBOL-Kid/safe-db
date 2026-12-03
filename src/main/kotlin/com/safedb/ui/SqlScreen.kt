package com.safedb.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.TableRows
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import com.safedb.SchemaSelectionIntent
import com.safedb.model.ConnectionDef
import com.safedb.model.Dialect
import com.safedb.model.Outcome
import com.safedb.model.Schema
import com.safedb.model.Settings
import com.safedb.model.displayName
import com.safedb.query.evaluateQueryRisk
import com.safedb.query.sql.SqlParseResult
import com.safedb.query.sql.lineColOf
import com.safedb.query.sql.mySqlBackslashEscapes
import com.safedb.query.sql.parseSqlToSpec
import com.safedb.ui.components.BannerKind
import com.safedb.ui.components.EmptyState
import com.safedb.ui.components.MessageBanner
import com.safedb.ui.components.PrimaryButton
import com.safedb.ui.components.SecondaryButton
import com.safedb.ui.theme.SafeDbTheme
import com.safedb.viewmodel.BuilderQuerySample
import com.safedb.viewmodel.SchemaViewModel
import com.safedb.viewmodel.SqlEditorViewModel

internal fun parsedSqlSpec(
    text: String,
    dialect: Dialect?,
    schema: Schema?,
    defaultSchema: String?,
    mySqlBackslashEscapes: Boolean? = null,
): SqlParseResult? {
    if (dialect == null || schema == null || text.isBlank()) return null
    return parseSqlToSpec(text, dialect, schema, defaultSchema, mySqlBackslashEscapes)
}

// Single parse site, shared with App.kt so Explore staleness/refresh sees the same spec the SQL
// screen would run. A schema loaded for another connection would resolve tables and columns the
// active database may not have, so it only counts once it matches that connection.
@Composable
internal fun rememberSqlParseResult(
    sqlText: String,
    connection: ConnectionDef?,
    schemaViewModel: SchemaViewModel,
): SqlParseResult? {
    val schema =
        schemaViewModel.schema.takeIf {
            connection != null && schemaViewModel.loadedConnectionId == connection.id
        }
    val defaultSchema = schemaViewModel.selectedSchema
    val dialect = connection?.dialect
    val backslashEscapes = connection?.let(::mySqlBackslashEscapes)
    return remember(sqlText, dialect, backslashEscapes, schema, defaultSchema) {
        parsedSqlSpec(sqlText, dialect, schema, defaultSchema, backslashEscapes)
    }
}

@Composable
internal fun SqlScreen(
    connection: ConnectionDef?,
    connections: List<ConnectionDef>,
    sqlViewModel: SqlEditorViewModel,
    schemaViewModel: SchemaViewModel,
    schemaSelection: SchemaSelectionIntent,
    schemaHistoryError: String?,
    settings: Settings,
    parseResult: SqlParseResult?,
    builderBusy: Boolean,
    onConnectionSelected: (ConnectionDef) -> Unit,
    onSchemaSelected: (String) -> Unit,
    onUnavailableSchemaSelection: (SchemaSelectionIntent) -> Unit,
    onDismissSchemaHistoryError: () -> Unit,
    onOpenExplore: (BuilderQuerySample) -> Unit,
    onOpenConnections: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fallbackWarning =
        rememberSchemaLoad(
            connection = connection,
            schemaViewModel = schemaViewModel,
            schemaSelection = schemaSelection,
            onUnavailableSchemaSelection = onUnavailableSchemaSelection,
        )

    val schema =
        schemaViewModel.schema.takeIf {
            connection != null && schemaViewModel.loadedConnectionId == connection.id
        }
    val selectedSchema = schemaViewModel.selectedSchema
    val dialect = connection?.dialect
    val parsedSpec = (parseResult as? SqlParseResult.Success)?.spec
    val parseIssues = (parseResult as? SqlParseResult.Failure)?.issues.orEmpty()

    LaunchedEffect(parsedSpec) { sqlViewModel.onParsedSpecChanged(parsedSpec) }

    val preliminaryRisk =
        remember(parsedSpec, schema, settings, dialect) {
            if (parsedSpec == null || schema == null || dialect == null) null
            else evaluateQueryRisk(parsedSpec, schema, settings, dialect)
        }
    val preliminaryEvaluation = (preliminaryRisk as? Outcome.Ok)?.value
    val riskValidationError = (preliminaryRisk as? Outcome.Err)?.message
    val finalRiskEvaluation = sqlViewModel.riskEvaluationFor(connection?.id, parsedSpec)
    val currentSample = sqlViewModel.currentSample(connection?.id, parsedSpec)
    val pendingConfirmation = sqlViewModel.pendingConfirmationFor(connection?.id, parsedSpec)

    // A builder run holds the same app-wide slot: one live query at a time.
    val canRun =
        connection != null &&
            schema != null &&
            parsedSpec != null &&
            riskValidationError == null &&
            !sqlViewModel.running &&
            !builderBusy &&
            !sqlViewModel.pendingRiskGateFor(connection.id, parsedSpec) &&
            pendingConfirmation == null

    // Text this composition's parseResult was produced from; run() rejects the snapshot if the
    // editor has moved on before the callback was recomposed, so a stale Ctrl/Cmd+Enter can never
    // submit a query the editor no longer shows.
    val parsedSourceText = sqlViewModel.text.text

    fun runQuery() {
        val connectionId = connection?.id ?: return
        val spec = parsedSpec ?: return
        if (!canRun) return
        sqlViewModel.run(connectionId, spec, sourceText = parsedSourceText)
    }

    if (pendingConfirmation != null) {
        QueryConfirmationDialog(
            requirement = pendingConfirmation,
            otherEditorBusy = builderBusy,
            connectionId = connection?.id,
            onConfirm = { sqlViewModel.confirmPendingExecution(it, parsedSpec) },
            onDismiss = sqlViewModel::dismissPendingConfirmation,
        )
    }

    var dismissSignal by remember { mutableIntStateOf(0) }
    var rootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var editorCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .background(SafeDbTheme.colors.workspaceBackground)
                .onGloballyPositioned { rootCoords = it }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.type == PointerEventType.Press) {
                                val pos = event.changes.firstOrNull()?.position
                                val root = rootCoords?.takeIf { it.isAttached }
                                val editor = editorCoords?.takeIf { it.isAttached }
                                if (pos != null && root != null && editor != null) {
                                    // Convert Column-local pointer coords across Sidebar to root.
                                    val rootPos = root.localToRoot(pos)
                                    if (!editor.boundsInRoot().contains(rootPos)) {
                                        dismissSignal += 1
                                    }
                                }
                            }
                        }
                    }
                },
    ) {
        val riskIndicator =
            if (
                connection != null &&
                    (parsedSpec != null || sqlViewModel.running || finalRiskEvaluation != null)
            ) {
                queryRiskIndicatorText(
                    preliminary = preliminaryEvaluation?.staticAssessment,
                    evaluation = finalRiskEvaluation,
                    running = sqlViewModel.running,
                    gate = settings.queryRiskGate,
                    validationNotice = riskValidationError?.let(::BuilderValidationNotice),
                    runAvailable = canRun,
                )
            } else {
                null
            }
        val gateIndicator = riskGateIndicatorText(settings.queryRiskGate)
        WorkspaceScreenHeader(
            icon = Icons.Outlined.Code,
            title = "SQL",
            subtitle =
                connection?.let {
                    buildString {
                        append(it.database)
                        if (selectedSchema != null) append(" · $selectedSchema")
                        append(" · ${it.dialect.displayName()}")
                    }
                },
            connection = connection,
            connections = connections,
            selectedSchema = selectedSchema,
            schemaOptions = schemaViewModel.schemaOptions,
            contentSpacing = 6.dp,
            onConnectionSelected = onConnectionSelected,
            onSchemaSelected = { selected ->
                fallbackWarning.value = null
                schemaViewModel.selectSchema(selected)
                onSchemaSelected(selected)
            },
            trailingActions = {
                PrimaryButton(
                    onClick = ::runQuery,
                    enabled = canRun,
                    modifier = Modifier.wrapContentWidth(),
                ) {
                    Text("Run", softWrap = false)
                }
            },
            bottomContent = {
                Text(
                    riskIndicator?.let { "$it · $gateIndicator" } ?: gateIndicator,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        )

        fallbackWarning.value?.let { MessageBanner(it, BannerKind.WARNING) }
        SchemaHistoryErrorBanner(schemaHistoryError, onDismiss = onDismissSchemaHistoryError)

        when {
            connection == null ->
                EmptyState(
                    icon = Icons.Outlined.Code,
                    title = "Choose a database to query",
                    action = {
                        SecondaryButton(onClick = onOpenConnections) { Text("Open Connections") }
                    },
                )
            schemaViewModel.error != null ->
                EmptyState(
                    icon = Icons.Outlined.Code,
                    title = "Could not load this schema",
                    subtitle = schemaViewModel.error,
                )
            schemaViewModel.loading || schema == null ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Text(
                            "Loading schema…",
                            modifier = Modifier.padding(top = 12.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            else ->
                SqlWorkspace(
                    sqlViewModel = sqlViewModel,
                    schema = schema,
                    selectedSchema = selectedSchema,
                    dialect = dialect,
                    backslashEscapes = mySqlBackslashEscapes(connection),
                    parseIssues = parseIssues,
                    riskValidationError = riskValidationError,
                    finalRiskEvaluation = finalRiskEvaluation,
                    currentSample = currentSample,
                    dismissSignal = dismissSignal,
                    onEditorPositioned = { editorCoords = it },
                    onRun = ::runQuery,
                    onOpenExplore = onOpenExplore,
                )
        }
    }
}

@Composable
private fun SqlWorkspace(
    sqlViewModel: SqlEditorViewModel,
    schema: Schema?,
    selectedSchema: String?,
    dialect: Dialect?,
    backslashEscapes: Boolean?,
    parseIssues: List<com.safedb.query.sql.SqlIssue>,
    riskValidationError: String?,
    finalRiskEvaluation: com.safedb.query.QueryRiskEvaluation?,
    currentSample: BuilderQuerySample?,
    dismissSignal: Int,
    onEditorPositioned: (LayoutCoordinates) -> Unit,
    onRun: () -> Unit,
    onOpenExplore: (BuilderQuerySample) -> Unit,
) {
    val text = sqlViewModel.text
    Column(modifier = Modifier.fillMaxSize()) {
        SqlEditor(
            value = text,
            onValueChange = sqlViewModel::onTextChanged,
            dialect = dialect,
            backslashEscapes = backslashEscapes,
            dismissSignal = dismissSignal,
            schema = schema,
            defaultSchema = selectedSchema,
            enabled = true,
            onRun = onRun,
            modifier =
                Modifier.fillMaxWidth()
                    .height(190.dp)
                    .padding(horizontal = 24.dp)
                    .padding(top = 16.dp)
                    .onGloballyPositioned(onEditorPositioned),
        )

        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            parseIssues.forEach { issue ->
                MessageBanner(text = issueBannerText(text.text, issue), kind = BannerKind.ERROR)
            }
            riskValidationError?.let { error ->
                MessageBanner(text = error, kind = BannerKind.ERROR)
            }
            sqlViewModel.error?.let { error ->
                MessageBanner(text = error, kind = BannerKind.ERROR) {
                    SecondaryButton(onClick = sqlViewModel::dismissError) { Text("Dismiss") }
                }
            }
            sqlViewModel.discardedRunNotice?.let { notice ->
                MessageBanner(text = notice, kind = BannerKind.INFO) {
                    SecondaryButton(onClick = sqlViewModel::dismissDiscardedRunNotice) {
                        Text("Dismiss")
                    }
                }
            }
            planSafeguardBannerText(finalRiskEvaluation)?.let { bannerText ->
                MessageBanner(
                    text = bannerText,
                    kind =
                        if (finalRiskEvaluation?.confirmationRequirement != null) {
                            BannerKind.WARNING
                        } else {
                            BannerKind.INFO
                        },
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Box(modifier = Modifier.fillMaxSize()) {
            // Render only the sample that still matches the editor's parsed spec. Showing raw
            // results would leave the previous query's rows sitting under freshly edited SQL.
            when {
                sqlViewModel.running ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Text(
                                "Running query…",
                                modifier = Modifier.padding(top = 12.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                currentSample != null ->
                    ResultsTable(
                        result = currentSample.result,
                        tables = currentSample.spec.tables,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        PrimaryButton(onClick = { onOpenExplore(currentSample) }) {
                            Text("Explore")
                        }
                    }
                else ->
                    EmptyState(
                        icon = Icons.Outlined.TableRows,
                        title = "No results yet",
                        subtitle = "Write a SELECT above and run it to see a bounded sample here.",
                    )
            }
        }
    }
}

private fun issueBannerText(text: String, issue: com.safedb.query.sql.SqlIssue): String {
    val span = issue.span ?: return issue.message
    val (line, col) = lineColOf(text, span.start)
    return "Line $line:$col — ${issue.message}"
}

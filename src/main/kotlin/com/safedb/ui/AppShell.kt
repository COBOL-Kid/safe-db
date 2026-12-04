package com.safedb.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.safedb.ActiveConnectionOrigin
import com.safedb.AppRoute
import com.safedb.AppState
import com.safedb.SchemaSelectionIntent
import com.safedb.SchemaSelectionSource
import com.safedb.model.ConnectionDef
import com.safedb.model.QuerySpec
import com.safedb.model.Settings
import com.safedb.query.sql.SqlParseResult
import com.safedb.resolveConnectionSchemaSelection
import com.safedb.resolveQuerySchemaSelection
import com.safedb.ui.components.ConfirmDialog
import com.safedb.ui.theme.SafeDbTheme
import com.safedb.viewmodel.AppViewModel
import com.safedb.viewmodel.ExploreOrigin

@Composable
fun AppShell(
    appState: AppState,
    viewModel: AppViewModel,
    sqlParseResult: SqlParseResult?,
    modifier: Modifier = Modifier,
) {
    var sidebarCollapsed by rememberSaveable { mutableStateOf(false) }
    AppShellContent(
        appState = appState,
        viewModel = viewModel,
        sqlParseResult = sqlParseResult,
        sidebarCollapsed = sidebarCollapsed,
        onSidebarCollapsedChange = { sidebarCollapsed = it },
        modifier = modifier,
    )
}

@Composable
internal fun AppShellContent(
    appState: AppState,
    viewModel: AppViewModel,
    sqlParseResult: SqlParseResult?,
    sidebarCollapsed: Boolean,
    onSidebarCollapsedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val route by appState.route.collectAsState()
    val settingsOpen by appState.settingsOpen.collectAsState()
    val initialLoading by viewModel.initialLoading.collectAsState()
    val activeConnectionId by appState.activeConnectionId.collectAsState()
    val activeConnectionOrigin by appState.activeConnectionOrigin.collectAsState()
    val connectionFormRequest by appState.connectionFormRequest.collectAsState()
    val schemaSelection by appState.schemaSelection.collectAsState()
    val settings by viewModel.settings.settings.collectAsState()
    val schemaHistoryError by viewModel.settings.schemaHistoryError.collectAsState()
    val connections by viewModel.connections.connections.collectAsState()
    val recipeApplyNotice by viewModel.recipeApplyNotice.collectAsState()
    val queryRestoreError by viewModel.queryRestoreError.collectAsState()
    val isDark = settings.isDark()
    val activeConnection = connections.firstOrNull { it.id == activeConnectionId }
    val databaseReachability by viewModel.databaseReachability.collectAsState()
    // Keyed on id plus credentials so a list reload of the same connection does not re-probe.
    LaunchedEffect(activeConnection?.id, activeConnection?.credentialFingerprint()) {
        viewModel.refreshDatabaseReachability(activeConnection)
    }
    val rawSchemaHandlers =
        remember(settings, activeConnectionId) {
            connectionSchemaHandlers(appState, viewModel, settings, activeConnectionId)
        }

    // Every route's connection picker goes through one confirm-and-clear path. A builder draft is
    // bound to the connection it was built against, so letting any other surface switch underneath
    // it would leave a canvas that can be run against a database it was never written for.
    var pendingConnectionSwitch by remember { mutableStateOf<PendingConnectionSwitch?>(null) }
    var defaultLocationCancelSignal by remember { mutableStateOf(0) }

    fun switchConnection(target: ConnectionDef, thenNavigate: AppRoute? = null) {
        viewModel.cancelPendingQueryRestore()
        viewModel.query.clear()
        viewModel.dismissRecipeApplyNotice()
        pendingConnectionSwitch = null
        rawSchemaHandlers.onConnectionSelected(target)
        thenNavigate?.let(appState::navigate)
    }

    fun selectConnection(target: ConnectionDef, thenNavigate: AppRoute? = null) {
        val plan =
            planConnectionSwitch(
                builderConnectionSwitchDecision(
                    activeConnectionId = activeConnectionId,
                    targetConnectionId = target.id,
                    hasDraft = viewModel.query.canvasTables.isNotEmpty(),
                ),
                thenNavigate,
            )
        when {
            plan.awaitConfirm ->
                pendingConnectionSwitch =
                    PendingConnectionSwitch.SelectConnection(target, plan.navigateOnCommit)
            plan.switchNow -> switchConnection(target, plan.navigateOnCommit)
            else -> plan.navigateOnCommit?.let(appState::navigate)
        }
    }

    val schemaHandlers =
        rawSchemaHandlers.copy(onConnectionSelected = { target -> selectConnection(target) })

    fun restoreQuery(connectionId: String, spec: QuerySpec) {
        val restoredSelection = resolveQuerySchemaSelection(spec)
        viewModel.restoreQueryForConnection(connectionId, spec, restoredSelection) { restored ->
            if (restored && viewModel.connections.connections.value.any { it.id == connectionId }) {
                appState.setActiveConnection(connectionId, restoredSelection)
                appState.navigate(AppRoute.Builder)
            }
        }
    }

    SettingsPanel(
        open = shouldShowSettingsPanel(settingsOpen, initialLoading),
        viewModel = viewModel.settings,
        connections = connections,
        onDefaultLocationChanged = { connectionId, schema ->
            appState.activateDefaultConnection(connectionId, schema)
        },
        onDefaultLocationCleared = appState::clearDefaultConnection,
        onClose = appState::closeSettings,
        confirmDefaultLocationSwitch = { targetConnectionId ->
            shouldConfirmDefaultLocationSwitch(
                activeConnectionId = activeConnectionId,
                activeConnectionOrigin = activeConnectionOrigin,
                hasDraft = viewModel.query.canvasTables.isNotEmpty(),
                targetConnectionId = targetConnectionId,
            )
        },
        onRequestDefaultLocationChange = { connectionId, schema ->
            val target = connections.firstOrNull { it.id == connectionId }
            if (target != null) {
                pendingConnectionSwitch =
                    PendingConnectionSwitch.ChangeDefaultLocation(target, schema)
            }
        },
        onRequestDefaultLocationClear = {
            pendingConnectionSwitch = PendingConnectionSwitch.ClearDefaultLocation
        },
        defaultLocationCancelSignal = defaultLocationCancelSignal,
    )

    // Render after SettingsPanel so the confirmation modal stacks above the Settings dialog.
    ConnectionSwitchConfirmDialog(
        pending = pendingConnectionSwitch,
        onConfirm = { switch ->
            when (switch) {
                is PendingConnectionSwitch.SelectConnection ->
                    switchConnection(switch.target, switch.thenNavigate)
                is PendingConnectionSwitch.ChangeDefaultLocation -> {
                    pendingConnectionSwitch = null
                    viewModel.settings.saveDefaultLocation(switch.target.id, switch.schema) {
                        viewModel.query.clear()
                        viewModel.dismissRecipeApplyNotice()
                        appState.activateDefaultConnection(switch.target.id, switch.schema)
                    }
                }
                PendingConnectionSwitch.ClearDefaultLocation -> {
                    pendingConnectionSwitch = null
                    viewModel.settings.clearDefaultLocation {
                        viewModel.query.clear()
                        viewModel.dismissRecipeApplyNotice()
                        appState.clearDefaultConnection()
                    }
                }
            }
        },
        onCancel = {
            val wasSettingsSwitch =
                pendingConnectionSwitch is PendingConnectionSwitch.ChangeDefaultLocation ||
                    pendingConnectionSwitch is PendingConnectionSwitch.ClearDefaultLocation
            pendingConnectionSwitch = null
            if (wasSettingsSwitch) {
                defaultLocationCancelSignal += 1
            }
        },
    )

    Row(modifier = modifier.fillMaxSize()) {
        Sidebar(
            route = route,
            isDark = isDark,
            collapsed = sidebarCollapsed,
            reachability = databaseReachability,
            hasActiveConnection = activeConnection != null,
            onCollapsedChange = onSidebarCollapsedChange,
            onNavigate = appState::navigate,
            onOpenSettings = appState::openSettings,
            onToggleTheme = viewModel.settings::toggleTheme,
        )

        Surface(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            color = SafeDbTheme.colors.workspaceBackground,
        ) {
            when (route) {
                AppRoute.Home ->
                    HomeScreen(
                        viewModel = viewModel,
                        activeConnectionId = activeConnectionId,
                        reachability = databaseReachability,
                        onNavigate = appState::navigate,
                        onNewConnection = appState::requestNewConnectionForm,
                        onSelectConnection = { target, routeAfter ->
                            selectConnection(target, routeAfter)
                        },
                        onOpenSavedQuery = { savedQuery ->
                            restoreQuery(savedQuery.connectionId, savedQuery.spec)
                        },
                        onOpenHistoryEntry = { entry ->
                            restoreQuery(entry.connectionId, entry.spec)
                        },
                        onOpenSettings = appState::openSettings,
                        queryRestoreError = queryRestoreError,
                        onDismissQueryRestoreError = viewModel::dismissQueryRestoreError,
                    )
                AppRoute.Connections ->
                    ConnectionsScreen(
                        viewModel = viewModel.connections,
                        connectionFormRequest = connectionFormRequest,
                        onConnectionFormRequestConsumed = appState::consumeConnectionFormRequest,
                        activeConnectionId = activeConnectionId,
                        defaultConnectionId = settings.defaultConnectionId,
                        onSelectConnection = { target -> selectConnection(target) },
                        onDeleted = { id -> handleConnectionDeleted(appState, viewModel, id) },
                        onConnectionChanged = { id ->
                            handleConnectionChanged(appState, viewModel, id)
                        },
                    )
                AppRoute.Builder ->
                    BuilderScreen(
                        connection = activeConnection,
                        connections = connections,
                        queryViewModel = viewModel.query,
                        savedQueriesViewModel = viewModel.savedQueries,
                        recipesViewModel = viewModel.recipes,
                        schemaViewModel = viewModel.schema,
                        schemaSelection = schemaSelection,
                        schemaHistoryError = schemaHistoryError,
                        settings = settings,
                        sqlBusy = viewModel.sqlEditor.occupiesQuerySlot,
                        onConnectionSelected = schemaHandlers.onConnectionSelected,
                        onSchemaSelected = schemaHandlers.onSchemaSelected,
                        onUnavailableSchemaSelection = schemaHandlers.onUnavailableSchemaSelection,
                        onDismissSchemaHistoryError = schemaHandlers.onDismissSchemaHistoryError,
                        onOpenExplore = {
                            val sample = viewModel.query.currentSample(activeConnection?.id)
                            if (activeConnection != null && sample != null) {
                                viewModel.openExplore(activeConnection, sample)
                            }
                        },
                        onOpenSettings = appState::openSettings,
                        onApplyRecipe = { recipe, targetConnection ->
                            val querySpec = recipe.querySpec
                            if (querySpec != null) {
                                val resolvedSelection = resolveQuerySchemaSelection(querySpec)
                                viewModel.runRecipe(targetConnection, recipe) {
                                    appState.setActiveConnection(
                                        targetConnection.id,
                                        resolvedSelection,
                                    )
                                }
                            } else {
                                val sample = viewModel.query.currentSample(targetConnection.id)
                                if (sample != null) {
                                    viewModel.openExploreRecipe(targetConnection, sample, recipe)
                                }
                            }
                        },
                        recipeApplyNotice = recipeApplyNotice,
                        onDismissRecipeApplyNotice = viewModel::dismissRecipeApplyNotice,
                        queryRestoreError = queryRestoreError,
                        onDismissQueryRestoreError = viewModel::dismissQueryRestoreError,
                    )
                AppRoute.Sql ->
                    SqlScreen(
                        connection = activeConnection,
                        connections = connections,
                        sqlViewModel = viewModel.sqlEditor,
                        schemaViewModel = viewModel.schema,
                        schemaSelection = schemaSelection,
                        schemaHistoryError = schemaHistoryError,
                        settings = settings,
                        parseResult = sqlParseResult,
                        builderBusy = viewModel.query.occupiesQuerySlot,
                        onConnectionSelected = schemaHandlers.onConnectionSelected,
                        onSchemaSelected = schemaHandlers.onSchemaSelected,
                        onUnavailableSchemaSelection = schemaHandlers.onUnavailableSchemaSelection,
                        onDismissSchemaHistoryError = schemaHandlers.onDismissSchemaHistoryError,
                        onOpenExplore = { sample ->
                            val target = connections.firstOrNull { it.id == sample.connectionId }
                            if (target != null) {
                                viewModel.openExplore(target, sample, ExploreOrigin.Sql)
                            }
                        },
                        onOpenConnections = { appState.navigate(AppRoute.Connections) },
                    )
                AppRoute.Map ->
                    SchemaMapScreen(
                        connection = activeConnection,
                        connections = connections,
                        mapViewModel = viewModel.schemaMap,
                        schemaViewModel = viewModel.schema,
                        schemaSelection = schemaSelection,
                        schemaHistoryError = schemaHistoryError,
                        onConnectionSelected = schemaHandlers.onConnectionSelected,
                        onSchemaSelected = schemaHandlers.onSchemaSelected,
                        onUnavailableSchemaSelection = schemaHandlers.onUnavailableSchemaSelection,
                        onDismissSchemaHistoryError = schemaHandlers.onDismissSchemaHistoryError,
                        onRetry = viewModel.schema::clear,
                        onOpenConnections = { appState.navigate(AppRoute.Connections) },
                    )
                AppRoute.History ->
                    HistoryScreen(
                        viewModel = viewModel,
                        onRerun = { entry -> restoreQuery(entry.connectionId, entry.spec) },
                        onNavigate = appState::navigate,
                        queryRestoreError = queryRestoreError,
                        onDismissQueryRestoreError = viewModel::dismissQueryRestoreError,
                    )
            }
        }
    }
}

internal fun shouldShowSettingsPanel(requested: Boolean, initialLoading: Boolean): Boolean =
    requested && !initialLoading

internal fun handleConnectionDeleted(
    appState: AppState,
    viewModel: AppViewModel,
    id: String,
) {
    viewModel.cancelPendingQueryRestore()
    if (appState.clearActiveConnectionIf(id)) {
        viewModel.query.clear()
        viewModel.dismissRecipeApplyNotice()
    }
    viewModel.schema.invalidateConnection(id)
    viewModel.settings.clearDefaultIfConnection(id)
}

internal fun handleConnectionChanged(
    appState: AppState,
    viewModel: AppViewModel,
    id: String,
) {
    viewModel.cancelPendingQueryRestore()
    if (appState.clearActiveConnectionIf(id)) {
        viewModel.query.clear()
        viewModel.dismissRecipeApplyNotice()
    }
    viewModel.schema.invalidateConnection(id)
    viewModel.settings.clearSchemaSelectionsForConnection(id)
}

internal fun shouldConfirmDefaultLocationSwitch(
    activeConnectionId: String?,
    activeConnectionOrigin: ActiveConnectionOrigin?,
    hasDraft: Boolean,
    targetConnectionId: String?,
): Boolean =
    activeConnectionOrigin == ActiveConnectionOrigin.Default &&
        hasDraft &&
        activeConnectionId != targetConnectionId

internal data class ConnectionSchemaHandlers(
    val onConnectionSelected: (ConnectionDef) -> Unit,
    val onSchemaSelected: (String) -> Unit,
    val onUnavailableSchemaSelection: (SchemaSelectionIntent) -> Unit,
    val onDismissSchemaHistoryError: () -> Unit,
)

internal sealed interface PendingConnectionSwitch {
    data class SelectConnection(
        val target: ConnectionDef,
        val thenNavigate: AppRoute?,
    ) : PendingConnectionSwitch

    data class ChangeDefaultLocation(
        val target: ConnectionDef,
        val schema: String,
    ) : PendingConnectionSwitch

    data object ClearDefaultLocation : PendingConnectionSwitch
}

internal fun connectionSchemaHandlers(
    appState: AppState,
    viewModel: AppViewModel,
    settings: Settings,
    activeConnectionId: String?,
): ConnectionSchemaHandlers =
    ConnectionSchemaHandlers(
        onConnectionSelected = { connection ->
            appState.setActiveConnection(
                connection.id,
                resolveConnectionSchemaSelection(connection.id, settings),
            )
        },
        onSchemaSelected = { schema ->
            activeConnectionId?.let { connectionId ->
                appState.setActiveSchema(schema)
                viewModel.settings.rememberLastSchema(connectionId, schema)
            }
        },
        onUnavailableSchemaSelection = { selection ->
            activeConnectionId?.let { connectionId ->
                if (selection.source == SchemaSelectionSource.ConnectionHistory) {
                    viewModel.settings.forgetLastSchema(connectionId)
                }
            }
        },
        onDismissSchemaHistoryError = viewModel.settings::clearSchemaHistoryError,
    )

@Composable
internal fun ConnectionSwitchConfirmDialog(
    pending: PendingConnectionSwitch?,
    onConfirm: (PendingConnectionSwitch) -> Unit,
    onCancel: () -> Unit,
) {
    pending?.let { switch ->
        val (title, message, confirmLabel) =
            when (switch) {
                is PendingConnectionSwitch.SelectConnection ->
                    Triple(
                        "Switch connection?",
                        "Switching to ${switch.target.name} clears the current query canvas and results. " +
                            "Saved queries are not affected.",
                        "Switch and clear",
                    )
                is PendingConnectionSwitch.ChangeDefaultLocation ->
                    Triple(
                        "Switch connection?",
                        "Changing the default query location to ${switch.target.name} (${switch.schema}) " +
                            "clears the current query canvas and results. Saved queries are not affected.",
                        "Switch and clear",
                    )
                PendingConnectionSwitch.ClearDefaultLocation ->
                    Triple(
                        "Clear default connection?",
                        "Clearing the default query location clears the active connection, current query " +
                            "canvas, and results. Saved queries are not affected.",
                        "Clear and continue",
                    )
            }
        ConfirmDialog(
            open = true,
            title = title,
            message = message,
            confirmLabel = confirmLabel,
            onConfirm = { onConfirm(switch) },
            onCancel = onCancel,
        )
    }
}

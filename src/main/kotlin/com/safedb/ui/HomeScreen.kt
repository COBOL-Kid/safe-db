package com.safedb.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.safedb.AppRoute
import com.safedb.model.ConnectionDef
import com.safedb.model.HistoryEntry
import com.safedb.model.QueryRiskGate
import com.safedb.model.SavedQuery
import com.safedb.model.Settings
import com.safedb.model.displayName
import com.safedb.ui.components.BannerKind
import com.safedb.ui.components.ConfirmDialog
import com.safedb.ui.components.DeleteIconButton
import com.safedb.ui.components.MessageBanner
import com.safedb.ui.components.PrimaryButton
import com.safedb.ui.components.SecondaryButton
import com.safedb.ui.components.SectionLabel
import com.safedb.ui.components.StatusChip
import com.safedb.ui.components.StatusChipKind
import com.safedb.ui.theme.ChipShape
import com.safedb.ui.theme.DataMono
import com.safedb.ui.theme.SafeDbTheme
import com.safedb.ui.theme.ScreenHeaderHorizontalPadding
import com.safedb.ui.theme.TitleHeaderVerticalPadding
import com.safedb.ui.util.dialectBadgeCode
import com.safedb.ui.util.formatTime
import com.safedb.ui.util.summarizeSpec
import com.safedb.viewmodel.AppViewModel
import com.safedb.viewmodel.DatabaseReachability

private const val MAX_HOME_RECENT_RUNS = 8
private val HOME_SPLIT_BREAKPOINT = 820.dp

@Composable
fun HomeScreen(
    viewModel: AppViewModel,
    onNavigate: (AppRoute) -> Unit,
    onNewConnection: () -> Unit,
    onOpenSavedQuery: (SavedQuery) -> Unit,
    activeConnectionId: String? = null,
    reachability: DatabaseReachability = DatabaseReachability.Disconnected,
    onSelectConnection: (ConnectionDef, AppRoute?) -> Unit = { _, _ -> },
    onOpenHistoryEntry: (HistoryEntry) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    queryRestoreError: String? = null,
    onDismissQueryRestoreError: () -> Unit = viewModel::dismissQueryRestoreError,
) {
    val initialLoading by viewModel.initialLoading.collectAsState()
    val connections by viewModel.connections.connections.collectAsState()
    val savedQueries by viewModel.savedQueries.queries.collectAsState()
    val savedQueryError by viewModel.savedQueries.error.collectAsState()
    val historyEntries by viewModel.history.entries.collectAsState()
    val settings by viewModel.settings.settings.collectAsState()
    val vmQueryRestoreError by viewModel.queryRestoreError.collectAsState()
    val visibleQueryRestoreError = queryRestoreError ?: vmQueryRestoreError
    var deleteTargetId by remember { mutableStateOf<String?>(null) }

    val activeConnection = connections.firstOrNull { it.id == activeConnectionId }
    val recentRuns = remember(historyEntries) { historyEntries.take(MAX_HOME_RECENT_RUNS) }

    ConfirmDialog(
        open = deleteTargetId != null,
        title = "Delete saved query?",
        message = "This saved query will be permanently removed.",
        destructive = true,
        onConfirm = {
            deleteTargetId?.let(viewModel.savedQueries::delete)
            deleteTargetId = null
        },
        onCancel = { deleteTargetId = null },
    )

    if (initialLoading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        HomeHeaderBar(
            activeConnection = activeConnection,
            hasConnections = connections.isNotEmpty(),
            onNewConnection = onNewConnection,
        )

        GuardrailStatusStrip(
            activeConnection = activeConnection,
            reachability = reachability,
            settings = settings,
            onOpenSettings = onOpenSettings,
        )

        if (savedQueryError != null || visibleQueryRestoreError != null) {
            Column(
                modifier =
                    Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = ScreenHeaderHorizontalPadding, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                savedQueryError?.let { error ->
                    MessageBanner(text = error, kind = BannerKind.ERROR)
                }
                visibleQueryRestoreError?.let { error ->
                    MessageBanner(text = error, kind = BannerKind.ERROR) {
                        SecondaryButton(onClick = onDismissQueryRestoreError) { Text("Dismiss") }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }

        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (maxWidth >= HOME_SPLIT_BREAKPOINT) {
                Row(modifier = Modifier.fillMaxSize()) {
                    ConnectionsPane(
                        connections = connections,
                        activeConnectionId = activeConnectionId,
                        defaultConnectionId = settings.defaultConnectionId,
                        onSelectConnection = onSelectConnection,
                        onNewConnection = onNewConnection,
                        onManageConnections = { onNavigate(AppRoute.Connections) },
                        modifier =
                            Modifier.weight(0.42f)
                                .fillMaxHeight()
                                .background(SafeDbTheme.colors.workspaceCanvas)
                                .verticalScroll(rememberScrollState()),
                    )

                    Box(
                        modifier =
                            Modifier.width(1.dp)
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.outlineVariant),
                    )

                    ActivityPane(
                        connections = connections,
                        hasActiveConnection = activeConnection != null,
                        savedQueries = savedQueries,
                        recentRuns = recentRuns,
                        hasMoreHistory = historyEntries.isNotEmpty(),
                        onOpenSavedQuery = onOpenSavedQuery,
                        onDeleteSavedQuery = { deleteTargetId = it },
                        onOpenHistoryEntry = onOpenHistoryEntry,
                        onNavigate = onNavigate,
                        modifier =
                            Modifier.weight(0.58f)
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.surface)
                                .verticalScroll(rememberScrollState()),
                    )
                }
            } else {
                Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    ConnectionsPane(
                        connections = connections,
                        activeConnectionId = activeConnectionId,
                        defaultConnectionId = settings.defaultConnectionId,
                        onSelectConnection = onSelectConnection,
                        onNewConnection = onNewConnection,
                        onManageConnections = { onNavigate(AppRoute.Connections) },
                        modifier =
                            Modifier.fillMaxWidth().background(SafeDbTheme.colors.workspaceCanvas),
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    ActivityPane(
                        connections = connections,
                        hasActiveConnection = activeConnection != null,
                        savedQueries = savedQueries,
                        recentRuns = recentRuns,
                        hasMoreHistory = historyEntries.isNotEmpty(),
                        onOpenSavedQuery = onOpenSavedQuery,
                        onDeleteSavedQuery = { deleteTargetId = it },
                        onOpenHistoryEntry = onOpenHistoryEntry,
                        onNavigate = onNavigate,
                        modifier =
                            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface),
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeHeaderBar(
    activeConnection: ConnectionDef?,
    hasConnections: Boolean,
    onNewConnection: () -> Unit,
) {
    val subtitle =
        when {
            activeConnection != null ->
                "${activeConnection.dialect.displayName()} · ${activeConnection.database}"
            hasConnections -> "Select a database or pick up a query."
            else -> "Connect a database to begin exploring safely."
        }

    Row(
        modifier =
            Modifier.fillMaxWidth()
                .background(SafeDbTheme.colors.workspaceHeader)
                .padding(
                    horizontal = ScreenHeaderHorizontalPadding,
                    vertical = TitleHeaderVerticalPadding,
                ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f, fill = false).padding(end = 16.dp)) {
            Text(
                "Home",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (hasConnections) {
            PrimaryButton(onClick = onNewConnection) { Text("+ New Connection") }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun GuardrailStatusStrip(
    activeConnection: ConnectionDef?,
    reachability: DatabaseReachability,
    settings: Settings,
    onOpenSettings: () -> Unit,
) {
    val dotColor =
        if (activeConnection == null) {
            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
        } else {
            when (reachability) {
                DatabaseReachability.Connected -> SafeDbTheme.colors.success
                DatabaseReachability.Checking -> SafeDbTheme.colors.warning
                DatabaseReachability.Disconnected -> MaterialTheme.colorScheme.error
            }
        }

    val connectionStatusText =
        if (activeConnection == null) {
            "No active connection"
        } else {
            val stateLabel =
                when (reachability) {
                    DatabaseReachability.Connected -> "Connected"
                    DatabaseReachability.Checking -> "Checking…"
                    DatabaseReachability.Disconnected -> "Not connected"
                }
            "${activeConnection.name} · $stateLabel"
        }

    FlowRow(
        modifier =
            Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(horizontal = ScreenHeaderHorizontalPadding, vertical = 10.dp)
                .testTag("home-guardrail-strip"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(dotColor))
                Text(
                    connectionStatusText,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight =
                        if (activeConnection != null) FontWeight.Medium else FontWeight.Normal,
                    color =
                        if (activeConnection != null) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
            Text(
                "|",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.outline,
            )
            Text(
                "Read-only",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "·",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.outlineVariant,
            )
            Text(
                "${settings.clampedQueryTimeoutSeconds()}s timeout",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "·",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.outlineVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Risk gate: ",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    homeRiskGateLabel(settings.queryRiskGate),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        Text(
            "Settings",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = SafeDbTheme.colors.actionPrimary,
            modifier =
                Modifier.clickable(onClick = onOpenSettings).pointerHoverIcon(PointerIcon.Hand),
        )
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun ConnectionsPane(
    connections: List<ConnectionDef>,
    activeConnectionId: String?,
    defaultConnectionId: String?,
    onSelectConnection: (ConnectionDef, AppRoute?) -> Unit,
    onNewConnection: () -> Unit,
    onManageConnections: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        PaneSectionHeader(
            title = "Connections",
            count = connections.size,
            trailingLabel = if (connections.isNotEmpty()) "Manage" else null,
            onTrailingClick = onManageConnections,
        )

        if (connections.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    modifier = Modifier.size(36.dp),
                    shape = ChipShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Outlined.Storage,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "No databases connected",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                Text(
                    "Add a read-only database connection to start exploring schemas and queries.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Spacer(Modifier.height(16.dp))
                PrimaryButton(onClick = onNewConnection) { Text("+ New Connection") }
            }
        } else {
            if (activeConnectionId == null) {
                Text(
                    "Select a connection to launch Builder, SQL, or Map.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        Modifier.fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }

            connections.forEach { connection ->
                key(connection.id) {
                    ConnectionWorkbenchRow(
                        connection = connection,
                        isSelected = connection.id == activeConnectionId,
                        isDefault = connection.id == defaultConnectionId,
                        onSelect = { onSelectConnection(connection, null) },
                        onLaunch = { route -> onSelectConnection(connection, route) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectionWorkbenchRow(
    connection: ConnectionDef,
    isSelected: Boolean,
    isDefault: Boolean,
    onSelect: () -> Unit,
    onLaunch: (AppRoute) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()

    val backgroundColor by
        animateColorAsState(
            when {
                isSelected -> MaterialTheme.colorScheme.surface
                hovered -> MaterialTheme.colorScheme.surfaceContainerLow
                else -> Color.Transparent
            },
        )

    Column(
        modifier =
            Modifier.fillMaxWidth()
                .testTag("home-connection-${connection.id}")
                .background(backgroundColor)
                .hoverable(interactionSource)
                .clickable(onClick = onSelect)
                .pointerHoverIcon(PointerIcon.Hand),
    ) {
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Box(
                modifier =
                    Modifier.width(3.dp)
                        .fillMaxHeight()
                        .background(
                            if (isSelected) SafeDbTheme.colors.actionPrimary else Color.Transparent,
                        ),
            )

            Column(modifier = Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Surface(
                        modifier = Modifier.padding(top = 2.dp).size(28.dp),
                        shape = ChipShape,
                        color = SafeDbTheme.colors.accentContainer,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                dialectBadgeCode(connection.dialect),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = SafeDbTheme.colors.onAccentContainer,
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            FlowRow(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    connection.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (isSelected) {
                                    StatusChip("Active", StatusChipKind.ACCENT)
                                }
                                if (isDefault) {
                                    StatusChip("Default", StatusChipKind.INFO)
                                }
                            }
                            if (!isSelected) {
                                Text(
                                    "Select",
                                    style = MaterialTheme.typography.labelMedium,
                                    color =
                                        if (hovered) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        }

                        Text(
                            "${connection.dialect.displayName()} · ${connection.database} · " +
                                "${connection.host}:${connection.port}",
                            style = DataMono,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }

                if (isSelected) {
                    FlowRow(
                        modifier = Modifier.padding(start = 38.dp, top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val launchPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        PrimaryButton(
                            onClick = { onLaunch(AppRoute.Builder) },
                            contentPadding = launchPadding,
                        ) {
                            Text("Builder")
                        }
                        SecondaryButton(
                            onClick = { onLaunch(AppRoute.Sql) },
                            contentPadding = launchPadding,
                        ) {
                            Text("SQL")
                        }
                        SecondaryButton(
                            onClick = { onLaunch(AppRoute.Map) },
                            contentPadding = launchPadding,
                        ) {
                            Text("Map")
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun ActivityPane(
    connections: List<ConnectionDef>,
    hasActiveConnection: Boolean,
    savedQueries: List<SavedQuery>,
    recentRuns: List<HistoryEntry>,
    hasMoreHistory: Boolean,
    onOpenSavedQuery: (SavedQuery) -> Unit,
    onDeleteSavedQuery: (String) -> Unit,
    onOpenHistoryEntry: (HistoryEntry) -> Unit,
    onNavigate: (AppRoute) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        if (savedQueries.isEmpty() && recentRuns.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "No queries yet",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                Text(
                    when {
                        hasActiveConnection ->
                            "Saved queries and recent query runs will appear here once you explore a database."
                        connections.isNotEmpty() ->
                            "Select a connection on the left, then launch Builder or SQL to run your first query."
                        else ->
                            "Connect a database first, then build or write your first read-only query."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 4.dp),
                )
                if (hasActiveConnection) {
                    Spacer(Modifier.height(16.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PrimaryButton(onClick = { onNavigate(AppRoute.Builder) }) {
                            Text("Build a Query")
                        }
                        SecondaryButton(onClick = { onNavigate(AppRoute.Sql) }) {
                            Text("SQL Editor")
                        }
                    }
                }
            }
            return@Column
        }

        if (savedQueries.isNotEmpty()) {
            PaneSectionHeader(title = "Saved Queries", count = savedQueries.size)
            savedQueries.forEach { query ->
                key(query.id) {
                    val connectionLabel = connectionName(connections, query.connectionId)
                    val tableCount = query.spec.tables.size
                    SavedQueryRow(
                        query = query,
                        subtitle =
                            "$connectionLabel · $tableCount table${if (tableCount == 1) "" else "s"}",
                        onOpen = { onOpenSavedQuery(query) },
                        onDelete = { onDeleteSavedQuery(query.id) },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }

        PaneSectionHeader(
            title = "Recent Runs",
            count = recentRuns.size,
            trailingLabel = if (hasMoreHistory) "View all" else null,
            onTrailingClick = { onNavigate(AppRoute.History) },
        )
        if (recentRuns.isEmpty()) {
            Text(
                "No recent runs yet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            )
        } else {
            recentRuns.forEach { entry ->
                key(entry.id) {
                    RecentRunRow(
                        entry = entry,
                        onOpen = { onOpenHistoryEntry(entry) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SavedQueryRow(
    query: SavedQuery,
    subtitle: String,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val backgroundColor by
        animateColorAsState(
            if (hovered) MaterialTheme.colorScheme.surfaceContainerLow else Color.Transparent,
        )

    Column(
        modifier =
            Modifier.fillMaxWidth()
                .testTag("saved-query-${query.id}")
                .background(backgroundColor)
                .hoverable(interactionSource),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier =
                    Modifier.weight(1f)
                        .clickable(onClick = onOpen)
                        .pointerHoverIcon(PointerIcon.Hand),
            ) {
                Text(
                    query.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            DeleteIconButton(onClick = onDelete, contentDescription = "Delete saved query")
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun RecentRunRow(
    entry: HistoryEntry,
    onOpen: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val backgroundColor by
        animateColorAsState(
            if (hovered) MaterialTheme.colorScheme.surfaceContainerLow else Color.Transparent,
        )

    Column(
        modifier =
            Modifier.fillMaxWidth()
                .testTag("home-history-${entry.id}")
                .background(backgroundColor)
                .hoverable(interactionSource)
                .clickable(onClick = onOpen)
                .pointerHoverIcon(PointerIcon.Hand),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        entry.connectionName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    StatusChip(
                        text = if (entry.error != null) "failed" else "${entry.rowCount} rows",
                        kind =
                            if (entry.error != null) StatusChipKind.ERROR
                            else StatusChipKind.SUCCESS,
                    )
                }
                Text(
                    formatTime(entry.timestamp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }

            Text(
                summarizeSpec(entry),
                style = DataMono,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )

            entry.error?.let { error ->
                Text(
                    error,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun PaneSectionHeader(
    title: String,
    count: Int? = null,
    trailingLabel: String? = null,
    onTrailingClick: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionLabel(title)
            if (count != null) {
                Text(
                    "($count)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (trailingLabel != null && onTrailingClick != null) {
            Text(
                trailingLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = SafeDbTheme.colors.actionPrimary,
                modifier =
                    Modifier.clickable(onClick = onTrailingClick)
                        .pointerHoverIcon(PointerIcon.Hand),
            )
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

internal fun connectionName(connections: List<ConnectionDef>, id: String): String =
    connections.firstOrNull { it.id == id }?.name ?: "Unknown"

internal fun homeRiskGateLabel(gate: QueryRiskGate): String =
    when (gate) {
        QueryRiskGate.Cautious -> "Cautious"
        QueryRiskGate.Standard -> "Standard"
        QueryRiskGate.Flexible -> "Flexible"
        QueryRiskGate.Disabled -> "Off"
    }

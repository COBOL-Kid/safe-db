package com.safedb.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.safedb.AppRoute
import com.safedb.model.ConnectionDef
import com.safedb.ui.components.AppCard
import com.safedb.ui.components.BannerKind
import com.safedb.ui.components.ConfirmDialog
import com.safedb.ui.components.DeleteIconButton
import com.safedb.ui.components.MessageBanner
import com.safedb.ui.components.SecondaryButton
import com.safedb.ui.theme.CardShape
import com.safedb.ui.theme.SafeDbTheme
import com.safedb.viewmodel.AppViewModel

@Composable
fun HomeScreen(
    viewModel: AppViewModel,
    onNavigate: (AppRoute) -> Unit,
    onNewConnection: () -> Unit,
    onOpenSavedQuery: (com.safedb.model.SavedQuery) -> Unit,
    queryRestoreError: String? = null,
    onDismissQueryRestoreError: () -> Unit = viewModel::dismissQueryRestoreError,
) {
    val initialLoading by viewModel.initialLoading.collectAsState()
    val connections by viewModel.connections.connections.collectAsState()
    val savedQueries by viewModel.savedQueries.queries.collectAsState()
    val savedQueryError by viewModel.savedQueries.error.collectAsState()
    val vmQueryRestoreError by viewModel.queryRestoreError.collectAsState()
    val visibleQueryRestoreError = queryRestoreError ?: vmQueryRestoreError
    var deleteTargetId by remember { mutableStateOf<String?>(null) }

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

    Box(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .widthIn(max = 896.dp)
                    .padding(horizontal = 32.dp, vertical = 48.dp),
        ) {
            Text("Welcome to Safe-DB", style = MaterialTheme.typography.headlineLarge)
            Text(
                "Safely explore production databases with non-locking reads and enforced best practices.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )

            savedQueryError?.let { error ->
                MessageBanner(
                    text = error,
                    kind = BannerKind.ERROR,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
            visibleQueryRestoreError?.let { error ->
                MessageBanner(
                    text = error,
                    kind = BannerKind.ERROR,
                    modifier = Modifier.padding(top = 16.dp),
                ) {
                    SecondaryButton(onClick = onDismissQueryRestoreError) { Text("Dismiss") }
                }
            }

            Spacer(Modifier.height(40.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    QuickLinkCard(
                        title = "New Connection",
                        description = "Connect to a database",
                        icon = Icons.Filled.Add,
                        onClick = onNewConnection,
                        modifier = Modifier.weight(1f),
                    )
                    QuickLinkCard(
                        title = "Build a Query",
                        description = "Visually explore your data",
                        icon = Icons.Filled.Build,
                        onClick = { onNavigate(AppRoute.Builder) },
                        modifier = Modifier.weight(1f),
                    )
                    QuickLinkCard(
                        title = "Recent Queries",
                        description = "Revisit past explorations",
                        icon = Icons.Filled.History,
                        onClick = { onNavigate(AppRoute.History) },
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    QuickLinkCard(
                        title = "SQL Editor",
                        description = "Write SELECT queries",
                        icon = Icons.Filled.Code,
                        onClick = { onNavigate(AppRoute.Sql) },
                        modifier = Modifier.weight(1f),
                    )
                    QuickLinkCard(
                        title = "Map",
                        description = "Explore database schema",
                        icon = Icons.Filled.Hub,
                        onClick = { onNavigate(AppRoute.Map) },
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.weight(1f))
                }
            }

            if (savedQueries.isNotEmpty()) {
                Spacer(Modifier.height(40.dp))
                Text(
                    "Saved Queries",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(12.dp))
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val columns = if (maxWidth >= 652.dp) 2 else 1
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        savedQueries.chunked(columns).forEach { rowQueries ->
                            Row(
                                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                rowQueries.forEach { query ->
                                    key(query.id) {
                                        val connectionLabel =
                                            connectionName(connections, query.connectionId)
                                        SavedQueryCard(
                                            query = query,
                                            subtitle =
                                                "$connectionLabel · " +
                                                    "${query.spec.tables.size} table${if (query.spec.tables.size == 1) "" else "s"}",
                                            onOpen = { onOpenSavedQuery(query) },
                                            onDelete = { deleteTargetId = query.id },
                                            modifier = Modifier.weight(1f).fillMaxHeight(),
                                        )
                                    }
                                }
                                if (columns == 2 && rowQueries.size == 1) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(48.dp))

            ProtectionInfoCard()
        }
    }
}

internal fun connectionName(connections: List<ConnectionDef>, id: String): String =
    connections.firstOrNull { it.id == id }?.name ?: "Unknown"

@Composable
private fun QuickLinkCard(
    title: String,
    description: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()

    val borderColor by
        animateColorAsState(
            if (hovered) {
                SafeDbTheme.colors.actionPrimary
            } else {
                MaterialTheme.colorScheme.outline
            },
        )
    val cardColor by
        animateColorAsState(
            if (hovered) MaterialTheme.colorScheme.surfaceContainerLow
            else MaterialTheme.colorScheme.surface,
        )
    val tileColor by
        animateColorAsState(
            if (hovered) SafeDbTheme.colors.actionPrimary else SafeDbTheme.colors.accentContainer,
        )
    val tileIconColor by
        animateColorAsState(
            if (hovered) SafeDbTheme.colors.onActionPrimary
            else SafeDbTheme.colors.onAccentContainer,
        )

    Surface(
        modifier = modifier.hoverable(interactionSource),
        shape = CardShape,
        color = cardColor,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp,
        interactionSource = interactionSource,
        onClick = onClick,
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = MaterialTheme.shapes.small,
                color = tileColor,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = tileIconColor,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun SavedQueryCard(
    query: com.safedb.model.SavedQuery,
    subtitle: String,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AppCard(modifier = modifier.testTag("saved-query-${query.id}")) {
        Row(
            modifier = Modifier.fillMaxSize().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).clickable(onClick = onOpen)) {
                Text(
                    query.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            DeleteIconButton(onClick = onDelete, contentDescription = "Delete saved query")
        }
    }
}

@Composable
private fun ProtectionInfoCard() {
    AppCard(hoverLift = false) {
        Column(modifier = Modifier.padding(24.dp)) {
            Text(
                "How Safe-DB protects your database",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(16.dp))
            val items =
                listOf(
                    "Read-only sessions" to
                        "Non-locking reads on most engines — Oracle only sets the transaction read-only.",
                    "Indexed or foreign-key joins" to
                        "Non-indexed joins are rejected unless they are a complete foreign key.",
                    "Guided row limits & timeouts" to
                        "Every query is bounded, with coaching when reporting needs more rows.",
                    "Read-only by construction" to
                        "Writes are structurally impossible — no SQL injection surface.",
                )
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                for ((title, body) in items) {
                    ProtectionItem(title, body)
                }
            }
        }
    }
}

@Composable
private fun ProtectionItem(title: String, body: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(
            modifier = Modifier.size(20.dp),
            shape = MaterialTheme.shapes.small,
            color = SafeDbTheme.colors.successContainer,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = SafeDbTheme.colors.success,
                )
            }
        }
        Column {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

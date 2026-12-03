package com.safedb.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.safedb.canvas.CANVAS_HEADER_HEIGHT
import com.safedb.canvas.CANVAS_RESIZE_FOOTER_HEIGHT
import com.safedb.canvas.CANVAS_ROW_HEIGHT
import com.safedb.model.SortDirection
import com.safedb.query.opLabel
import com.safedb.query.opsForColumn
import com.safedb.ui.components.MenuActionRow
import com.safedb.ui.components.MenuSectionLabel
import com.safedb.ui.components.SafeDropdownMenu
import com.safedb.ui.theme.DataMono
import com.safedb.ui.theme.SafeDbTheme
import com.safedb.viewmodel.CanvasTable
import com.safedb.viewmodel.QueryViewModel

@Composable
@OptIn(ExperimentalComposeUiApi::class)
fun TableCard(
    canvasTable: CanvasTable,
    queryViewModel: QueryViewModel,
    onStartDrag: () -> Unit,
    onDragTable: (Offset) -> Unit,
    onStartJoin: (String) -> Unit,
    onDragJoin: (Offset) -> Unit,
    onJoinClick: (String) -> Unit,
    onJoinTargetClick: (String, String) -> Unit,
    onStartResize: () -> Unit,
    onResizeTable: (Offset) -> Unit,
    onEndGesture: () -> Unit,
    fieldScrollState: ScrollState = rememberScrollState(),
    joinDragActive: Boolean = false,
    highlightJoinTargets: Pair<String, String>? = null,
    modifier: Modifier = Modifier,
) {
    val table = canvasTable.tableInfo
    val alias = canvasTable.alias
    var filterMenuColumn by remember { mutableStateOf<String?>(null) }
    var hoveredColumn by remember { mutableStateOf<String?>(null) }
    val displayHeight = canvasTable.height
    val bodyHeight =
        (displayHeight - CANVAS_HEADER_HEIGHT - CANVAS_RESIZE_FOOTER_HEIGHT).coerceAtLeast(64f)
    val resizeHandleColor = SafeDbTheme.colors.actionPrimary.copy(alpha = 0.84f)
    val joinColor = SafeDbTheme.colors.actionPrimary
    val joinTargetColor = SafeDbTheme.colors.accentContainer
    val selectedColumnCount =
        table.columns.count { queryViewModel.isColumnSelected(alias, it.name) }
    val tableSelectionState = tableColumnToggleState(selectedColumnCount, table.columns.size)
    val headerSelectionInteractionSource = remember { MutableInteractionSource() }

    Surface(
        modifier = modifier.width(canvasTable.width.dp).height(displayHeight.dp),
        shape = MaterialTheme.shapes.small,
        shadowElevation = 0.dp,
        tonalElevation = 0.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column {
            Row(
                modifier =
                    Modifier.fillMaxWidth()
                        .height(CANVAS_HEADER_HEIGHT.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(
                    modifier =
                        Modifier.width(19.dp)
                            .fillMaxHeight()
                            .clickable(
                                interactionSource = headerSelectionInteractionSource,
                                indication = null,
                                enabled = table.columns.isNotEmpty(),
                                onClick = { queryViewModel.toggleAllColumns(alias) },
                            )
                            .semantics {
                                contentDescription =
                                    if (tableSelectionState == ToggleableState.On) {
                                        "Clear all column selections in ${table.name}"
                                    } else {
                                        "Select all columns in ${table.name}"
                                    }
                            },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    CompactSelectionIndicator(tableSelectionState)
                }
                Row(
                    modifier =
                        Modifier.weight(1f)
                            .fillMaxHeight()
                            .pointerHoverIcon(PointerIcon.Hand)
                            .semantics { contentDescription = "Move ${table.name} table" }
                            .pointerInput(alias) {
                                detectDragGestures(
                                    onDragStart = { onStartDrag() },
                                    onDragEnd = { onEndGesture() },
                                    onDragCancel = { onEndGesture() },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        onDragTable(dragAmount)
                                    },
                                )
                            },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.DragHandle,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        table.name,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(start = 5.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = { queryViewModel.removeTable(alias) },
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Remove table",
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)

            Box(modifier = Modifier.fillMaxWidth().height(bodyHeight.dp)) {
                Column(
                    modifier =
                        Modifier.fillMaxWidth()
                            .padding(
                                start = 4.dp,
                                top = 3.dp,
                                end = if (fieldScrollState.maxValue > 0) 12.dp else 4.dp,
                                bottom = 3.dp,
                            )
                            .verticalScroll(fieldScrollState),
                ) {
                    val showColumnType = tableCardShowsColumnType(canvasTable.width)
                    for ((columnName, columnDataType, _, isIndexed, _, _) in table.columns) {
                        val selected = queryViewModel.isColumnSelected(alias, columnName)
                        val filterActive = queryViewModel.hasFilterForColumn(alias, columnName)
                        val group = queryViewModel.groupForColumn(alias, columnName)
                        val groupIndex = queryViewModel.groups.indexOf(group)
                        val sort = queryViewModel.sortForColumn(alias, columnName)
                        val sortIndex = queryViewModel.sorts.indexOf(sort)
                        val columnHovered = hoveredColumn == columnName
                        val columnSelectionInteractionSource =
                            remember(alias, columnName) { MutableInteractionSource() }
                        val joinTargetInteractionSource =
                            remember(alias, columnName, "join-target") {
                                MutableInteractionSource()
                            }
                        val joinTarget =
                            highlightJoinTargets != null &&
                                isIndexed &&
                                !(highlightJoinTargets.first == alias &&
                                    highlightJoinTargets.second == columnName)

                        Row(
                            modifier =
                                Modifier.fillMaxWidth()
                                    .height((CANVAS_ROW_HEIGHT - 1f).dp)
                                    .then(
                                        if (joinTarget && joinDragActive) {
                                            Modifier.clickable(
                                                interactionSource = joinTargetInteractionSource,
                                                indication = null,
                                                onClick = { onJoinTargetClick(alias, columnName) },
                                            )
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .onPointerEvent(PointerEventType.Enter) {
                                        hoveredColumn = columnName
                                    }
                                    .onPointerEvent(PointerEventType.Exit) {
                                        if (hoveredColumn == columnName) hoveredColumn = null
                                    }
                                    .background(
                                        when {
                                            selected ->
                                                SafeDbTheme.colors.accentContainer.copy(
                                                    alpha = 0.72f,
                                                )
                                            joinTarget -> joinTargetColor.copy(alpha = 0.72f)
                                            else -> MaterialTheme.colorScheme.surface
                                        },
                                        RoundedCornerShape(0.dp),
                                    )
                                    .padding(start = 6.dp, top = 2.dp, end = 4.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier =
                                    Modifier.weight(1f)
                                        .clickable(
                                            interactionSource = columnSelectionInteractionSource,
                                            indication = null,
                                            onClick = {
                                                if (joinTarget && joinDragActive) {
                                                    onJoinTargetClick(alias, columnName)
                                                } else {
                                                    queryViewModel.toggleColumn(alias, columnName)
                                                }
                                            },
                                        )
                                        .semantics {
                                            contentDescription = "$columnName, $columnDataType"
                                        },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CompactSelectionIndicator(
                                    if (selected) ToggleableState.On else ToggleableState.Off,
                                )
                                ColumnNameCell(
                                    columnName = columnName,
                                    columnDataType = columnDataType,
                                    showColumnType = showColumnType,
                                    modifier = Modifier.padding(start = 6.dp).weight(1f),
                                )
                            }

                            ExactDesktopTargetArea {
                                Row(
                                    modifier = Modifier.width(tableColumnActionClusterWidthDp().dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Start,
                                ) {
                                    Box(
                                        modifier =
                                            Modifier.size(TABLE_CARD_COLUMN_ACTION_SLOT_DP.dp),
                                    ) {
                                        Box {
                                            ColumnActionButton(
                                                icon = Icons.Default.FilterAlt,
                                                contentDescription =
                                                    if (filterActive) {
                                                        "Filter $columnName; this column already has a filter"
                                                    } else {
                                                        "Filter $columnName"
                                                    },
                                                active = filterActive,
                                                onClick = { filterMenuColumn = columnName },
                                            )
                                            SafeDropdownMenu(
                                                expanded = filterMenuColumn == columnName,
                                                onDismissRequest = { filterMenuColumn = null },
                                            ) {
                                                MenuSectionLabel("Filter where")
                                                for (op in opsForColumn(columnDataType)) {
                                                    MenuActionRow(
                                                        text = "$columnName ${opLabel(op)}",
                                                        onClick = {
                                                            queryViewModel.addFilterForColumn(
                                                                alias,
                                                                columnName,
                                                                columnDataType,
                                                                op,
                                                            )
                                                            filterMenuColumn = null
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    Box(
                                        modifier =
                                            Modifier.size(TABLE_CARD_COLUMN_ACTION_SLOT_DP.dp),
                                    ) {
                                        if (columnHovered || group != null) {
                                            ColumnActionButton(
                                                icon = Icons.Default.GridView,
                                                contentDescription =
                                                    groupDescription(
                                                        columnName,
                                                        groupIndex,
                                                        group != null,
                                                    ),
                                                active = group != null,
                                                onClick = {
                                                    queryViewModel.toggleGroup(alias, columnName)
                                                },
                                            )
                                        }
                                    }
                                    Box(
                                        modifier =
                                            Modifier.size(TABLE_CARD_COLUMN_ACTION_SLOT_DP.dp),
                                    ) {
                                        if (columnHovered || sort != null) {
                                            ColumnActionButton(
                                                icon =
                                                    if (sort?.direction == SortDirection.Desc) {
                                                        Icons.Default.ArrowDownward
                                                    } else {
                                                        Icons.Default.ArrowUpward
                                                    },
                                                contentDescription =
                                                    sortDescription(
                                                        columnName,
                                                        sort?.direction,
                                                        sortIndex,
                                                    ),
                                                active = sort != null,
                                                onClick = {
                                                    queryViewModel.cycleSort(alias, columnName)
                                                },
                                            )
                                        }
                                    }
                                }

                                if (isIndexed) {
                                    JoinActionButton(
                                        column = columnName,
                                        selectingTarget = joinDragActive,
                                        tint = joinColor,
                                        onClick = {
                                            if (joinDragActive) {
                                                onJoinTargetClick(alias, columnName)
                                            } else {
                                                onJoinClick(columnName)
                                            }
                                        },
                                        onStartDrag = { onStartJoin(columnName) },
                                        onDrag = onDragJoin,
                                        onEndGesture = onEndGesture,
                                    )
                                } else {
                                    Box(
                                        modifier =
                                            Modifier.size(TABLE_CARD_COLUMN_ACTION_SLOT_DP.dp),
                                    )
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }

                if (fieldScrollState.maxValue > 0) {
                    VerticalScrollbar(
                        adapter = rememberScrollbarAdapter(fieldScrollState),
                        modifier =
                            Modifier.align(Alignment.CenterEnd)
                                .fillMaxHeight()
                                .padding(end = 2.dp, top = 2.dp, bottom = 2.dp),
                    )
                }
            }

            Box(
                modifier =
                    Modifier.fillMaxWidth().height(CANVAS_RESIZE_FOOTER_HEIGHT.dp).padding(3.dp),
                contentAlignment = Alignment.BottomEnd,
            ) {
                Box(
                    modifier =
                        Modifier.size(20.dp)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .semantics { contentDescription = "Resize table" }
                            .pointerInput(alias) {
                                detectDragGestures(
                                    onDragStart = { onStartResize() },
                                    onDragEnd = { onEndGesture() },
                                    onDragCancel = { onEndGesture() },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        onResizeTable(dragAmount)
                                    },
                                )
                            },
                ) {
                    Canvas(modifier = Modifier.size(20.dp)) {
                        val stroke = 1.8.dp.toPx()
                        drawLine(
                            color = resizeHandleColor,
                            start = Offset(size.width * 0.48f, size.height * 0.82f),
                            end = Offset(size.width * 0.82f, size.height * 0.48f),
                            strokeWidth = stroke,
                            cap = StrokeCap.Round,
                        )
                        drawLine(
                            color = resizeHandleColor,
                            start = Offset(size.width * 0.68f, size.height * 0.86f),
                            end = Offset(size.width * 0.86f, size.height * 0.68f),
                            strokeWidth = stroke,
                            cap = StrokeCap.Round,
                        )
                    }
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun ColumnNameCell(
    columnName: String,
    columnDataType: String,
    showColumnType: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        val nameText: @Composable (Modifier) -> Unit = { extraModifier ->
            Text(
                columnName,
                style = DataMono.copy(fontWeight = FontWeight.Medium),
                // The clickable row owns the single accessible label; tags keep the visual texts
                // addressable in tests without announcing them separately.
                modifier =
                    extraModifier.clearAndSetSemantics { testTag = "column-name-$columnName" },
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (showColumnType) {
            nameText(Modifier.weight(1f).widthIn(min = TABLE_CARD_COLUMN_NAME_MIN_WIDTH_DP.dp))
            Text(
                columnDataType,
                style =
                    DataMono.copy(
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.Medium,
                    ),
                modifier =
                    Modifier.padding(start = 6.dp).weight(0.6f, fill = false).clearAndSetSemantics {
                        testTag = "column-type-$columnName"
                    },
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Box(modifier = Modifier.weight(1f)) {
                TooltipBox(
                    positionProvider =
                        TooltipDefaults.rememberTooltipPositionProvider(
                            TooltipAnchorPosition.Above,
                        ),
                    tooltip = { PlainTooltip { Text("$columnName ($columnDataType)") } },
                    state = rememberTooltipState(),
                ) {
                    nameText(Modifier.fillMaxWidth())
                }
            }
        }
    }
}

internal const val TABLE_CARD_COLUMN_ACTION_SLOT_DP = 28
internal const val TABLE_CARD_COLUMN_ACTION_COUNT = 3

// CANVAS_CARD_WIDTH (248dp) leaves room for a readable column name without showing the type,
// so types only appear once the card is wide enough for both.
// Budget at the reveal threshold: 141dp chrome (row padding 10 + action cluster 84 + join slot 28
// + indicator 13 + cell padding 6) + ~65dp type + 72dp name.
internal const val TABLE_CARD_TYPE_VISIBLE_MIN_WIDTH_DP = 350f
internal const val TABLE_CARD_COLUMN_NAME_MIN_WIDTH_DP = 72

internal fun tableColumnActionClusterWidthDp(): Int =
    TABLE_CARD_COLUMN_ACTION_SLOT_DP * TABLE_CARD_COLUMN_ACTION_COUNT

internal fun tableCardShowsColumnType(cardWidth: Float): Boolean =
    cardWidth >= TABLE_CARD_TYPE_VISIBLE_MIN_WIDTH_DP

internal fun tableColumnToggleState(selectedCount: Int, totalCount: Int): ToggleableState =
    when {
        totalCount <= 0 || selectedCount <= 0 -> ToggleableState.Off
        selectedCount >= totalCount -> ToggleableState.On
        else -> ToggleableState.Indeterminate
    }

@Composable
internal fun CompactSelectionIndicator(state: ToggleableState) {
    val selected = state != ToggleableState.Off
    Box(
        modifier =
            Modifier.size(13.dp)
                .border(
                    1.dp,
                    if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outline,
                    RoundedCornerShape(1.dp),
                )
                .background(
                    if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.surface,
                    RoundedCornerShape(1.dp),
                ),
        contentAlignment = Alignment.Center,
    ) {
        when (state) {
            ToggleableState.On ->
                Icon(
                    Icons.Default.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(9.dp),
                )
            ToggleableState.Indeterminate ->
                Icon(
                    Icons.Default.Remove,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(9.dp),
                )
            ToggleableState.Off -> Unit
        }
    }
}

@Composable
private fun ExactDesktopTargetArea(content: @Composable () -> Unit) {
    val parentViewConfiguration = LocalViewConfiguration.current
    val exactTargetViewConfiguration =
        remember(parentViewConfiguration) {
            object : ViewConfiguration by parentViewConfiguration {
                override val minimumTouchTargetSize = DpSize(0.dp, 0.dp)
            }
        }
    CompositionLocalProvider(
        LocalViewConfiguration provides exactTargetViewConfiguration,
        content = content,
    )
}

internal fun joinActionDescription(column: String, selectingTarget: Boolean): String =
    if (selectingTarget) {
        "Join to $column; click to complete the join"
    } else {
        "Join from $column; click to select or drag to another indexed column"
    }

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun JoinActionButton(
    column: String,
    selectingTarget: Boolean,
    tint: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
    onStartDrag: () -> Unit,
    onDrag: (Offset) -> Unit,
    onEndGesture: () -> Unit,
) {
    val description = joinActionDescription(column, selectingTarget)
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnStartDrag by rememberUpdatedState(onStartDrag)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnEndGesture by rememberUpdatedState(onEndGesture)
    TooltipBox(
        positionProvider =
            TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(description) } },
        state = rememberTooltipState(),
    ) {
        Box(
            modifier =
                Modifier.size(TABLE_CARD_COLUMN_ACTION_SLOT_DP.dp)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .semantics { contentDescription = description }
                    .clickable(role = Role.Button, onClick = { currentOnClick() })
                    .pointerInput(column) {
                        detectDragGestures(
                            onDragStart = { currentOnStartDrag() },
                            onDragEnd = { currentOnEndGesture() },
                            onDragCancel = { currentOnEndGesture() },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                currentOnDrag(dragAmount)
                            },
                        )
                    },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Default.Link,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = tint,
            )
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun ColumnActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    TooltipBox(
        positionProvider =
            TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(contentDescription) } },
        state = rememberTooltipState(),
    ) {
        Box(
            modifier =
                Modifier.size(TABLE_CARD_COLUMN_ACTION_SLOT_DP.dp)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .semantics { this.contentDescription = contentDescription }
                    .clickable(role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint =
                    if (active) SafeDbTheme.colors.actionPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

private fun sortDescription(column: String, direction: SortDirection?, index: Int): String =
    when (direction) {
        null -> "Sort $column ascending"
        SortDirection.Asc ->
            "Sort $column is priority ${index + 1}, ascending; click for descending"
        SortDirection.Desc ->
            "Sort $column is priority ${index + 1}, descending; click to remove sorting"
    }

private fun groupDescription(column: String, index: Int, active: Boolean): String =
    if (active) "Group $column is priority ${index + 1}; click to remove grouping"
    else "Group by $column"

package com.safedb.ui

import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.safedb.explore.ExploreConfig
import com.safedb.explore.ExplorePivotLayout
import com.safedb.explore.ExplorePreviewResult
import com.safedb.explore.ExploreSortTarget
import com.safedb.explore.PivotHeaderCell
import com.safedb.explore.PivotMeasure
import com.safedb.explore.PivotRowEntry
import com.safedb.explore.PivotRowKind
import com.safedb.explore.ShowAsMode
import com.safedb.explore.SortDir
import com.safedb.model.ResultCell
import com.safedb.ui.components.StatusChip
import com.safedb.ui.components.StatusChipKind
import com.safedb.ui.theme.DataMono
import com.safedb.ui.theme.SafeDbTheme

@Composable
internal fun ExplorePivotTable(
    preview: ExplorePreviewResult,
    config: ExploreConfig,
    onConfigChange: (ExploreConfig) -> Unit,
    onToggleRow: (String) -> Unit,
    onToggleColumn: (String) -> Unit,
    onDrill: (rowPath: String, columnPath: String, measureAlias: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val result = preview.result
    val layout = preview.layout
    val columns = remember(result.columns, result.rows) { buildResultTableColumns(result) }
    val rowCount =
        layout.rowEntries.count { it.kind in setOf(PivotRowKind.Leaf, PivotRowKind.Subtotal) }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (layout.rowDimensions.isEmpty()) "Summary"
                else "$rowCount visible group${if (rowCount == 1) "" else "s"}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            if (result.warnings.isNotEmpty()) {
                StatusChip(
                    "${result.warnings.size} warning${if (result.warnings.size == 1) "" else "s"}",
                    StatusChipKind.WARNING,
                )
            }
            Spacer(Modifier.weight(1f))
            PivotDrillHint()
        }

        if (result.warnings.isNotEmpty()) {
            Column(
                modifier =
                    Modifier.fillMaxWidth()
                        .background(SafeDbTheme.colors.warningContainer.copy(alpha = 0.55f))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                result.warnings.forEach { warning ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            Icons.Outlined.WarningAmber,
                            contentDescription = null,
                            tint = SafeDbTheme.colors.onWarningContainer,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            warning,
                            style = MaterialTheme.typography.labelSmall,
                            color = SafeDbTheme.colors.onWarningContainer,
                        )
                    }
                }
            }
        }

        if (result.rows.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No groups to display.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Column
        }

        val horizontalScroll = rememberScrollState()
        val verticalScroll = rememberScrollState()
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier =
                    Modifier.fillMaxSize()
                        .padding(end = 8.dp, bottom = 8.dp)
                        .verticalScroll(verticalScroll)
                        .horizontalScroll(horizontalScroll),
            ) {
                layout.columnHeaderRows.forEach { headerRow ->
                    PivotNestedHeaderRow(
                        headerRow = headerRow,
                        layout = layout,
                        columns = columns,
                        onToggleColumn = onToggleColumn,
                    )
                }
                PivotLeafHeaderRow(layout, columns, config, onConfigChange)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                result.rows.forEachIndexed { rowIndex, row ->
                    val entry = layout.rowEntries.getOrNull(rowIndex)
                    val formatted = layout.formattedRows.getOrNull(rowIndex).orEmpty()
                    PivotDataRow(
                        row = row,
                        formatted = formatted,
                        entry = entry,
                        layout = layout,
                        columns = columns,
                        onToggleRow = onToggleRow,
                        onDrill = onDrill,
                    )
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                    )
                }
            }
            HorizontalScrollbar(
                adapter = rememberScrollbarAdapter(horizontalScroll),
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(end = 8.dp),
            )
            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(verticalScroll),
                modifier =
                    Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(bottom = 8.dp),
            )
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun PivotDrillHint() {
    TooltipBox(
        positionProvider =
            TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = {
            PlainTooltip { Text("Double-click a value or use View rows to show sampled rows") }
        },
        state = rememberTooltipState(),
    ) {
        Icon(
            Icons.Default.Info,
            contentDescription = "Double-click a value or use View rows to show sampled rows",
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PivotNestedHeaderRow(
    headerRow: List<PivotHeaderCell>,
    layout: ExplorePivotLayout,
    columns: List<ResultTableColumnLayout>,
    onToggleColumn: (String) -> Unit,
) {
    Row(
        modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainer),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val rowHeaderWidth = columns.take(layout.rowDimensions.size).sumOf { it.widthDp }
        if (rowHeaderWidth > 0) Spacer(Modifier.width(rowHeaderWidth.dp))
        headerRow.forEach { header ->
            val startColumn =
                layout.rowDimensions.size + header.startLeafIndex * layout.measures.size
            val spanColumns = header.leafSpan * layout.measures.size
            val width =
                (startColumn until startColumn + spanColumns).sumOf {
                    columns.getOrNull(it)?.widthDp ?: 0
                }
            Row(
                modifier =
                    Modifier.width(width.dp)
                        .background(
                            if (header.isTotal)
                                SafeDbTheme.colors.accentContainer.copy(alpha = 0.45f)
                            else Color.Transparent,
                        )
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (header.hasChildren) {
                    Icon(
                        imageVector =
                            if (header.expanded) Icons.Default.KeyboardArrowDown
                            else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription =
                            if (header.expanded) "Collapse column group" else "Expand column group",
                        modifier =
                            Modifier.size(18.dp)
                                .clickable { onToggleColumn(header.pathKey) }
                                .pointerHoverIcon(PointerIcon.Hand)
                                .padding(end = 4.dp),
                        tint = SafeDbTheme.colors.actionPrimary,
                    )
                }
                Text(
                    header.label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun PivotLeafHeaderRow(
    layout: ExplorePivotLayout,
    columns: List<ResultTableColumnLayout>,
    config: ExploreConfig,
    onConfigChange: (ExploreConfig) -> Unit,
) {
    Row(
        modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainerLow),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        columns.forEachIndexed { index, column ->
            val target = pivotSortTarget(layout, index)
            val active = target != null && target == config.sort?.target
            val label =
                pivotLeafLabel(layout, index, column.label) +
                    when {
                        active -> " ${if (config.sort?.dir == SortDir.Asc) "↑" else "↓"}"
                        target != null -> " ↕"
                        else -> ""
                    }
            Text(
                label,
                modifier =
                    Modifier.width(column.widthDp.dp)
                        .then(
                            if (target != null)
                                Modifier.clickable {
                                        onConfigChange(toggleExploreSort(config, target))
                                    }
                                    .pointerHoverIcon(PointerIcon.Hand)
                            else Modifier,
                        )
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                style =
                    DataMono.copy(
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                color =
                    if (active) SafeDbTheme.colors.actionPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = column.alignment.textAlign(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PivotDataRow(
    row: List<ResultCell>,
    formatted: List<String>,
    entry: PivotRowEntry?,
    layout: ExplorePivotLayout,
    columns: List<ResultTableColumnLayout>,
    onToggleRow: (String) -> Unit,
    onDrill: (String, String, String) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val emphasized = entry?.kind in setOf(PivotRowKind.Subtotal, PivotRowKind.GrandTotal)
    val background =
        when {
            entry?.kind == PivotRowKind.GrandTotal ->
                SafeDbTheme.colors.accentContainer.copy(alpha = 0.62f)
            entry?.kind == PivotRowKind.Subtotal -> MaterialTheme.colorScheme.surfaceContainer
            entry?.kind == PivotRowKind.Group -> MaterialTheme.colorScheme.surfaceContainerLow
            hovered -> SafeDbTheme.colors.accentContainer.copy(alpha = 0.38f)
            else -> MaterialTheme.colorScheme.surface
        }
    Row(
        modifier = Modifier.fillMaxWidth().background(background).hoverable(interactionSource),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        columns.forEachIndexed { columnIndex, column ->
            val headerCount = layout.rowDimensions.size
            val rowHeader = columnIndex < headerCount
            if (rowHeader) {
                val indent = if (headerCount == 1) (entry?.depth ?: 0) * 16 else 0
                Row(
                    modifier =
                        Modifier.width(column.widthDp.dp)
                            .padding(
                                start = (10 + indent).dp,
                                end = 10.dp,
                                top = 7.dp,
                                bottom = 7.dp,
                            ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (entry?.hasChildren == true && entry.depth == columnIndex) {
                        Icon(
                            imageVector =
                                if (entry.expanded) Icons.Default.KeyboardArrowDown
                                else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription =
                                if (entry.expanded) "Collapse row group" else "Expand row group",
                            modifier =
                                Modifier.size(18.dp)
                                    .clickable { onToggleRow(entry.pathKey) }
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .padding(end = 4.dp),
                            tint = SafeDbTheme.colors.actionPrimary,
                        )
                    } else if (headerCount == 1 && (entry?.depth ?: 0) > 0) {
                        Spacer(Modifier.width(22.dp))
                    }
                    Text(
                        formatted.getOrNull(columnIndex) ?: formatCell(row.getOrNull(columnIndex)),
                        style =
                            DataMono.copy(
                                fontWeight =
                                    if (emphasized || entry?.kind == PivotRowKind.Group)
                                        FontWeight.SemiBold
                                    else FontWeight.Normal,
                            ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                val valueOffset = columnIndex - headerCount
                val leafIndex = valueOffset / layout.measures.size
                val measureIndex = valueOffset % layout.measures.size
                val leaf = layout.columnLeaves.getOrNull(leafIndex)
                val measure = layout.measures.getOrNull(measureIndex)
                val cell = row.getOrNull(columnIndex)
                val text = formatted.getOrNull(columnIndex) ?: formatCell(cell)
                val drillable =
                    entry != null &&
                        leaf != null &&
                        measure != null &&
                        entry.kind != PivotRowKind.Group
                PivotValueCell(
                    widthDp = column.widthDp,
                    text = if (cell is ResultCell.Null) "" else text,
                    textAlign = column.alignment.textAlign(),
                    emphasized =
                        emphasized || leaf?.isGrandTotal == true || leaf?.isSubtotal == true,
                    isNull = cell is ResultCell.Null,
                    drillable = drillable,
                    onDrill = {
                        if (drillable) {
                            onDrill(entry.pathKey, leaf.pathKey, measure.alias)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun PivotValueCell(
    widthDp: Int,
    text: String,
    textAlign: TextAlign,
    emphasized: Boolean,
    isNull: Boolean,
    drillable: Boolean,
    onDrill: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val showDrillAction = drillable && hovered
    Box(
        modifier =
            Modifier.width(widthDp.dp).hoverable(interactionSource).pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { if (drillable) onDrill() })
            },
    ) {
        Text(
            modifier =
                Modifier.fillMaxWidth()
                    .alpha(if (showDrillAction) 0f else 1f)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            text = text,
            style =
                DataMono.copy(
                    fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Normal,
                    fontStyle = if (isNull) FontStyle.Italic else FontStyle.Normal,
                ),
            textAlign = textAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (showDrillAction) {
            TextButton(
                onClick = onDrill,
                modifier =
                    Modifier.align(Alignment.CenterEnd)
                        .padding(end = 4.dp)
                        .height(24.dp)
                        .pointerHoverIcon(PointerIcon.Hand),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
            ) {
                Text("View rows", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

private fun ResultTableCellAlignment.textAlign(): TextAlign =
    when (this) {
        ResultTableCellAlignment.Start -> TextAlign.Start
        ResultTableCellAlignment.End -> TextAlign.End
    }

internal fun pivotSortTarget(layout: ExplorePivotLayout, columnIndex: Int): ExploreSortTarget? {
    layout.rowDimensions.getOrNull(columnIndex)?.let {
        return ExploreSortTarget.Dimension(it.column)
    }
    // Running totals and differences depend on the current order, so they cannot be sort targets.
    return pivotLeafMeasure(layout, columnIndex)
        ?.takeUnless { it.showAs.mode in orderDependentModes }
        ?.let { ExploreSortTarget.Measure(it.alias) }
}

internal fun pivotLeafLabel(
    layout: ExplorePivotLayout,
    columnIndex: Int,
    fallback: String,
): String {
    layout.rowDimensions.getOrNull(columnIndex)?.let {
        return it.label
    }
    return pivotLeafMeasure(layout, columnIndex)?.label ?: fallback
}

private fun pivotLeafMeasure(layout: ExplorePivotLayout, columnIndex: Int): PivotMeasure? {
    val offset = columnIndex - layout.rowDimensions.size
    if (offset < 0 || layout.measures.isEmpty()) return null
    return layout.measures.getOrNull(offset % layout.measures.size)
}

private val orderDependentModes =
    setOf(
        ShowAsMode.DifferenceFrom,
        ShowAsMode.PercentDifferenceFrom,
        ShowAsMode.RunningTotal,
        ShowAsMode.PercentRunningTotal,
    )

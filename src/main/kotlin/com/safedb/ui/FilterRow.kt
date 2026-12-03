package com.safedb.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.safedb.model.FilterLiteral
import com.safedb.model.FilterSpec
import com.safedb.model.FilterValue
import com.safedb.model.LiteralKind
import com.safedb.model.ValueKind
import com.safedb.model.valueKind
import com.safedb.query.MAX_IN_LIST_SIZE
import com.safedb.query.literalKindForColumn
import com.safedb.query.opLabel
import com.safedb.query.opsForColumn
import com.safedb.ui.components.MenuActionRow
import com.safedb.ui.components.SafeDropdownMenu
import com.safedb.ui.components.ScrollableMenuColumn
import com.safedb.viewmodel.QueryViewModel
import com.safedb.viewmodel.buildFilterValue

internal data class PendingInListSplit(
    val sourceIndex: Int,
    val sourceText: String,
    val targetIndex: Int,
)

internal data class InListEditResult(
    val literals: List<FilterLiteral>,
    val pendingSplit: PendingInListSplit?,
)

private class InListSessionState {
    var literals: List<FilterLiteral> = emptyList()
    var pendingSplit: PendingInListSplit? = null
    private var nextId = 0L
    var itemIds: List<Long> = emptyList()

    fun syncIds(size: Int) {
        if (itemIds.size == size) return
        itemIds =
            if (itemIds.size < size) {
                itemIds + List(size - itemIds.size) { nextId++ }
            } else {
                itemIds.take(size)
            }
    }

    fun onInsertAfter(index: Int, count: Int) {
        if (count <= 0) return
        val insertAt = (index + 1).coerceIn(0, itemIds.size)
        val fresh = List(count) { nextId++ }
        itemIds = itemIds.take(insertAt) + fresh + itemIds.drop(insertAt)
    }

    fun onRemoveAt(index: Int) {
        if (index in itemIds.indices) {
            itemIds = itemIds.filterIndexed { i, _ -> i != index }
        }
    }

    fun onAppend() {
        itemIds = itemIds + nextId++
    }
}

private fun extractForwardedText(text: String, sourceText: String): String? =
    when {
        sourceText.isEmpty() -> text.takeIf { it.isNotEmpty() }
        text.length <= sourceText.length -> null
        text.startsWith(sourceText) -> text.removePrefix(sourceText)
        text.endsWith(sourceText) -> text.removeSuffix(sourceText)
        else -> null
    }

private fun resolveSplitTargetIndex(
    items: List<FilterLiteral>,
    editIndex: Int,
    text: String,
    splitOnComma: Boolean,
): Int? {
    if (!splitOnComma || !text.trimEnd().endsWith(',')) return null
    val partCount = text.split(',').count { it.trim().isNotEmpty() }
    if (partCount == 0) return null
    val targetIndex = editIndex + partCount
    return targetIndex.takeIf { it in items.indices && items[it].text.isBlank() }
}

internal fun applyInListEdit(
    literals: List<FilterLiteral>,
    index: Int,
    text: String,
    splitOnComma: Boolean,
    pendingSplit: PendingInListSplit?,
    maxSize: Int = MAX_IN_LIST_SIZE,
): InListEditResult {
    if (
        pendingSplit != null &&
            index == pendingSplit.sourceIndex &&
            pendingSplit.targetIndex in literals.indices
    ) {
        val forwarded = extractForwardedText(text, pendingSplit.sourceText)
        if (forwarded != null) {
            val targetIndex = pendingSplit.targetIndex
            val combined = literals[targetIndex].text + forwarded
            val items =
                applyInListInput(
                    literals = literals,
                    index = targetIndex,
                    text = combined,
                    splitOnComma = splitOnComma,
                    maxSize = maxSize,
                )
            val nextTarget =
                resolveSplitTargetIndex(items, targetIndex, combined, splitOnComma)
                    ?: targetIndex.coerceAtMost(items.lastIndex)
            return InListEditResult(
                literals = items,
                pendingSplit = pendingSplit.copy(targetIndex = nextTarget),
            )
        }
    }
    val items =
        applyInListInput(
            literals = literals,
            index = index,
            text = text,
            splitOnComma = splitOnComma,
            maxSize = maxSize,
        )
    val nextPending =
        resolveSplitTargetIndex(items, index, text, splitOnComma)?.let { target ->
            PendingInListSplit(
                sourceIndex = index,
                sourceText = items.getOrNull(index)?.text.orEmpty(),
                targetIndex = target,
            )
        }
    return InListEditResult(literals = items, pendingSplit = nextPending)
}

internal fun applyInListInput(
    literals: List<FilterLiteral>,
    index: Int,
    text: String,
    splitOnComma: Boolean,
    maxSize: Int = MAX_IN_LIST_SIZE,
): List<FilterLiteral> {
    val targetKind = literals.getOrNull(index)?.kind ?: LiteralKind.Text
    if (!splitOnComma || ',' !in text) {
        val normalized =
            when {
                !splitOnComma -> text
                targetKind == LiteralKind.DateTime -> text.trimStart()
                else -> text.trim()
            }
        return literals.mapIndexed { i, lit ->
            if (i == index) lit.copy(text = normalized) else lit
        }
    }
    val trailingComma = text.trimEnd().endsWith(',')
    val parts = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    val hasFollowingBlank = literals.getOrNull(index + 1)?.text?.isBlank() == true
    val reuseFollowingBlank = hasFollowingBlank && parts.isNotEmpty() && trailingComma
    val consumeFollowingBlank =
        hasFollowingBlank && parts.isNotEmpty() && !trailingComma && parts.size > 1
    val replacement =
        when {
            parts.isEmpty() -> listOf(FilterLiteral(targetKind, ""))
            trailingComma && !hasFollowingBlank ->
                parts.map { FilterLiteral(targetKind, it) } + FilterLiteral(targetKind, "")
            else -> parts.map { FilterLiteral(targetKind, it) }
        }
    val combined = buildList {
        literals.forEachIndexed { i, lit ->
            when {
                i == index -> addAll(replacement)
                consumeFollowingBlank && i == index + 1 -> Unit
                reuseFollowingBlank && i == index + 1 -> add(lit.copy(text = ""))
                else -> add(lit)
            }
        }
    }
    return combined.take(maxSize)
}

@Composable
fun FilterRow(
    queryViewModel: QueryViewModel,
    filter: FilterSpec,
    path: List<Int>,
    showRemoveAction: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val valueFocusRequester = remember(filter.id) { FocusRequester() }
    val focusRequested = queryViewModel.requestedFilterFocusId == filter.id
    val table = queryViewModel.canvasTables.find { it.alias == filter.tableAlias }
    val columns = table?.tableInfo?.columns.orEmpty()
    val columnInfo = columns.find { it.name == filter.column }
    val availableOps = columnInfo?.let { opsForColumn(it.dataType) }.orEmpty()
    val valueKind = filter.op.valueKind()
    val canFocusValue =
        when (valueKind) {
            ValueKind.None -> false
            ValueKind.Single ->
                columnInfo == null || literalKindForColumn(columnInfo.dataType) != LiteralKind.Bool
            ValueKind.Pair -> true
            ValueKind.List ->
                (filter.value as? FilterValue.ListValue)?.literals?.isNotEmpty() == true
        }
    val shouldFocusValue = focusRequested && canFocusValue
    if (focusRequested) {
        LaunchedEffect(filter.id, canFocusValue) {
            if (canFocusValue) valueFocusRequester.requestFocus()
            queryViewModel.consumeRequestedFilterFocus(filter.id)
        }
    }

    fun update(newFilter: FilterSpec) {
        queryViewModel.updateFilter(path, newFilter)
    }

    Column(modifier = modifier) {
        FlowRow(
            modifier =
                Modifier.fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(3.dp))
                    .padding(horizontal = FilterRowHorizontalPadding, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            FilterDropdown(
                label = "Table",
                value = table?.tableInfo?.name ?: filter.tableAlias,
                options = queryViewModel.canvasTables.map { it.alias to it.tableInfo.name },
                onSelected = { alias ->
                    val selected =
                        queryViewModel.canvasTables.find { it.alias == alias }
                            ?: return@FilterDropdown
                    val firstCol = selected.tableInfo.columns.firstOrNull() ?: return@FilterDropdown
                    val ops = opsForColumn(firstCol.dataType)
                    val op = if (filter.op in ops) filter.op else ops.first()
                    update(
                        filter.copy(
                            tableAlias = alias,
                            column = firstCol.name,
                            op = op,
                            value = buildFilterValue(op, firstCol.dataType, filter.value),
                            likeEscape = false,
                        ),
                    )
                },
                modifier = Modifier.width(FILTER_TABLE_DROPDOWN_WIDTH_DP.dp),
            )

            FilterDropdown(
                label = "Column",
                value = filter.column,
                options = columns.map { it.name to it.name },
                onSelected = { colName ->
                    val col = columns.find { it.name == colName } ?: return@FilterDropdown
                    val ops = opsForColumn(col.dataType)
                    val op = if (filter.op in ops) filter.op else ops.first()
                    update(
                        filter.copy(
                            column = colName,
                            op = op,
                            value = buildFilterValue(op, col.dataType, filter.value),
                            likeEscape = false,
                        ),
                    )
                },
                modifier = Modifier.width(FILTER_COLUMN_DROPDOWN_WIDTH_DP.dp),
            )

            FilterDropdown(
                label = "Op",
                value = opLabel(filter.op),
                options = availableOps.map { it to opLabel(it) },
                onSelected = { op ->
                    val dataType = columnInfo?.dataType ?: return@FilterDropdown
                    update(
                        filter.copy(
                            op = op,
                            value = buildFilterValue(op, dataType, filter.value),
                            likeEscape = false,
                        ),
                    )
                },
                modifier = Modifier.width(FILTER_OP_DROPDOWN_WIDTH_DP.dp),
            )

            when (valueKind) {
                ValueKind.None -> Unit
                ValueKind.Single -> {
                    val single = (filter.value as? FilterValue.Single)?.literal
                    if (
                        columnInfo != null &&
                            literalKindForColumn(columnInfo.dataType) == LiteralKind.Bool
                    ) {
                        FilterDropdown(
                            label = "Value",
                            value = single?.text ?: "false",
                            options = listOf("true" to "true", "false" to "false"),
                            onSelected = { text ->
                                val kind = single?.kind ?: LiteralKind.Bool
                                update(
                                    filter.copy(
                                        value = FilterValue.Single(FilterLiteral(kind, text)),
                                    ),
                                )
                            },
                            modifier = Modifier.width(FILTER_BOOL_VALUE_WIDTH_DP.dp),
                        )
                    } else {
                        CompactTextInput(
                            value = single?.text.orEmpty(),
                            onValueChange = { text ->
                                val kind = single?.kind ?: LiteralKind.Text
                                update(
                                    filter.copy(
                                        value = FilterValue.Single(FilterLiteral(kind, text)),
                                    ),
                                )
                            },
                            placeholder = "value",
                            contentDescription = "Filter value for ${filter.column}",
                            modifier = Modifier.width(FILTER_SINGLE_VALUE_WIDTH_DP.dp),
                            focusRequester = if (shouldFocusValue) valueFocusRequester else null,
                        )
                    }
                }
                ValueKind.Pair -> {
                    val pair = filter.value as? FilterValue.Pair
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        CompactTextInput(
                            value = pair?.first?.text.orEmpty(),
                            onValueChange = { text ->
                                val first = pair?.first ?: FilterLiteral(LiteralKind.Text, "")
                                val second = pair?.second ?: FilterLiteral(LiteralKind.Text, "")
                                update(
                                    filter.copy(
                                        value = FilterValue.Pair(first.copy(text = text), second),
                                    ),
                                )
                            },
                            modifier = Modifier.width(FILTER_SINGLE_VALUE_WIDTH_DP.dp),
                            placeholder = "from",
                            contentDescription = "Filter value from ${filter.column}",
                            focusRequester = if (shouldFocusValue) valueFocusRequester else null,
                        )
                        Text("and", style = MaterialTheme.typography.labelSmall)
                        CompactTextInput(
                            value = pair?.second?.text.orEmpty(),
                            onValueChange = { text ->
                                val first = pair?.first ?: FilterLiteral(LiteralKind.Text, "")
                                val second = pair?.second ?: FilterLiteral(LiteralKind.Text, "")
                                update(
                                    filter.copy(
                                        value = FilterValue.Pair(first, second.copy(text = text)),
                                    ),
                                )
                            },
                            modifier = Modifier.width(FILTER_SINGLE_VALUE_WIDTH_DP.dp),
                            placeholder = "to",
                            contentDescription = "Filter value to ${filter.column}",
                        )
                    }
                }
                ValueKind.List -> {
                    val listValue = filter.value as? FilterValue.ListValue
                    val session =
                        remember(filter.id, filter.column, filter.op) { InListSessionState() }
                    val currentLiterals = listValue?.literals.orEmpty()
                    session.literals = currentLiterals
                    session.syncIds(currentLiterals.size)
                    var pendingSplitState by
                        remember(filter.id, filter.column, filter.op) {
                            mutableStateOf<PendingInListSplit?>(null)
                        }
                    var pendingFocusIndex by
                        remember(filter.id, filter.column, filter.op) { mutableStateOf<Int?>(null) }
                    if (
                        session.pendingSplit != null &&
                            session.pendingSplit?.targetIndex !in currentLiterals.indices
                    ) {
                        session.pendingSplit = null
                        pendingSplitState = null
                    }
                    if (
                        pendingFocusIndex != null && pendingFocusIndex !in currentLiterals.indices
                    ) {
                        pendingFocusIndex = null
                    }
                    val listItemFocusRequester =
                        remember(filter.id, filter.column, filter.op) { FocusRequester() }
                    val focusTargetIndex = pendingSplitState?.targetIndex ?: pendingFocusIndex
                    if (focusTargetIndex != null) {
                        LaunchedEffect(focusTargetIndex, currentLiterals.size) {
                            if (focusTargetIndex in currentLiterals.indices) {
                                listItemFocusRequester.requestFocus()
                            }
                        }
                    }
                    // Each input and its remove action form one FlowRow item, so wrapping never
                    // splits a value from the button that deletes it.
                    listValue?.literals?.forEachIndexed { index, literal ->
                        key(session.itemIds[index]) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CompactTextInput(
                                    value = literal.text,
                                    onValueChange = {},
                                    onTextChange = { text ->
                                        pendingFocusIndex = null
                                        val previousSize = session.literals.size
                                        val insertAnchor =
                                            session.pendingSplit
                                                ?.takeIf {
                                                    index == it.sourceIndex &&
                                                        it.targetIndex in session.literals.indices
                                                }
                                                ?.targetIndex ?: index
                                        val result =
                                            applyInListEdit(
                                                literals = session.literals,
                                                index = index,
                                                text = text,
                                                splitOnComma = literal.kind != LiteralKind.Text,
                                                pendingSplit = session.pendingSplit,
                                            )
                                        val delta = result.literals.size - previousSize
                                        if (delta > 0) {
                                            session.onInsertAfter(insertAnchor, delta)
                                        }
                                        session.syncIds(result.literals.size)
                                        session.literals = result.literals
                                        session.pendingSplit = result.pendingSplit
                                        pendingSplitState = result.pendingSplit
                                        update(
                                            filter.copy(
                                                value = FilterValue.ListValue(result.literals),
                                            ),
                                        )
                                        result.literals.getOrNull(index)?.text.orEmpty()
                                    },
                                    modifier =
                                        Modifier.width(filterListValueWidthDp(literal.kind).dp),
                                    placeholder =
                                        if (literal.kind != LiteralKind.Text) "value, …"
                                        else "value",
                                    contentDescription =
                                        "Filter value ${index + 1} for ${filter.column}",
                                    focusRequester =
                                        when {
                                            focusTargetIndex == index -> listItemFocusRequester
                                            shouldFocusValue && index == 0 -> valueFocusRequester
                                            else -> null
                                        },
                                    focusAtEnd = focusTargetIndex == index,
                                    onFocusGained = {
                                        if (session.pendingSplit?.targetIndex == index) {
                                            session.pendingSplit = null
                                            pendingSplitState = null
                                        }
                                        if (pendingFocusIndex == index) {
                                            pendingFocusIndex = null
                                        }
                                    },
                                )
                                if ((listValue.literals.size) > 1) {
                                    val removeDescription =
                                        "Remove value ${index + 1} for ${filter.column}"
                                    CompactIconButton(
                                        contentDescription = removeDescription,
                                        onClick = {
                                            session.pendingSplit = null
                                            pendingSplitState = null
                                            pendingFocusIndex = null
                                            session.onRemoveAt(index)
                                            val items =
                                                listValue.literals.filterIndexed { i, _ ->
                                                    i != index
                                                }
                                            session.literals = items
                                            update(
                                                filter.copy(value = FilterValue.ListValue(items)),
                                            )
                                        },
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = null)
                                    }
                                }
                            }
                        }
                    }
                    CompactIconButton(
                        contentDescription = "Add value",
                        onClick = {
                            val current = listValue?.literals.orEmpty()
                            if (current.size < MAX_IN_LIST_SIZE) {
                                session.pendingSplit = null
                                pendingSplitState = null
                                session.onAppend()
                                val kind = current.firstOrNull()?.kind ?: LiteralKind.Text
                                val items = current + FilterLiteral(kind, "")
                                session.literals = items
                                pendingFocusIndex = items.lastIndex
                                update(filter.copy(value = FilterValue.ListValue(items)))
                            }
                        },
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Add value")
                    }
                }
            }
        }
        if (showRemoveAction) {
            Row(modifier = Modifier.padding(top = 2.dp)) {
                CompactFilterBuilderAction(onClick = { queryViewModel.removeFilterNode(path) }) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                    )
                    Text("Remove", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun <T> FilterDropdown(
    label: String,
    value: String,
    options: List<Pair<T, String>>,
    onSelected: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        CompactSelectSurface(label = label, value = value, onClick = { expanded = true })
        SafeDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            ScrollableMenuColumn {
                for ((option, display) in options) {
                    MenuActionRow(
                        text = display,
                        selected = display == value,
                        onClick = {
                            onSelected(option)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactSelectSurface(
    label: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth().height(30.dp).clickable(onClick = onClick),
        shape = RoundedCornerShape(2.dp),
        color = MaterialTheme.colorScheme.surface,
        border =
            androidx.compose.foundation.BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant,
            ),
    ) {
        Row(
            modifier = Modifier.padding(start = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                "$label:",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
                maxLines = 1,
                softWrap = false,
            )
            Text(
                value,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
                textAlign = TextAlign.Start,
                modifier = Modifier.weight(1f, fill = true),
            )
            Icon(
                Icons.Default.ArrowDropDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.outline,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

internal fun resolveAcceptedTextFieldValue(
    next: TextFieldValue,
    accepted: String,
): TextFieldValue {
    if (accepted == next.text) return next
    val trimmedStart = next.text.trimStart()
    val leadingTrimmed = next.text.length - trimmedStart.length
    if (accepted == trimmedStart || accepted == trimmedStart.trimEnd()) {
        val start = (next.selection.start - leadingTrimmed).coerceIn(0, accepted.length)
        val end = (next.selection.end - leadingTrimmed).coerceIn(0, accepted.length)
        return TextFieldValue(accepted, TextRange(start, end))
    }
    return TextFieldValue(accepted, TextRange(accepted.length))
}

@Composable
private fun CompactTextInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    focusAtEnd: Boolean = false,
    onFocusGained: (() -> Unit)? = null,
    onTextChange: ((String) -> String)? = null,
) {
    val textStyle =
        MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurface)
    var focused by remember { mutableStateOf(false) }
    val currentFocusAtEnd by rememberUpdatedState(focusAtEnd)
    val currentOnFocusGained by rememberUpdatedState(onFocusGained)
    var textFieldValue by remember { mutableStateOf(TextFieldValue(value, TextRange.Zero)) }
    if (textFieldValue.text != value) {
        textFieldValue =
            TextFieldValue(value, if (focused) TextRange(value.length) else TextRange.Zero)
    }
    Box(
        modifier =
            modifier
                .height(30.dp)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(2.dp))
                .semantics { this.contentDescription = contentDescription }
                .padding(horizontal = 8.dp, vertical = 7.dp),
    ) {
        BasicTextField(
            value = textFieldValue,
            onValueChange = { next ->
                val accepted =
                    onTextChange?.invoke(next.text)
                        ?: run {
                            onValueChange(next.text)
                            next.text
                        }
                textFieldValue = resolveAcceptedTextFieldValue(next, accepted)
            },
            singleLine = true,
            textStyle = textStyle,
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            modifier =
                Modifier.fillMaxWidth()
                    .onFocusChanged { state ->
                        val gainedFocus = !focused && state.isFocused
                        focused = state.isFocused
                        if (gainedFocus) {
                            if (currentFocusAtEnd) {
                                textFieldValue =
                                    textFieldValue.copy(
                                        selection = TextRange(textFieldValue.text.length),
                                    )
                            }
                            currentOnFocusGained?.invoke()
                        } else if (!state.isFocused && textFieldValue.selection != TextRange.Zero) {
                            textFieldValue = textFieldValue.copy(selection = TextRange.Zero)
                        }
                    }
                    .then(
                        if (focusRequester != null) Modifier.focusRequester(focusRequester)
                        else Modifier,
                    ),
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (textFieldValue.text.isEmpty()) {
                        Text(
                            placeholder,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline,
                            maxLines = 1,
                        )
                    }
                    innerTextField()
                }
            },
        )
    }
}

@Composable
private fun CompactIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier =
            modifier
                .size(28.dp)
                .semantics { this.contentDescription = contentDescription }
                .clickable(onClick = onClick)
                .padding(6.dp),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

internal fun filterListValueWidthDp(kind: LiteralKind): Int =
    when (kind) {
        LiteralKind.DateTime -> FILTER_SINGLE_VALUE_WIDTH_DP
        LiteralKind.Text -> FILTER_LIST_TEXT_VALUE_WIDTH_DP
        else -> FILTER_LIST_VALUE_WIDTH_DP
    }

// Space-separated timestamps such as "2025-07-03 09:12:00" are 19 characters.
// BETWEEN reuses this width so from/and/to stay fully readable when the pair wraps.
internal const val FILTER_SINGLE_VALUE_WIDTH_DP = 176
internal val FilterRowHorizontalPadding = 8.dp
internal const val FILTER_TABLE_DROPDOWN_WIDTH_DP = 152
internal const val FILTER_COLUMN_DROPDOWN_WIDTH_DP = 140
// "Op:" + BETWEEN + the dropdown arrow need this width; shorter labels still ellipsize.
internal const val FILTER_OP_DROPDOWN_WIDTH_DP = 128
private const val FILTER_LIST_VALUE_WIDTH_DP = 96
private const val FILTER_LIST_TEXT_VALUE_WIDTH_DP = 132
private const val FILTER_BOOL_VALUE_WIDTH_DP = 80

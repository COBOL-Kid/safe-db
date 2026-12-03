package com.safedb.explore

import com.safedb.model.QueryResult
import com.safedb.model.ResultCell
import com.safedb.model.ResultColumn
import com.safedb.model.classifyColumn
import com.safedb.model.isNumeric
import java.math.BigDecimal
import java.util.BitSet

fun applyExplore(sample: QueryResult, config: ExploreConfig): ExplorePreviewResult {
    val engine = PivotEngine(sample, config)
    return engine.apply()
}

private class PivotEngine(private val sample: QueryResult, private val config: ExploreConfig) {
    private val sampleIndex = SampleIndex(sample)
    private val numericColumns =
        sample.columns.associate { it.name to classifyColumn(it.dataType).isNumeric() }
    private val warnings = linkedSetOf<String>()
    private val rowDimensions = config.rowDimensions.filterKnown(sampleIndex, warnings, "row")
    private val columnDimensions =
        config.columnDimensions.filterKnown(sampleIndex, warnings, "column")
    private val measures =
        config.measures
            .ifEmpty { listOf(PivotMeasure.countRows()) }
            .filterValid(sampleIndex, warnings)
            .ifEmpty { listOf(PivotMeasure.countRows()) }

    // Cache keys must remain unmutated BitSet clones so HashMap hashes/equality never drift;
    // activeRows is only updated through updateActiveRows/retainActiveRows, which replace it
    // with a fresh BitSet and clear aggregateCache so no entry can alias a mutated mask or
    // outlive a filter stage.
    private var activeRows: BitSet = BitSet(sample.rows.size).apply { set(0, sample.rows.size) }
    private val aggregateCache = mutableMapOf<BitSet, Map<String, ResultCell>>()

    private fun updateActiveRows(newRows: BitSet) {
        activeRows = newRows.clone() as BitSet
        aggregateCache.clear()
    }

    private fun retainActiveRows(mask: BitSet) {
        activeRows = intersect(activeRows, mask)
        aggregateCache.clear()
    }

    fun apply(): ExplorePreviewResult {
        var records =
            sample.rows.mapIndexedNotNull { index, row ->
                if (!passesSourceFilters(row)) return@mapIndexedNotNull null
                PivotRecord(
                    index = index,
                    row = row,
                    rowBuckets = rowDimensions.map { bucketFor(row, it) },
                    columnBuckets = columnDimensions.map { bucketFor(row, it) },
                )
            }
        updateActiveRows(BitSet(sample.rows.size).apply { records.forEach { set(it.index) } })
        val axisColumns = (rowDimensions + columnDimensions).mapTo(mutableSetOf()) { it.column }
        config.filters
            .filterIsInstance<PivotFilter.Value>()
            .filter { it.column !in axisColumns }
            .forEach { filter ->
                val columnIndex = sampleIndex.columnIndex(filter.column) ?: return@forEach
                val groupedRows = linkedMapOf<String, BitSet>()
                records.forEach { record ->
                    val key = pivotCellKey(record.row.getOrNull(columnIndex))
                    groupedRows.getOrPut(key, ::BitSet).set(record.index)
                }
                val scored = groupedRows.map { (key, rows) ->
                    key to aggregateDecimal(rows, activeRows, filter.measureAlias)
                }
                val retainedKeys =
                    when (filter.op) {
                        ValueFilterOp.Top ->
                            scored
                                .sortedByDescending { it.second }
                                .take(filter.count.coerceAtLeast(1))
                                .mapTo(mutableSetOf()) { it.first }
                        ValueFilterOp.Bottom ->
                            scored
                                .sortedBy { it.second }
                                .take(filter.count.coerceAtLeast(1))
                                .mapTo(mutableSetOf()) { it.first }
                        else ->
                            scored
                                .filter { (_, value) -> passesValueComparison(value, filter) }
                                .mapTo(mutableSetOf()) { it.first }
                    }
                val retainedRows = BitSet(sample.rows.size)
                retainedKeys.forEach { key -> groupedRows[key]?.let(retainedRows::or) }
                retainActiveRows(retainedRows)
                records = records.filter { activeRows[it.index] }
            }
        var rowRoot = buildTree(records, rowDimensions, activeRows) { it.rowBuckets }
        var columnRoot = buildTree(records, columnDimensions, activeRows) { it.columnBuckets }
        if (
            config.filters.filterIsInstance<PivotFilter.Value>().any { filter ->
                rowDimensions.any { it.column == filter.column }
            }
        ) {
            val retained = retainedAxisRows(rowRoot, rowDimensions)
            retainActiveRows(retained)
            records = records.filter { activeRows[it.index] }
            rowRoot = buildTree(records, rowDimensions, activeRows) { it.rowBuckets }
            columnRoot = buildTree(records, columnDimensions, activeRows) { it.columnBuckets }
        }
        if (
            config.filters.filterIsInstance<PivotFilter.Value>().any { filter ->
                columnDimensions.any { it.column == filter.column }
            }
        ) {
            val retainedColumns = retainedAxisRows(columnRoot, columnDimensions)
            retainActiveRows(retainedColumns)
            records = records.filter { activeRows[it.index] }
            rowRoot = buildTree(records, rowDimensions, activeRows) { it.rowBuckets }
            columnRoot = buildTree(records, columnDimensions, activeRows) { it.columnBuckets }
        }
        val rawRowSlices = buildRowSlices(rowRoot)
        val rawColumnSlices = buildColumnSlices(columnRoot)
        val maxColumns = rawColumnSlices.take(MAX_VISIBLE_COLUMN_LEAVES)
        val cellsPerRow = (maxColumns.size.coerceAtLeast(1) * measures.size.coerceAtLeast(1))
        val maxRowCount = (MAX_VISIBLE_PIVOT_CELLS / cellsPerRow).coerceAtLeast(1)
        val visibleRows = rawRowSlices.take(maxRowCount)
        val overflowMessage =
            when {
                rawColumnSlices.size > MAX_VISIBLE_COLUMN_LEAVES ->
                    "This pivot has ${rawColumnSlices.size} visible column groups. Showing the first $MAX_VISIBLE_COLUMN_LEAVES; filter, group, or collapse fields to see a smaller view."
                rawRowSlices.size > maxRowCount ->
                    "This pivot exceeds $MAX_VISIBLE_PIVOT_CELLS visible cells. Showing the first $maxRowCount rows; filter, group, or collapse fields to see a smaller view."
                else -> null
            }
        overflowMessage?.let(warnings::add)

        val rowHeaderCount = rowDimensions.size
        val columns = buildOutputColumns(maxColumns)
        val resultRows = mutableListOf<List<ResultCell>>()
        val formattedRows = mutableListOf<List<String>>()
        val rowEntries = mutableListOf<PivotRowEntry>()
        val lineage = linkedMapOf<String, List<Int>>()

        for (rowSlice in visibleRows) {
            rowEntries += rowSlice.toEntry()
            val cells = mutableListOf<ResultCell>()
            val formatted = mutableListOf<String>()
            if (rowHeaderCount > 0) {
                val headers = rowHeaderValues(rowSlice)
                cells += headers.map { value ->
                    if (value.isEmpty()) ResultCell.Null else ResultCell.text(value)
                }
                formatted += headers
            }
            for (columnSlice in maxColumns) {
                val rowBits = rowSlice.node.rows
                val columnBits = columnSlice.node.rows
                val matching = intersect(rowBits, columnBits)
                for (measure in measures) {
                    val cell =
                        if (rowSlice.kind == PivotRowKind.Group) {
                            ResultCell.Null
                        } else {
                            transformedValue(rowSlice.node, columnSlice.node, measure)
                        }
                    cells += cell
                    formatted +=
                        if (rowSlice.kind == PivotRowKind.Group) ""
                        else formatPivotCell(cell, measure)
                    lineage[cellKey(rowSlice.pathKey, columnSlice.pathKey, measure.alias)] =
                        matching.toIndexList()
                }
            }
            resultRows += cells
            formattedRows += formatted
        }

        val resultWarnings = warnings.toList()
        val columnLeaves = maxColumns.map { it.toLeaf() }
        val headerRows = buildColumnHeaders(maxColumns)
        val columnGroups = maxColumns.mapIndexed { index, slice ->
            ExploreColumnGroup(
                label = slice.labels.lastOrNull(),
                startColumnIndex = rowHeaderCount + index * measures.size,
                measureAliases = measures.map { it.alias },
                isTotal = slice.isGrandTotal || slice.isSubtotal,
            )
        }
        return ExplorePreviewResult(
            result =
                QueryResult(
                    columns = columns,
                    rows = resultRows,
                    rowCount = resultRows.size,
                    truncated = sample.truncated,
                    warnings = resultWarnings,
                ),
            warnings = warnings.toList(),
            layout =
                ExplorePivotLayout(
                    rowDimensions = rowDimensions,
                    columnDimension = columnDimensions.firstOrNull(),
                    columnDimensions = columnDimensions,
                    measures = measures,
                    columnGroups = columnGroups,
                    hasGrandTotalRow = rowEntries.lastOrNull()?.kind == PivotRowKind.GrandTotal,
                    rowEntries = rowEntries,
                    columnLeaves = columnLeaves,
                    columnHeaderRows = headerRows,
                    formattedRows = formattedRows,
                    cellLineage = lineage,
                    overflowMessage = overflowMessage,
                ),
        )
    }

    private fun passesSourceFilters(row: List<ResultCell>): Boolean =
        passesPivotFilters(row, config.filters, sampleIndex)

    private fun bucketFor(row: List<ResultCell>, dimension: PivotDimension): ExploreBucket {
        val cell = sampleIndex.cellOrNull(row, dimension.column)
        if (cell == null || cell is ResultCell.Null) {
            return ExploreBucket(
                "<null>",
                config.nullBucketLabel,
                config.nullBucketLabel,
                ordinal = null,
            )
        }
        return groupingBucket(
            cell,
            dimension.grouping,
            dimension.label,
            WeekKeyStyle.Unpadded,
            numericText = numericColumns[dimension.column] == true,
        ) {
            warnings += it
        }
    }

    private fun buildTree(
        records: List<PivotRecord>,
        dimensions: List<PivotDimension>,
        filteredRows: BitSet,
        buckets: (PivotRecord) -> List<ExploreBucket>,
    ): AxisNode {
        val root =
            AxisNode(
                null,
                depth = 0,
                pathKey = "",
                parent = null,
                rows = filteredRows.clone() as BitSet,
            )
        for (record in records) {
            var node = root
            buckets(record).forEachIndexed { index, bucket ->
                val path =
                    if (node.pathKey.isEmpty()) escapePath(bucket.key)
                    else "${node.pathKey}/${escapePath(bucket.key)}"
                node =
                    node.children.getOrPut(bucket.key) {
                        AxisNode(bucket, depth = index + 1, pathKey = path, parent = node)
                    }
                node.rows.set(record.index)
            }
        }
        if (dimensions.isEmpty()) root.rows.or(filteredRows)
        return root
    }

    private fun buildRowSlices(root: AxisNode): List<RowSlice> {
        if (rowDimensions.isEmpty())
            return listOf(
                RowSlice(root, "", PivotRowKind.Leaf, hasChildren = false, expanded = true),
            )
        val out = mutableListOf<RowSlice>()
        sortAxisChildren(root, rowDimensions.first()).forEach { flattenRowNode(it, out) }
        if (config.showColumnTotals && root.rows.cardinality() > 0) {
            out +=
                RowSlice(
                    root,
                    "Total",
                    PivotRowKind.GrandTotal,
                    hasChildren = false,
                    expanded = true,
                )
        }
        return out
    }

    private fun flattenRowNode(node: AxisNode, out: MutableList<RowSlice>) {
        val hasChildren = node.children.isNotEmpty()
        val collapsed = node.pathKey in config.collapsedRowPaths
        if (!hasChildren) {
            out +=
                RowSlice(
                    node,
                    node.bucket?.label.orEmpty(),
                    PivotRowKind.Leaf,
                    hasChildren = false,
                    expanded = true,
                )
            return
        }
        val dimension = rowDimensions.getOrNull(node.depth - 1)
        val showSubtotal = config.showSubtotals && dimension?.showSubtotals != false
        if (collapsed) {
            out +=
                RowSlice(
                    node,
                    node.bucket?.label.orEmpty(),
                    PivotRowKind.Subtotal,
                    hasChildren = true,
                    expanded = false,
                )
            return
        }
        if (config.subtotalPosition == SubtotalPosition.Top && showSubtotal) {
            out +=
                RowSlice(
                    node,
                    "${node.bucket?.label.orEmpty()} total",
                    PivotRowKind.Subtotal,
                    hasChildren = true,
                    expanded = true,
                )
        }
        val childDimension = rowDimensions.getOrNull(node.depth)
        val children =
            if (childDimension == null) node.children.values.toList()
            else sortAxisChildren(node, childDimension)
        children.forEach { flattenRowNode(it, out) }
        if (config.subtotalPosition == SubtotalPosition.Bottom && showSubtotal) {
            out +=
                RowSlice(
                    node,
                    "${node.bucket?.label.orEmpty()} total",
                    PivotRowKind.Subtotal,
                    hasChildren = true,
                    expanded = true,
                )
        }
    }

    private fun buildColumnSlices(root: AxisNode): List<ColumnSlice> {
        if (columnDimensions.isEmpty())
            return listOf(ColumnSlice(root, emptyList(), isSubtotal = false, isGrandTotal = false))
        val out = mutableListOf<ColumnSlice>()
        sortAxisChildren(root, columnDimensions.first()).forEach { flattenColumnNode(it, out) }
        if (config.showRowTotals)
            out += ColumnSlice(root, listOf("Total"), isSubtotal = false, isGrandTotal = true)
        return out
    }

    private fun flattenColumnNode(node: AxisNode, out: MutableList<ColumnSlice>) {
        val labels = node.labels()
        val hasChildren = node.children.isNotEmpty()
        val collapsed = node.pathKey in config.collapsedColumnPaths
        if (!hasChildren || collapsed) {
            out += ColumnSlice(node, labels, isSubtotal = collapsed, isGrandTotal = false)
            return
        }
        val childDimension = columnDimensions.getOrNull(node.depth)
        val children =
            if (childDimension == null) node.children.values.toList()
            else sortAxisChildren(node, childDimension)
        children.forEach { flattenColumnNode(it, out) }
        val dimension = columnDimensions.getOrNull(node.depth - 1)
        if (config.showSubtotals && dimension?.showSubtotals != false) {
            out +=
                ColumnSlice(
                    node,
                    labels.dropLast(1) + "${labels.last()} total",
                    isSubtotal = true,
                    isGrandTotal = false,
                )
        }
    }

    private fun retainedAxisRows(root: AxisNode, dimensions: List<PivotDimension>): BitSet {
        val retained = BitSet(sample.rows.size)
        if (dimensions.isEmpty()) {
            retained.or(root.rows)
            return retained
        }
        fun walk(node: AxisNode) {
            val dimension = dimensions.getOrNull(node.depth)
            if (dimension == null) {
                retained.or(node.rows)
                return
            }
            filterAxisChildren(node, dimension).forEach(::walk)
        }
        walk(root)
        return retained
    }

    private fun filterAxisChildren(node: AxisNode, dimension: PivotDimension): List<AxisNode> {
        var children = node.children.values.toList()
        config.filters
            .filterIsInstance<PivotFilter.Value>()
            .filter { it.column == dimension.column }
            .forEach { filter ->
                val scored = children.map {
                    it to aggregateDecimal(it.rows, activeRows, filter.measureAlias)
                }
                children =
                    when (filter.op) {
                        ValueFilterOp.Top ->
                            scored
                                .sortedByDescending { it.second }
                                .take(filter.count.coerceAtLeast(1))
                                .map { it.first }
                        ValueFilterOp.Bottom ->
                            scored
                                .sortedBy { it.second }
                                .take(filter.count.coerceAtLeast(1))
                                .map { it.first }
                        else ->
                            scored
                                .filter { (_, value) -> passesValueComparison(value, filter) }
                                .map { it.first }
                    }
            }
        return children
    }

    private fun sortAxisChildren(node: AxisNode, dimension: PivotDimension): List<AxisNode> {
        val children = node.children.values.toList()
        val sort = config.sort
        var descending = sort?.dir == SortDir.Desc
        val comparator =
            when (val target = sort?.target) {
                is ExploreSortTarget.Dimension ->
                    if (target.column == dimension.column) {
                        Comparator<AxisNode> { left, right ->
                            compareExploreBuckets(left.bucket, right.bucket, ignoreCase = false)
                        }
                    } else {
                        dimensionComparator(dimension).also {
                            descending =
                                dimension.sortMode == DimensionSortMode.LabelDescending ||
                                    dimension.sortMode == DimensionSortMode.ValueDescending
                        }
                    }
                is ExploreSortTarget.Measure ->
                    Comparator { left, right ->
                        aggregateDecimal(left.rows, activeRows, target.alias)
                            .compareTo(aggregateDecimal(right.rows, activeRows, target.alias))
                    }
                null ->
                    dimensionComparator(dimension).also {
                        descending =
                            dimension.sortMode == DimensionSortMode.LabelDescending ||
                                dimension.sortMode == DimensionSortMode.ValueDescending
                    }
            }
        if (comparator == null) return children
        return if (descending) children.sortedWith(comparator.reversed())
        else children.sortedWith(comparator)
    }

    private fun dimensionComparator(dimension: PivotDimension): Comparator<AxisNode>? =
        when (dimension.sortMode) {
            DimensionSortMode.SourceOrder ->
                if (dimension.grouping == PivotGrouping.Exact) null
                else
                    Comparator { left, right ->
                        compareExploreBuckets(left.bucket, right.bucket, ignoreCase = false)
                    }
            DimensionSortMode.LabelAscending,
            DimensionSortMode.LabelDescending ->
                Comparator { left, right ->
                    compareExploreBuckets(left.bucket, right.bucket, ignoreCase = false)
                }
            DimensionSortMode.ValueAscending,
            DimensionSortMode.ValueDescending ->
                dimension.sortMeasureAlias?.let { alias ->
                    Comparator { left, right ->
                        aggregateDecimal(left.rows, activeRows, alias)
                            .compareTo(aggregateDecimal(right.rows, activeRows, alias))
                    }
                }
        }

    private fun passesValueComparison(value: BigDecimal, filter: PivotFilter.Value): Boolean {
        val first = filter.value.toBigDecimalOrNull() ?: return true
        return when (filter.op) {
            ValueFilterOp.GreaterThan -> value > first
            ValueFilterOp.GreaterThanOrEqual -> value >= first
            ValueFilterOp.LessThan -> value < first
            ValueFilterOp.LessThanOrEqual -> value <= first
            ValueFilterOp.Between ->
                value >= first && value <= (filter.secondValue?.toBigDecimalOrNull() ?: first)
            ValueFilterOp.Top,
            ValueFilterOp.Bottom -> true
        }
    }

    private fun transformedValue(
        rowNode: AxisNode,
        columnNode: AxisNode,
        measure: PivotMeasure,
    ): ResultCell {
        val raw = aggregateValues(rowNode.rows, columnNode.rows)[measure.alias] ?: ResultCell.Null
        val rawDecimal = resultCellDecimal(raw)
        if (measure.showAs.mode == ShowAsMode.Value || rawDecimal == null) return raw
        val denominator: BigDecimal?
        val value =
            when (measure.showAs.mode) {
                ShowAsMode.Value -> rawDecimal
                ShowAsMode.PercentGrandTotal -> {
                    denominator = aggregateDecimal(activeRows, activeRows, measure.alias)
                    ratio(rawDecimal, denominator)
                }
                ShowAsMode.PercentRowTotal -> {
                    denominator = aggregateDecimal(rowNode.rows, activeRows, measure.alias)
                    ratio(rawDecimal, denominator)
                }
                ShowAsMode.PercentColumnTotal -> {
                    denominator = aggregateDecimal(activeRows, columnNode.rows, measure.alias)
                    ratio(rawDecimal, denominator)
                }
                ShowAsMode.PercentParent -> {
                    val baseIsColumn = columnDimensions.any {
                        it.id == measure.showAs.baseDimensionId
                    }
                    denominator =
                        if (baseIsColumn) {
                            aggregateDecimal(
                                rowNode.rows,
                                columnNode.parent?.rows ?: activeRows,
                                measure.alias,
                            )
                        } else {
                            aggregateDecimal(
                                rowNode.parent?.rows ?: activeRows,
                                columnNode.rows,
                                measure.alias,
                            )
                        }
                    ratio(rawDecimal, denominator)
                }
                ShowAsMode.DifferenceFrom,
                ShowAsMode.PercentDifferenceFrom,
                ShowAsMode.RunningTotal,
                ShowAsMode.PercentRunningTotal,
                ShowAsMode.RankAscending,
                ShowAsMode.RankDescending ->
                    siblingTransform(rowNode, columnNode, measure, rawDecimal)
            }
        return value?.toPivotResultCell() ?: ResultCell.Null
    }

    private fun siblingTransform(
        rowNode: AxisNode,
        columnNode: AxisNode,
        measure: PivotMeasure,
        raw: BigDecimal,
    ): BigDecimal? {
        val useColumns = columnDimensions.any { it.id == measure.showAs.baseDimensionId }
        val node = if (useColumns) columnNode else rowNode
        val parent = node.parent ?: return null
        val dimensions = if (useColumns) columnDimensions else rowDimensions
        val dimension = dimensions.getOrNull(node.depth - 1)
        val siblings =
            if (dimension == null) {
                parent.children.values.toList()
            } else {
                sortAxisChildren(parent, dimension)
            }
        val index = siblings.indexOf(node)
        if (index < 0) return null
        fun siblingValue(sibling: AxisNode): BigDecimal =
            if (useColumns) {
                aggregateDecimal(rowNode.rows, sibling.rows, measure.alias)
            } else {
                aggregateDecimal(sibling.rows, columnNode.rows, measure.alias)
            }
        return when (measure.showAs.mode) {
            ShowAsMode.DifferenceFrom -> {
                val base =
                    measure.showAs.baseItemKey?.let { key ->
                        siblings.firstOrNull { it.bucket?.key == key }
                    } ?: siblings.getOrNull(index - 1) ?: return null
                raw.subtract(siblingValue(base))
            }
            ShowAsMode.PercentDifferenceFrom -> {
                val base =
                    measure.showAs.baseItemKey?.let { key ->
                        siblings.firstOrNull { it.bucket?.key == key }
                    } ?: siblings.getOrNull(index - 1) ?: return null
                val baseValue = siblingValue(base)
                ratio(raw.subtract(baseValue), baseValue)
            }
            ShowAsMode.RunningTotal ->
                siblings.take(index + 1).fold(BigDecimal.ZERO) { total, sibling ->
                    total + siblingValue(sibling)
                }
            ShowAsMode.PercentRunningTotal -> {
                val running =
                    siblings.take(index + 1).fold(BigDecimal.ZERO) { total, sibling ->
                        total + siblingValue(sibling)
                    }
                val total =
                    siblings.fold(BigDecimal.ZERO) { sum, sibling -> sum + siblingValue(sibling) }
                ratio(running, total)
            }
            ShowAsMode.RankAscending,
            ShowAsMode.RankDescending -> {
                val sorted =
                    if (measure.showAs.mode == ShowAsMode.RankAscending) {
                        siblings.sortedBy(::siblingValue)
                    } else {
                        siblings.sortedByDescending(::siblingValue)
                    }
                BigDecimal(sorted.indexOf(node) + 1)
            }
            else -> raw
        }
    }

    private fun aggregateDecimal(rows: BitSet, columns: BitSet, alias: String): BigDecimal =
        resultCellDecimal(aggregateValues(rows, columns)[alias]) ?: BigDecimal.ZERO

    private fun aggregateValues(rowBits: BitSet, columnBits: BitSet): Map<String, ResultCell> {
        val matching = intersect(rowBits, columnBits)
        // intersect() returns a fresh unmutated BitSet clone that is never modified after
        // lookup/put.
        return aggregateCache.getOrPut(matching) {
            val rowIndexes = matching.toIndexList()
            val resolved = linkedMapOf<String, ResultCell>()
            val resolving = mutableSetOf<String>()

            fun resolve(measure: PivotMeasure): ResultCell {
                resolved[measure.alias]?.let {
                    return it
                }
                if (!resolving.add(measure.alias)) {
                    warnings += "Calculated measure '${measure.label}' contains a cycle"
                    return ResultCell.Null
                }
                val value =
                    if (measure.formula.isNullOrBlank()) {
                        computeMeasure(rowIndexes, measure)
                    } else {
                        val references = formulaReferences(measure.formula)
                        val values = references.associateWith { alias ->
                            val dependency = measures.firstOrNull { it.alias == alias }
                            if (dependency == null) {
                                warnings += "${measure.label}: unknown measure '$alias'"
                                null
                            } else {
                                resultCellDecimal(resolve(dependency))
                            }
                        }
                        val result = evaluatePivotFormula(measure.formula, values)
                        result.error?.let { warnings += "${measure.label}: $it" }
                        result.value?.toPivotResultCell() ?: ResultCell.Null
                    }
                resolving.remove(measure.alias)
                resolved[measure.alias] = value
                return value
            }
            measures.forEach(::resolve)
            resolved
        }
    }

    private fun computeMeasure(rowIndexes: List<Int>, measure: PivotMeasure): ResultCell {
        val index = measure.sourceColumn?.let(sampleIndex::columnIndex)
        if (index == null) {
            if (measure.fn == MeasureFn.Count)
                return ResultCell.IntegerCell(rowIndexes.size.toLong())
            return aggregateMeasure(emptyList(), measure.fn)
        }
        val cells = rowIndexes.map { sample.rows[it].getOrNull(index) ?: ResultCell.Null }
        return aggregateMeasure(cells, measure.fn) { skipped ->
            warnings +=
                "Measure '${measure.label}' skipped $skipped non-numeric cell${if (skipped == 1) "" else "s"}"
        }
    }

    private fun rowHeaderValues(slice: RowSlice): List<String> {
        val path = slice.node.labels()
        return List(rowDimensions.size) { index ->
            when (slice.kind) {
                PivotRowKind.GrandTotal -> if (index == 0) slice.label else ""
                PivotRowKind.Subtotal ->
                    when {
                        index < slice.node.depth - 1 -> path.getOrElse(index) { "" }
                        index == slice.node.depth - 1 -> slice.label
                        else -> ""
                    }
                PivotRowKind.Group,
                PivotRowKind.Leaf -> path.getOrElse(index) { "" }
            }
        }
    }

    private fun buildOutputColumns(columns: List<ColumnSlice>): List<ResultColumn> = buildList {
        for ((_, label) in rowDimensions) {
            add(ResultColumn(label, "text"))
        }
        for ((_, labels, _, _) in columns) {
            for (measure in measures) {
                val prefix = labels.joinToString(" / ")
                add(
                    ResultColumn(
                        if (prefix.isEmpty()) measure.label else "$prefix ${measure.label}",
                        resultType(measure),
                    ),
                )
            }
        }
    }

    private fun buildColumnHeaders(columns: List<ColumnSlice>): List<List<PivotHeaderCell>> {
        if (columnDimensions.isEmpty()) return emptyList()
        return columnDimensions.indices.map { depth ->
            val cells = mutableListOf<PivotHeaderCell>()
            var start = 0
            while (start < columns.size) {
                val column = columns[start]
                val label = column.labels.getOrNull(depth).orEmpty()
                val prefix = column.labels.take(depth + 1)
                var end = start + 1
                while (end < columns.size && columns[end].labels.take(depth + 1) == prefix) end++
                val node = column.node.ancestorAtDepth(depth + 1)
                cells +=
                    PivotHeaderCell(
                        pathKey = node?.pathKey ?: column.pathKey,
                        label = label,
                        startLeafIndex = start,
                        leafSpan = end - start,
                        depth = depth,
                        hasChildren = node?.children?.isNotEmpty() == true,
                        expanded = node?.pathKey !in config.collapsedColumnPaths,
                        isTotal = column.isGrandTotal || column.isSubtotal,
                    )
                start = end
            }
            cells
        }
    }

    private fun formatPivotCell(cell: ResultCell, measure: PivotMeasure): String {
        if (cell is ResultCell.Null) return ""
        val decimal = resultCellDecimal(cell) ?: return resultCellText(cell)
        val configured = measure.numberFormat
        val kind =
            if (
                configured.kind == NumberFormatKind.Auto &&
                    measure.showAs.mode.name.startsWith("Percent")
            ) {
                NumberFormatKind.Percent
            } else {
                configured.kind
            }
        return formatExploreNumber(decimal, configured.copy(kind = kind))
    }
}

fun pivotCellKey(cell: ResultCell?): String =
    when (cell) {
        null,
        is ResultCell.Null -> "<null>"
        else -> "${cell::class.simpleName}:${resultCellText(cell)}"
    }

fun pivotCellMatches(cell: ResultCell?, includedKeys: Set<String>): Boolean {
    if (includedKeys.isEmpty()) return true
    if (pivotCellKey(cell) in includedKeys) return true
    val text =
        when (cell) {
            null,
            is ResultCell.Null -> "<null>"
            else -> resultCellText(cell)
        }
    return text in includedKeys
}

fun pivotCellLineageKey(rowPath: String, columnPath: String, measureAlias: String): String =
    cellKey(rowPath, columnPath, measureAlias)

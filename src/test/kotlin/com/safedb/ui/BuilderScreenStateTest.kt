package com.safedb.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.safedb.AppRoute
import com.safedb.canvas.CanvasPoint
import com.safedb.canvas.CanvasTableLike
import com.safedb.canvas.ColumnJoinPort
import com.safedb.canvas.JoinPortSide
import com.safedb.canvas.JoinPortVisibility
import com.safedb.canvas.RoutedJoinEdge
import com.safedb.model.FilterLiteral
import com.safedb.model.GroupSpec
import com.safedb.model.JoinSpec
import com.safedb.model.LiteralKind
import com.safedb.model.QueryRiskGate
import com.safedb.model.SortDirection
import com.safedb.model.SortSpec
import com.safedb.model.TableInfo
import com.safedb.model.TableRef
import com.safedb.query.QueryConfirmationCondition
import com.safedb.query.QueryConfirmationReasonCode
import com.safedb.query.QueryConfirmationRequirement
import com.safedb.query.QueryExecutionConfirmation
import com.safedb.query.QueryPlanStatus
import com.safedb.query.QueryRiskAssessment
import com.safedb.query.QueryRiskDecision
import com.safedb.query.QueryRiskEvaluation
import com.safedb.query.QueryRiskSeverity
import com.safedb.query.RiskDecisionReason
import com.safedb.query.RiskGateState
import com.safedb.viewmodel.CanvasViewportState
import com.safedb.viewmodel.canvasAxisScrollState
import com.safedb.viewmodel.canvasConstrainedPan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BuilderScreenStateTest {
    @Test
    fun connectionSwitchIgnoresTheAlreadyActiveConnection() {
        assertEquals(
            BuilderConnectionSwitchDecision.NoOp,
            builderConnectionSwitchDecision("c1", "c1", hasDraft = true),
        )
    }

    @Test
    fun connectionSwitchIsImmediateForAnEmptyCanvas() {
        assertEquals(
            BuilderConnectionSwitchDecision.SwitchImmediately,
            builderConnectionSwitchDecision("c1", "c2", hasDraft = false),
        )
    }

    @Test
    fun connectionSwitchRequiresConfirmationForAnExistingDraft() {
        assertEquals(
            BuilderConnectionSwitchDecision.ConfirmClear,
            builderConnectionSwitchDecision("c1", "c2", hasDraft = true),
        )
    }

    @Test
    fun connectionSwitchPlanNavigatesOnNoOpWhenRequested() {
        assertEquals(
            ConnectionSwitchPlan(
                switchNow = false,
                awaitConfirm = false,
                navigateOnCommit = AppRoute.Builder,
            ),
            planConnectionSwitch(BuilderConnectionSwitchDecision.NoOp, AppRoute.Builder),
        )
    }

    @Test
    fun connectionSwitchPlanSwitchesImmediatelyThenNavigates() {
        assertEquals(
            ConnectionSwitchPlan(
                switchNow = true,
                awaitConfirm = false,
                navigateOnCommit = AppRoute.Builder,
            ),
            planConnectionSwitch(
                BuilderConnectionSwitchDecision.SwitchImmediately,
                AppRoute.Builder,
            ),
        )
    }

    @Test
    fun connectionSwitchPlanDefersNavigationUntilConfirmClear() {
        assertEquals(
            ConnectionSwitchPlan(
                switchNow = false,
                awaitConfirm = true,
                navigateOnCommit = AppRoute.Builder,
            ),
            planConnectionSwitch(BuilderConnectionSwitchDecision.ConfirmClear, AppRoute.Builder),
        )
    }

    @Test
    fun connectionSwitchPlanOmitsNavigationWhenNoneRequested() {
        assertEquals(
            ConnectionSwitchPlan(switchNow = false, awaitConfirm = false, navigateOnCommit = null),
            planConnectionSwitch(BuilderConnectionSwitchDecision.NoOp, null),
        )
    }

    @Test
    fun builderContentBoundsIncludeTablesAndRoutedJoinLanes() {
        val table =
            CanvasTableLike(
                alias = "t0",
                x = 100f,
                y = 200f,
                width = 300f,
                height = 400f,
                tableInfo = TableInfo("public", "orders", emptyList(), emptyList()),
            )
        val first = CanvasPoint(50f, 150f)
        val last = CanvasPoint(500f, 700f)
        val edge =
            RoutedJoinEdge(
                points = listOf(first, CanvasPoint(500f, 150f), last),
                sourcePort = ColumnJoinPort(first, JoinPortSide.Left, JoinPortVisibility.Visible),
                targetPort = ColumnJoinPort(last, JoinPortSide.Right, JoinPortVisibility.Visible),
            )

        assertEquals(
            Rect(50f, 150f, 500f, 700f),
            builderCanvasContentBounds(listOf(table), listOf(edge)),
        )
    }

    @Test
    fun builderWorkspaceIncludesNegativeContentAndPreservesTheMinimumLayoutArea() {
        val workspace =
            builderCanvasWorkspaceBounds(
                contentBounds = Rect(-240f, -80f, 500f, 700f),
                minimumSize = Size(2_400f, 1_800f),
                padding = 36f,
            )

        assertEquals(Rect(-276f, -116f, 2_400f, 1_800f), workspace)
    }

    @Test
    fun fittedBuilderPanSurvivesWorkspaceConstraintForNegativeContent() {
        val content = Rect(-240f, -80f, 500f, 700f)
        val workspace =
            builderCanvasWorkspaceBounds(
                contentBounds = content,
                minimumSize = Size(2_400f, 1_800f),
                padding = 36f,
            )
        val viewportSize = Size(1_000f, 600f)
        val viewport = CanvasViewportState()
        viewport.fit(content, viewportSize, padding = 40f)
        val horizontal =
            canvasAxisScrollState(
                contentStart = workspace.left,
                contentEnd = workspace.right,
                viewportSize = viewportSize.width,
                zoom = viewport.zoom,
                pan = viewport.pan.x,
                padding = viewportSize.width / 2f,
            )
        val vertical =
            canvasAxisScrollState(
                contentStart = workspace.top,
                contentEnd = workspace.bottom,
                viewportSize = viewportSize.height,
                zoom = viewport.zoom,
                pan = viewport.pan.y,
                padding = viewportSize.height / 2f,
            )

        val constrained = canvasConstrainedPan(viewport.pan, horizontal, vertical)
        assertEquals(viewport.pan.x, constrained.x, 0.001f)
        assertEquals(viewport.pan.y, constrained.y, 0.001f)
        assertTrue(content.left * viewport.zoom + constrained.x >= 40f - 0.001f)
        assertTrue(content.top * viewport.zoom + constrained.y >= 40f - 0.001f)
        assertTrue(content.right * viewport.zoom + constrained.x <= 960f + 0.001f)
        assertTrue(content.bottom * viewport.zoom + constrained.y <= 560f + 0.001f)
    }

    @Test
    fun downArrowRestoresMaximizedResultsPaneToMinimumHeight() {
        val state = toggleResultsPane(ResultsPaneMode.Maximized, height = 240f)

        assertEquals(ResultsPaneMode.Normal, state.mode)
        assertEquals(128f, state.height)
    }

    @Test
    fun upArrowMaximizesResultsPaneWithoutChangingItsResizeHeight() {
        val state = toggleResultsPane(ResultsPaneMode.Normal, height = 320f)

        assertEquals(ResultsPaneMode.Maximized, state.mode)
        assertEquals(320f, state.height)
    }

    @Test
    fun groupingOrderLabelsPreservePriorityAndResolveTableNames() {
        val labels =
            groupingOrderLabels(
                groups =
                    listOf(
                        GroupSpec("t1", "region"),
                        GroupSpec("t0", "status"),
                        GroupSpec("missing", "category"),
                    ),
                tableNamesByAlias = mapOf("t0" to "orders", "t1" to "customers"),
            )

        assertEquals(listOf("customers.region", "orders.status", "missing.category"), labels)
    }

    @Test
    fun sortOrderLabelsPreservePriorityDirectionAndResolveTableNames() {
        val labels =
            sortOrderLabels(
                sorts =
                    listOf(
                        SortSpec("t0", "status", SortDirection.Asc),
                        SortSpec("missing", "created_at", SortDirection.Desc),
                    ),
                tableNamesByAlias = mapOf("t0" to "orders"),
            )

        assertEquals(listOf("orders.status ascending", "missing.created_at descending"), labels)
    }

    @Test
    fun joinLabelResolvesKnownTableNamesAndKeepsUnknownAliases() {
        assertEquals(
            "join: orders.customer_id = customers.id",
            joinLabel(
                JoinSpec("t0", "customer_id", "t1", "id"),
                mapOf("t0" to "orders", "t1" to "customers"),
            ),
        )
        assertEquals(
            "join: orders.customer_id = missing.id",
            joinLabel(JoinSpec("t0", "customer_id", "missing", "id"), mapOf("t0" to "orders")),
        )
    }

    @Test
    fun canvasPointForViewportPositionAccountsForPanZoomAndInset() {
        val point =
            canvasPointForViewportPosition(
                position = Offset(220f, 180f),
                zoom = 2f,
                pan = Offset(20f, 40f),
                contentTopInset = 60f,
            )

        assertEquals(100f, point.x)
        assertEquals(40f, point.y)
    }

    @Test
    fun filterPanelMaxHeightLeavesCanvasRoomThenCaps() {
        assertEquals(QueryControlsMaxHeight, builderFilterPanelMaxHeight(1000.dp))
        assertEquals(QueryControlsMaxHeight, builderFilterPanelMaxHeight(520.dp))
        assertEquals(192.dp, builderFilterPanelMaxHeight(400.dp))
        assertEquals(BuilderFilterPanelMinHeight, builderFilterPanelMaxHeight(200.dp))
        assertEquals(BuilderFilterPanelMinHeight, builderFilterPanelMaxHeight(0.dp))
        assertEquals(64.dp, builderFilterPanelMinHeight(359.dp))
        assertEquals(BuilderFilterPanelMinHeight, builderFilterPanelMinHeight(360.dp))
        assertEquals(288f, builderCanvasReservePx(hasFilters = true))
        assertEquals(180f, builderCanvasReservePx(hasFilters = false))
    }

    @Test
    fun queryOrderMoveTargetsRespectCurrentListBounds() {
        assertEquals(2, queryOrderMoveTarget(index = 1, offset = 1, lastIndex = 2))
        assertNull(queryOrderMoveTarget(index = 1, offset = 1, lastIndex = 1))
        assertEquals(1, queryOrderMoveTarget(index = 2, offset = -1, lastIndex = 2))
        assertNull(queryOrderMoveTarget(index = 0, offset = -1, lastIndex = 2))
    }

    @Test
    fun riskGateIndicatorNamesEveryEffectiveSetting() {
        assertEquals(
            "Risk gate: Cautious · blocks Elevated concern and above",
            riskGateIndicatorText(QueryRiskGate.Cautious),
        )
        assertEquals(
            "Risk gate: Standard · blocks High concern and above",
            riskGateIndicatorText(QueryRiskGate.Standard),
        )
        assertEquals(
            "Risk gate: Flexible · blocks Very high concern and above",
            riskGateIndicatorText(QueryRiskGate.Flexible),
        )
        assertEquals("Risk gate: Off", riskGateIndicatorText(QueryRiskGate.Disabled))
    }

    @Test
    fun queryRiskIndicatorKeepsSeveritySeparateFromGateDecision() {
        val assessment =
            QueryRiskAssessment(
                2,
                "f",
                6,
                QueryRiskSeverity.High,
                emptyMap(),
                emptyList(),
                emptyList(),
            )
        val blocked =
            QueryRiskDecision(
                "f",
                RiskGateState.Blocked,
                QueryRiskGate.Standard,
                QueryRiskSeverity.High,
                emptyList(),
            )
        val allowed =
            blocked.copy(
                state = RiskGateState.Allowed,
                effectiveGate = QueryRiskGate.Flexible,
                blockingBand = QueryRiskSeverity.VeryHigh,
            )

        val blockedEvaluation =
            QueryRiskEvaluation(
                assessment,
                assessment,
                QueryPlanStatus.Available,
                decision = blocked,
            )
        val allowedEvaluation = blockedEvaluation.copy(decision = allowed)

        assertEquals(
            "Query risk: High concern · Run blocked",
            queryRiskIndicatorText(assessment, blockedEvaluation, false, QueryRiskGate.Standard),
        )
        assertEquals(
            "Query risk: High concern · plan refined · Run enabled",
            queryRiskIndicatorText(assessment, allowedEvaluation, false, QueryRiskGate.Flexible),
        )
        assertEquals(
            "Assessing query risk · Run unavailable",
            queryRiskIndicatorText(assessment, null, true, QueryRiskGate.Standard),
        )
        assertEquals(
            "Running query · Run unavailable",
            queryRiskIndicatorText(assessment, null, true, QueryRiskGate.Disabled),
        )
        assertEquals(
            "Preliminary query risk: High concern · gate applies on run",
            queryRiskIndicatorText(assessment, null, false, QueryRiskGate.Standard),
        )
        assertEquals(
            "Query risk: Not required · Run enabled",
            queryRiskIndicatorText(null, null, false, QueryRiskGate.Disabled),
        )
        assertEquals(
            "Running query · Run unavailable",
            queryRiskIndicatorText(null, null, true, QueryRiskGate.Disabled),
        )
    }

    @Test
    fun queryRiskIndicatorReflectsTheEffectiveRunAvailability() {
        // BuilderScreen feeds the same predicate to the Run button and this copy, so a busy SQL
        // editor (sqlBusy=true → runAvailable=false) must flip the copy to "Run unavailable"
        // even when the risk state alone would allow running.
        assertEquals(
            "Query risk: Not required · Run unavailable",
            queryRiskIndicatorText(
                null,
                null,
                false,
                QueryRiskGate.Disabled,
                null,
                runAvailable = false,
            ),
        )
        assertEquals(
            "Query risk: Ready to assess · Run unavailable",
            queryRiskIndicatorText(
                null,
                null,
                false,
                QueryRiskGate.Standard,
                null,
                runAvailable = false,
            ),
        )
    }

    @Test
    fun queryRiskIndicatorKeepsValidationSeparateFromAssessmentPending() {
        assertEquals(
            "Query validation: Choose at least one table",
            queryRiskIndicatorText(
                null,
                null,
                false,
                QueryRiskGate.Standard,
                BuilderValidationNotice("Choose at least one table"),
            ),
        )
        assertEquals(
            "Enter filter value to run",
            queryRiskIndicatorText(
                null,
                null,
                false,
                QueryRiskGate.Standard,
                BuilderValidationNotice("Enter filter value to run", includePrefix = false),
            ),
        )
    }

    @Test
    fun queryRiskIndicatorAndDialogReportUnavailablePlanConfirmation() {
        val assessment =
            QueryRiskAssessment(
                2,
                "f",
                2,
                QueryRiskSeverity.Minimal,
                emptyMap(),
                emptyList(),
                emptyList(),
            )
        val requirement =
            QueryConfirmationRequirement(
                confirmation =
                    QueryExecutionConfirmation(
                        connectionId = "c1",
                        connectionFingerprint = "connection",
                        queryFingerprint = "f",
                        conditions =
                            setOf(
                                QueryConfirmationCondition(
                                    QueryConfirmationReasonCode.PlanUnavailable,
                                    "PermissionDenied",
                                ),
                            ),
                    ),
                reasons =
                    listOf(
                        RiskDecisionReason("plan_unavailable", "The query plan is unavailable."),
                    ),
            )
        val evaluation =
            QueryRiskEvaluation(
                assessment,
                assessment,
                QueryPlanStatus.Unavailable,
                decision =
                    QueryRiskDecision(
                        "f",
                        RiskGateState.ConfirmationRequired,
                        QueryRiskGate.Standard,
                        QueryRiskSeverity.High,
                        requirement.reasons,
                    ),
                confirmationRequirement = requirement,
            )

        assertEquals(
            "Query plan safeguard: Confirmation required · Run unavailable",
            queryRiskIndicatorText(assessment, evaluation, false, QueryRiskGate.Standard),
        )
        assertEquals("Query plan unavailable", queryConfirmationDialogCopy(requirement).title)
        assertEquals(
            "The query plan is unavailable.",
            queryConfirmationDialogCopy(requirement).message,
        )
        assertEquals(
            "Plan unavailable; explicit confirmation is required.",
            planSafeguardBannerText(evaluation),
        )

        val accepted =
            evaluation.copy(
                decision =
                    evaluation.decision.copy(state = RiskGateState.Allowed, reasons = emptyList()),
                confirmationAccepted = true,
            )
        assertEquals(
            "Query risk: Minimal concern · plan safeguard confirmed · Run enabled",
            queryRiskIndicatorText(assessment, accepted, false, QueryRiskGate.Standard),
        )
        assertEquals(
            "Plan unavailable; execution was explicitly confirmed.",
            planSafeguardBannerText(accepted),
        )

        val disabled =
            evaluation.copy(
                staticAssessment = null,
                finalAssessment = null,
                decision =
                    evaluation.decision.copy(
                        effectiveGate = QueryRiskGate.Disabled,
                        blockingBand = null,
                    ),
            )
        assertEquals(
            "Query plan safeguard: Confirmation required · Run unavailable",
            queryRiskIndicatorText(null, disabled, false, QueryRiskGate.Disabled),
        )
        assertEquals(
            "Query risk: Not required · plan safeguard confirmed · Run enabled",
            queryRiskIndicatorText(
                null,
                disabled.copy(
                    decision =
                        disabled.decision.copy(
                            state = RiskGateState.Allowed,
                            reasons = emptyList(),
                        ),
                    confirmationAccepted = true,
                ),
                false,
                QueryRiskGate.Disabled,
            ),
        )
    }

    @Test
    fun canvasContentTopInsetLeavesRoomForTablesWhenTheToolbarGrows() {
        assertEquals(232f, cappedCanvasContentTopInset(232f, 400f))
        assertEquals(240f, cappedCanvasContentTopInset(300f, 400f))
        assertEquals(232f, cappedCanvasContentTopInset(232f, 0f))
        assertEquals(100f, cappedCanvasContentTopInset(100f, 800f))
        assertEquals(0f, cappedCanvasContentTopInset(500f, 100f))
    }

    @Test
    fun arrivingResultsExpandACollapsedPaneWithoutShrinkingATallerOne() {
        assertEquals(
            minOf(320f, (600f - BuilderResultsArriveReservePx).coerceAtLeast(ResultsPaneMinHeight)),
            resultsPaneHeightWhenResultsArrive(240f, 600f),
        )
        assertEquals(400f, resultsPaneHeightWhenResultsArrive(400f, 600f))
        assertEquals(128f, resultsPaneHeightWhenResultsArrive(240f, 128f))
    }

    @Test
    fun incompleteFiltersHideABlockingPreliminaryRisk() {
        val high =
            QueryRiskAssessment(
                2,
                "f",
                6,
                QueryRiskSeverity.High,
                emptyMap(),
                emptyList(),
                emptyList(),
            )
        val low = high.copy(severity = QueryRiskSeverity.Minimal)
        assertNull(displayedPreliminaryAssessment(high, true, QueryRiskGate.Standard))
        assertEquals(high, displayedPreliminaryAssessment(high, false, QueryRiskGate.Standard))
        assertEquals(low, displayedPreliminaryAssessment(low, true, QueryRiskGate.Standard))
    }

    @Test
    fun formatBuilderValidationErrorHidesEmptyFilterAliasLeakAndRewritesAliasesSafely() {
        val tables = listOf(TableRef("public", "scan_events", "t0"))
        assertEquals(
            BuilderValidationNotice("Enter filter value to run", includePrefix = false),
            formatBuilderValidationError(
                "'' is not a valid decimal for 't0.amount'",
                tables,
                incompleteFilters = true,
            ),
        )
        assertEquals(
            BuilderValidationNotice("'abc' is not a valid decimal for 'scan_events.amount'"),
            formatBuilderValidationError(
                "'abc' is not a valid decimal for 't0.amount'",
                tables,
                incompleteFilters = false,
            ),
        )

        // Single-pass rewrite avoids cascading t0 -> t1 -> orders and handles '$' in table names.
        val collidingTables =
            listOf(
                TableRef("public", "t1", "t0"),
                TableRef("public", "orders", "t1"),
            )
        assertEquals(
            BuilderValidationNotice("'abc' is not a valid decimal for 't1.amount'"),
            formatBuilderValidationError(
                "'abc' is not a valid decimal for 't0.amount'",
                collidingTables,
                incompleteFilters = false,
            ),
        )

        val dollarTables = listOf(TableRef("public", "price\$usd", "t0"))
        assertEquals(
            BuilderValidationNotice("'abc' is not a valid decimal for 'price\$usd.amount'"),
            formatBuilderValidationError(
                "'abc' is not a valid decimal for 't0.amount'",
                dollarTables,
                incompleteFilters = false,
            ),
        )
    }

    @Test
    fun applyInListInputSplitsCommasForNumericButPreservesForText() {
        val numeric = listOf(FilterLiteral(LiteralKind.Decimal, ""))
        val split = applyInListInput(numeric, 0, "0.01, 0.02, 0.03", splitOnComma = true)
        assertEquals(listOf("0.01", "0.02", "0.03"), split.map { it.text })

        val trailingComma = applyInListInput(numeric, 0, "0.01,", splitOnComma = true)
        assertEquals(listOf("0.01", ""), trailingComma.map { it.text })

        val bareComma = applyInListInput(numeric, 0, ",", splitOnComma = true)
        assertEquals(listOf(""), bareComma.map { it.text })

        val capped = applyInListInput(numeric, 0, "0.01,", splitOnComma = true, maxSize = 1)
        assertEquals(listOf("0.01"), capped.map { it.text })

        val text = listOf(FilterLiteral(LiteralKind.Text, ""))
        val kept = applyInListInput(text, 0, "a, b", splitOnComma = false)
        assertEquals(listOf("a, b"), kept.map { it.text })
    }

    @Test
    fun applyInListEditForwardsFastBurstKeystrokesBeforeFocusTransfers() {
        var literals = listOf(FilterLiteral(LiteralKind.Int, ""))
        var pending: PendingInListSplit? = null
        var fieldTextAt0 = ""

        fun typeCharAtIndex0(ch: Char) {
            val result =
                applyInListEdit(
                    literals = literals,
                    index = 0,
                    text = fieldTextAt0 + ch,
                    splitOnComma = true,
                    pendingSplit = pending,
                )
            literals = result.literals
            pending = result.pendingSplit
            fieldTextAt0 = result.literals[0].text
        }

        // Simulate "1,2,3,4" typed into chip 0 before LaunchedEffect moves focus.
        typeCharAtIndex0('1')
        typeCharAtIndex0(',')
        assertEquals(listOf("1", ""), literals.map { it.text })
        assertEquals(PendingInListSplit(0, "1", 1), pending)

        typeCharAtIndex0('2')
        typeCharAtIndex0(',')
        assertEquals(listOf("1", "2", ""), literals.map { it.text })
        assertEquals(PendingInListSplit(0, "1", 2), pending)

        typeCharAtIndex0('3')
        typeCharAtIndex0(',')
        assertEquals(listOf("1", "2", "3", ""), literals.map { it.text })
        assertEquals(PendingInListSplit(0, "1", 3), pending)

        typeCharAtIndex0('4')
        assertEquals(listOf("1", "2", "3", "4"), literals.map { it.text })
        assertEquals(3, pending?.targetIndex)

        // Prefix insertion (e.g. cursor reset to 0) is also forwarded cleanly.
        val prefixLiterals = listOf(FilterLiteral(LiteralKind.Int, "2"))
        val split =
            applyInListEdit(prefixLiterals, 0, "2,", splitOnComma = true, pendingSplit = null)
        val afterPrefix =
            applyInListEdit(
                split.literals,
                0,
                "32",
                splitOnComma = true,
                pendingSplit = split.pendingSplit,
            )
        assertEquals(listOf("2", "3"), afterPrefix.literals.map { it.text })

        // Backspace on source clears pendingSplit instead of forwarding.
        val backspace =
            applyInListEdit(
                literals,
                0,
                "",
                splitOnComma = true,
                pendingSplit = pending,
            )
        assertEquals(listOf("", "2", "3", "4"), backspace.literals.map { it.text })
        assertEquals(null, backspace.pendingSplit)

        // Text IN never sets pendingSplit, and capped numeric IN does not set pendingSplit.
        val textRes =
            applyInListEdit(
                listOf(FilterLiteral(LiteralKind.Text, "")),
                0,
                "a, b",
                splitOnComma = false,
                pendingSplit = null,
            )
        assertEquals(listOf("a, b"), textRes.literals.map { it.text })
        assertEquals(null, textRes.pendingSplit)

        val capped =
            applyInListEdit(
                listOf(FilterLiteral(LiteralKind.Int, "")),
                0,
                "1,",
                splitOnComma = true,
                pendingSplit = null,
                maxSize = 1,
            )
        assertEquals(listOf("1"), capped.literals.map { it.text })
        assertEquals(null, capped.pendingSplit)
    }

    @Test
    fun applyInListInputTrimsEdgeWhitespaceWithoutEatingDateTimeInternalSpaces() {
        val intList =
            listOf(FilterLiteral(LiteralKind.Int, "1"), FilterLiteral(LiteralKind.Int, ""))
        assertEquals(
            listOf("1", "3"),
            applyInListInput(intList, 1, " 3", splitOnComma = true).map { it.text },
        )
        assertEquals(
            listOf("1", "3"),
            applyInListInput(intList, 1, " 3 ", splitOnComma = true).map { it.text },
        )
        assertEquals(
            listOf("1", ""),
            applyInListInput(intList, 1, " ", splitOnComma = true).map { it.text },
        )
        assertEquals(
            listOf("1", "1 2"),
            applyInListInput(intList, 1, "1 2", splitOnComma = true).map { it.text },
        )

        val dateTimeList =
            listOf(
                FilterLiteral(LiteralKind.DateTime, "2025-07-03 09:12:00"),
                FilterLiteral(LiteralKind.DateTime, ""),
            )
        assertEquals(
            listOf("2025-07-03 09:12:00", "2025-07-04"),
            applyInListInput(dateTimeList, 1, " 2025-07-04", splitOnComma = true).map { it.text },
        )
        assertEquals(
            listOf("2025-07-03 09:12:00", "2025-07-03 "),
            applyInListInput(dateTimeList, 1, "2025-07-03 ", splitOnComma = true).map { it.text },
        )

        val textList = listOf(FilterLiteral(LiteralKind.Text, ""))
        assertEquals(
            listOf(" foo "),
            applyInListInput(textList, 0, " foo ", splitOnComma = false).map { it.text },
        )
    }

    @Test
    fun applyInListEditTrimsSpacesAfterCommasAcrossBothTypingPaths() {
        // Focus-transferred typing: "1, 2, 3" typed into whichever chip is focused last.
        var focusTransferred = listOf(FilterLiteral(LiteralKind.Int, ""))
        focusTransferred =
            applyInListEdit(focusTransferred, 0, "1,", splitOnComma = true, pendingSplit = null)
                .literals
        focusTransferred =
            applyInListEdit(focusTransferred, 1, " ", splitOnComma = true, pendingSplit = null)
                .literals
        focusTransferred =
            applyInListEdit(focusTransferred, 1, "2,", splitOnComma = true, pendingSplit = null)
                .literals
        focusTransferred =
            applyInListEdit(focusTransferred, 2, " ", splitOnComma = true, pendingSplit = null)
                .literals
        focusTransferred =
            applyInListEdit(focusTransferred, 2, "3", splitOnComma = true, pendingSplit = null)
                .literals
        assertEquals(listOf("1", "2", "3"), focusTransferred.map { it.text })

        // Fast-burst typing forwarded from chip 0 via PendingInListSplit.
        var literals = listOf(FilterLiteral(LiteralKind.Int, ""))
        var pending: PendingInListSplit? = null
        var fieldTextAt0 = ""
        for (ch in "1, 2, 3") {
            val result =
                applyInListEdit(
                    literals = literals,
                    index = 0,
                    text = fieldTextAt0 + ch,
                    splitOnComma = true,
                    pendingSplit = pending,
                )
            literals = result.literals
            pending = result.pendingSplit
            fieldTextAt0 = result.literals[0].text
        }
        assertEquals(listOf("1", "2", "3"), literals.map { it.text })

        // Fast-burst DateTime IN typing preserves date/time space and strips post-comma space.
        var dtLiterals = listOf(FilterLiteral(LiteralKind.DateTime, ""))
        var dtPending: PendingInListSplit? = null
        var dtFieldTextAt0 = ""
        for (ch in "2025-07-03 09:12:00, 2025-07-04 10:00:00") {
            val result =
                applyInListEdit(
                    literals = dtLiterals,
                    index = 0,
                    text = dtFieldTextAt0 + ch,
                    splitOnComma = true,
                    pendingSplit = dtPending,
                )
            dtLiterals = result.literals
            dtPending = result.pendingSplit
            dtFieldTextAt0 = result.literals[0].text
        }
        assertEquals(
            listOf("2025-07-03 09:12:00", "2025-07-04 10:00:00"),
            dtLiterals.map { it.text },
        )
    }

    @Test
    fun resolveAcceptedTextFieldValuePreservesCursorWhenTrimmingWhitespace() {
        val unchanged = TextFieldValue("123", TextRange(1))
        assertEquals(unchanged, resolveAcceptedTextFieldValue(unchanged, "123"))

        assertEquals(
            TextFieldValue("123", TextRange(0)),
            resolveAcceptedTextFieldValue(TextFieldValue(" 123", TextRange(1)), "123"),
        )
        assertEquals(
            TextFieldValue("123", TextRange(3)),
            resolveAcceptedTextFieldValue(TextFieldValue("123 ", TextRange(4)), "123"),
        )
        assertEquals(
            TextFieldValue("45 123", TextRange(3)),
            resolveAcceptedTextFieldValue(TextFieldValue(" 45 123", TextRange(4)), "45 123"),
        )
        assertEquals(
            TextFieldValue("1", TextRange(1)),
            resolveAcceptedTextFieldValue(TextFieldValue("1,", TextRange(2)), "1"),
        )
    }

    @Test
    fun applyInListEditReusesOrConsumesImmediatelyFollowingBlankChip() {
        val withTrailingBlank =
            listOf(FilterLiteral(LiteralKind.Int, "5"), FilterLiteral(LiteralKind.Int, ""))

        // Trailing comma reuses the adjacent blank chip and sets pendingSplit to it.
        val firstComma =
            applyInListEdit(
                withTrailingBlank,
                0,
                "5,",
                splitOnComma = true,
                pendingSplit = null,
            )
        assertEquals(listOf("5", ""), firstComma.literals.map { it.text })
        assertEquals(PendingInListSplit(0, "5", 1), firstComma.pendingSplit)

        // Focus-transferred typing of ",6,7" into chip 0 leaves no trailing blank chip.
        var transferred =
            applyInListEdit(
                withTrailingBlank,
                0,
                "5,",
                splitOnComma = true,
                pendingSplit = null,
            )
        transferred =
            applyInListEdit(
                transferred.literals,
                1,
                "6,",
                splitOnComma = true,
                pendingSplit = null,
            )
        transferred =
            applyInListEdit(
                transferred.literals,
                2,
                "7",
                splitOnComma = true,
                pendingSplit = null,
            )
        assertEquals(listOf("5", "6", "7"), transferred.literals.map { it.text })

        // Fast-burst forwarding of ",6,7" from chip 0 also leaves no trailing blank chip.
        var burstLiterals = withTrailingBlank
        var burstPending: PendingInListSplit? = null
        var fieldTextAt0 = "5"
        for (ch in ",6,7") {
            val result =
                applyInListEdit(
                    literals = burstLiterals,
                    index = 0,
                    text = fieldTextAt0 + ch,
                    splitOnComma = true,
                    pendingSplit = burstPending,
                )
            burstLiterals = result.literals
            burstPending = result.pendingSplit
            fieldTextAt0 = result.literals[0].text
        }
        assertEquals(listOf("5", "6", "7"), burstLiterals.map { it.text })

        // Pasting "5,6,7" into chip 0 consumes the immediately-following blank chip.
        val pasted =
            applyInListInput(
                withTrailingBlank,
                0,
                "5,6,7",
                splitOnComma = true,
            )
        assertEquals(listOf("5", "6", "7"), pasted.map { it.text })

        // When the next chip is non-blank, a trailing comma still inserts a blank chip before it.
        val withNonBlankNext =
            listOf(FilterLiteral(LiteralKind.Int, "5"), FilterLiteral(LiteralKind.Int, "8"))
        val insertedBefore =
            applyInListEdit(
                withNonBlankNext,
                0,
                "5,",
                splitOnComma = true,
                pendingSplit = null,
            )
        assertEquals(listOf("5", "", "8"), insertedBefore.literals.map { it.text })
        assertEquals(PendingInListSplit(0, "5", 1), insertedBefore.pendingSplit)

        // Respect maxSize when reusing a blank chip.
        val capped =
            applyInListEdit(
                withTrailingBlank,
                0,
                "5,6,",
                splitOnComma = true,
                pendingSplit = null,
                maxSize = 2,
            )
        assertEquals(listOf("5", "6"), capped.literals.map { it.text })
        assertEquals(null, capped.pendingSplit)
    }
}

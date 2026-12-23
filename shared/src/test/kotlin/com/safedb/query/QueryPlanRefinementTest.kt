package com.safedb.query

import com.safedb.model.ColumnInfo
import com.safedb.model.ColumnSel
import com.safedb.model.EvidenceConfidence
import com.safedb.model.FilterGroup
import com.safedb.model.IndexCapabilities
import com.safedb.model.IndexInfo
import com.safedb.model.IndexKey
import com.safedb.model.JoinSpec
import com.safedb.model.MetadataCoverage
import com.safedb.model.NormalizedQueryPlan
import com.safedb.model.PlanAccessMethod
import com.safedb.model.PlanBlockingOperation
import com.safedb.model.PlanJoinEvidence
import com.safedb.model.PlanOperationKind
import com.safedb.model.PlanRelationAccess
import com.safedb.model.QueryRiskGate
import com.safedb.model.QuerySpec
import com.safedb.model.Schema
import com.safedb.model.TableInfo
import com.safedb.model.TableRef
import com.safedb.model.TableSizeClass
import com.safedb.model.TableSizeEstimate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QueryPlanRefinementTest {
    @Test
    fun boundedLookupAndLowRangeRemoveGeneralAccessRisk() {
        for (method in listOf(PlanAccessMethod.BoundedLookup, PlanAccessMethod.BoundedRange)) {
            val refined = refineAccess(method, 12)
            assertFalse(refined.signals.any { it.target == RiskTarget.Access("t0") })
        }
    }

    @Test
    fun materialRangeReplacesGeneralAccessRiskWithOnePoint() {
        val refined = refineAccess(PlanAccessMethod.BoundedRange, 25_000)

        val signal = refined.signals.single { it.target == RiskTarget.Access("t0") }
        assertEquals(1, signal.points)
        assertEquals(SignalBasis.PlanEvidence, signal.basis)
    }

    @Test
    fun lowScanRemovesGenericRiskWhileMaterialAndCorroboratedHighScansStrengthenIt() {
        assertTrue(refineAccess(PlanAccessMethod.TableScan, 20).signals.isEmpty())
        assertEquals(4, refineAccess(PlanAccessMethod.TableScan, 25_000).signals.single().points)

        val high =
            refineAccess(
                PlanAccessMethod.TableScan,
                150_000,
                TableSizeClass.Large,
                EvidenceConfidence.Medium,
            )
        assertEquals(4, high.signals.single().points)
        assertEquals(QueryRiskSeverity.Elevated, high.severity)
    }

    @Test
    fun corroboratedHighRowPlanScanFollowsSeverityBands() {
        val refined =
            refineAccess(
                PlanAccessMethod.TableScan,
                100_000,
                TableSizeClass.Large,
                EvidenceConfidence.High,
            )

        assertEquals(QueryRiskSeverity.Elevated, refined.severity)
    }

    @Test
    fun fullIndexScanBandsLikeATableScanButNeverBlocksOutright() {
        assertTrue(refineAccess(PlanAccessMethod.FullIndexScan, 20).signals.isEmpty())

        val material = refineAccess(PlanAccessMethod.FullIndexScan, 25_000)
        assertEquals(RiskSignalCode.PlanConfirmedLargeScan, material.signals.single().code)
        assertEquals(4, material.signals.single().points)

        val high =
            refineAccess(
                PlanAccessMethod.FullIndexScan,
                2_000_000,
                TableSizeClass.Large,
                EvidenceConfidence.High,
            )
        assertEquals(4, high.signals.single().points)
        assertEquals(QueryRiskSeverity.Elevated, high.severity)
    }

    @Test
    fun indexOnlyScanResolvesUniqueOwningTableAndLeavesSelfJoinAmbiguous() {
        val resolved =
            refineRiskWithPlan(
                buildAssessment("f", listOf(genericAccessSignal()), emptyList()),
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            PlanRelationAccess(
                                schema = "public",
                                table = "orders_id",
                                alias = "orders_id",
                                method = PlanAccessMethod.FullIndexScan,
                                estimatedRows = 12,
                            ),
                        ),
                ),
                oneTableSpec(),
                Schema(listOf(table("orders", TableSizeClass.Unknown))),
            )
        assertTrue(resolved.signals.isEmpty())

        val ambiguous =
            refineRiskWithPlan(
                buildAssessment("f", listOf(genericAccessSignal()), emptyList()),
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            PlanRelationAccess(
                                schema = "public",
                                table = "orders_id",
                                alias = "orders_id",
                                method = PlanAccessMethod.FullIndexScan,
                                estimatedRows = 12,
                            ),
                        ),
                ),
                twoTableSpec("orders", "orders"),
                Schema(listOf(table("orders", TableSizeClass.Unknown))),
            )
        assertEquals(
            listOf(RiskSignalCode.NoKnownCompatibleAccessPath),
            ambiguous.signals.map(RiskSignal::code),
        )
        assertTrue(ambiguous.uncertainties.any { it.code == "plan_relation_unmapped" })
    }

    @Test
    fun fullIndexScanWithoutRowsAddsUncertaintyAndKeepsStaticSignal() {
        val refined =
            refineRiskWithPlan(
                buildAssessment("f", listOf(genericAccessSignal()), emptyList()),
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            PlanRelationAccess(
                                table = "orders",
                                alias = "t0",
                                method = PlanAccessMethod.FullIndexScan,
                            ),
                        ),
                ),
                oneTableSpec(),
                Schema(listOf(table("orders"))),
            )

        assertEquals(
            listOf(RiskSignalCode.NoKnownCompatibleAccessPath),
            refined.signals.map(RiskSignal::code),
        )
        assertTrue(refined.uncertainties.any { it.code == "plan_access_rows_unknown" })
    }

    @Test
    fun highRowScanOnUnknownSizeTableFollowsSeverityBands() {
        val million = refineAccess(PlanAccessMethod.TableScan, 2_000_000, TableSizeClass.Unknown)
        assertEquals(4, million.signals.single().points)
        assertEquals(QueryRiskSeverity.Elevated, million.severity)

        val moderate = refineAccess(PlanAccessMethod.TableScan, 150_000, TableSizeClass.Unknown)
        assertEquals(4, moderate.signals.single().points)
        assertEquals(QueryRiskSeverity.Elevated, moderate.severity)
    }

    @Test
    fun partitionChildRelationsCollapseOntoTheParentAliasWithSummedRows() {
        fun child(name: String, alias: String, rows: Long) =
            PlanRelationAccess(
                table = name,
                alias = alias,
                method = PlanAccessMethod.TableScan,
                estimatedRows = rows,
            )
        val refined =
            refineRiskWithPlan(
                buildAssessment("f", listOf(genericAccessSignal()), emptyList()),
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            child("orders_2024_01", "t0_1", 80_000),
                            child("orders_2024_02", "t0_2", 80_000),
                        ),
                ),
                oneTableSpec(),
                Schema(listOf(table("orders", TableSizeClass.Large, EvidenceConfidence.High))),
            )

        // 80k per child is Material alone; the 160k sum bands High and scores as Elevated.
        val signal = refined.signals.single()
        assertEquals(RiskSignalCode.PlanConfirmedLargeScan, signal.code)
        assertEquals(QueryRiskSeverity.Elevated, refined.severity)
        assertTrue(refined.uncertainties.none { it.code == "plan_relation_unmapped" })
    }

    @Test
    fun partitionChildAliasesMapJoinAndOperationEvidenceOntoTheParentAlias() {
        val joinTarget = RiskTarget.Join(setOf("t0", "t1"))
        val sortTarget = RiskTarget.Operation(PlanOperationKind.Sort, setOf("t0"))
        val base =
            buildAssessment(
                "f",
                listOf(
                    RiskSignal(
                        RiskSignalCode.JoinExpansionPossible,
                        RiskCategory.Joins,
                        RiskSubject(operation = "join"),
                        1,
                        SignalBasis.StaticSchema,
                        EvidenceConfidence.High,
                        joinTarget,
                    ),
                    RiskSignal(
                        RiskSignalCode.LimitCannotBoundWork,
                        RiskCategory.Operations,
                        RiskSubject(operation = "sort"),
                        3,
                        SignalBasis.StaticSchema,
                        EvidenceConfidence.Medium,
                        sortTarget,
                    ),
                ),
                emptyList(),
            )
        fun child(name: String, alias: String) =
            PlanRelationAccess(
                table = name,
                alias = alias,
                method = PlanAccessMethod.TableScan,
                estimatedRows = 100,
            )
        val refined =
            refineRiskWithPlan(
                base,
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            child("orders_2024_01", "t0_1"),
                            child("orders_2024_02", "t0_2"),
                            PlanRelationAccess(
                                table = "items",
                                alias = "t1",
                                method = PlanAccessMethod.BoundedLookup,
                                estimatedRows = 1,
                            ),
                        ),
                    joins = listOf(PlanJoinEvidence(setOf("t0_1", "t0_2", "t1"), 50)),
                    blockingOperations =
                        listOf(
                            PlanBlockingOperation(
                                PlanOperationKind.Sort,
                                setOf("t0_1", "t0_2"),
                                50,
                            ),
                        ),
                ),
                twoTableSpec(),
                Schema(listOf(table("orders"), table("items"))),
            )

        // Low-band join evidence clears the static expansion signal; the sort downgrades to a
        // bounded operation instead of surfacing an unmapped-alias uncertainty.
        assertFalse(refined.signals.any { it.code == RiskSignalCode.JoinExpansionPossible })
        val sort = refined.signals.single { it.target == sortTarget }
        assertEquals(RiskSignalCode.BoundedBlockingOperation, sort.code)
        assertTrue(refined.uncertainties.none { it.code.startsWith("plan_join") })
        assertTrue(refined.uncertainties.none { it.code.startsWith("plan_operation") })
    }

    @Test
    fun specAliasEndingInNumericSuffixStillResolvesExactly() {
        val suffixedSpec =
            QuerySpec(
                tables = listOf(TableRef("public", "orders", "t0_1")),
                columns = listOf(ColumnSel("t0_1", "id")),
                filters = FilterGroup.empty(),
                limit = 100,
            )
        val base =
            buildAssessment(
                "f",
                listOf(
                    RiskSignal(
                        RiskSignalCode.NoKnownCompatibleAccessPath,
                        RiskCategory.Access,
                        RiskSubject(tableAlias = "t0_1", table = "orders"),
                        2,
                        SignalBasis.StaticSchema,
                        EvidenceConfidence.Medium,
                        RiskTarget.Access("t0_1"),
                    ),
                ),
                emptyList(),
            )
        val refined =
            refineRiskWithPlan(
                base,
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            PlanRelationAccess(
                                table = "orders",
                                alias = "t0_1",
                                method = PlanAccessMethod.BoundedLookup,
                                estimatedRows = 5,
                            ),
                        ),
                ),
                suffixedSpec,
                Schema(listOf(table("orders"))),
            )

        assertTrue(refined.signals.isEmpty())
        assertTrue(refined.uncertainties.none { it.code == "plan_relation_unmapped" })
    }

    @Test
    fun targetSpecificPlanReplacementLeavesUnrelatedSignalsActive() {
        val refined =
            refineAccess(
                PlanAccessMethod.BoundedLookup,
                1,
                signals =
                    listOf(
                        genericAccessSignal(),
                        RiskSignal(
                            RiskSignalCode.ScanProneTextPredicate,
                            RiskCategory.Access,
                            RiskSubject(tableAlias = "t1"),
                            3,
                            SignalBasis.StaticSchema,
                            EvidenceConfidence.High,
                            RiskTarget.Access("t1", AccessRiskKind.Text),
                        ),
                    ),
            )

        assertEquals(
            listOf(RiskSignalCode.ScanProneTextPredicate),
            refined.signals.map(RiskSignal::code),
        )
    }

    @Test
    fun everySignalSharingOneAccessTargetCollapsesIntoAtMostOneReplacement() {
        val target = RiskTarget.Access("t0")
        val shared =
            listOf(
                genericAccessSignal(),
                RiskSignal(
                    RiskSignalCode.ScanProneNegativePredicate,
                    RiskCategory.Access,
                    RiskSubject(tableAlias = "t0", table = "orders", column = "status"),
                    1,
                    SignalBasis.StaticSchema,
                    EvidenceConfidence.Medium,
                    target,
                ),
            )

        val scanned = refineAccess(PlanAccessMethod.TableScan, 25_000, signals = shared)
        assertEquals(
            listOf(RiskSignalCode.PlanConfirmedLargeScan),
            scanned.signals.map(RiskSignal::code),
        )

        val bounded = refineAccess(PlanAccessMethod.BoundedLookup, 1, signals = shared)
        assertTrue(bounded.signals.isEmpty())
    }

    @Test
    fun specializedTextEvidenceReplacesBroadTextWithOnePoint() {
        val target = RiskTarget.Access("t0", AccessRiskKind.Text)
        val base =
            buildAssessment(
                "f",
                listOf(
                    RiskSignal(
                        RiskSignalCode.ScanProneTextPredicate,
                        RiskCategory.Access,
                        RiskSubject(tableAlias = "t0"),
                        3,
                        SignalBasis.StaticSchema,
                        EvidenceConfidence.High,
                        target,
                    ),
                ),
                emptyList(),
            )
        val refined =
            refineRiskWithPlan(
                base,
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            PlanRelationAccess(
                                table = "orders",
                                alias = "t0",
                                method = PlanAccessMethod.BoundedRange,
                                estimatedRows = 5,
                                specializedTextEvidence = true,
                            ),
                        ),
                ),
                oneTableSpec(),
                Schema(listOf(table("orders"))),
            )

        assertEquals(1, refined.signals.single { it.target == target }.points)
    }

    @Test
    fun unknownAccessAndMissingOperationRowsPreserveStaticSignalsAndAddUncertainty() {
        val operationTarget = RiskTarget.Operation(PlanOperationKind.Sort, setOf("t0"))
        val base =
            buildAssessment(
                "f",
                listOf(
                    genericAccessSignal(),
                    RiskSignal(
                        RiskSignalCode.LimitCannotBoundWork,
                        RiskCategory.Operations,
                        RiskSubject(operation = "sort"),
                        3,
                        SignalBasis.StaticSchema,
                        EvidenceConfidence.Medium,
                        operationTarget,
                    ),
                ),
                emptyList(),
            )
        val refined =
            refineRiskWithPlan(
                base,
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            PlanRelationAccess(
                                table = "orders",
                                alias = "t0",
                                method = PlanAccessMethod.Unknown,
                                estimatedRows = 10,
                            ),
                        ),
                    blockingOperations =
                        listOf(PlanBlockingOperation(PlanOperationKind.Sort, setOf("t0"), null)),
                ),
                oneTableSpec(),
                Schema(listOf(table("orders"))),
            )

        assertEquals(base.signals, refined.signals)
        assertTrue(refined.uncertainties.any { it.code == "plan_access_method_unknown" })
        assertTrue(refined.uncertainties.any { it.code == "plan_operation_rows_unknown" })
    }

    @Test
    fun planRowsRefineBlockingOperationsAndJoinExpansionBySemanticTarget() {
        val operationTarget = RiskTarget.Operation(PlanOperationKind.Sort, setOf("t0", "t1"))
        val joinTarget = RiskTarget.Join(setOf("t0", "t1"))
        val base =
            buildAssessment(
                "f",
                listOf(
                    RiskSignal(
                        RiskSignalCode.LimitCannotBoundWork,
                        RiskCategory.Operations,
                        RiskSubject(operation = "sort"),
                        3,
                        SignalBasis.StaticSchema,
                        EvidenceConfidence.Medium,
                        operationTarget,
                    ),
                    RiskSignal(
                        RiskSignalCode.JoinExpansionPossible,
                        RiskCategory.Joins,
                        RiskSubject(operation = "join"),
                        1,
                        SignalBasis.StaticSchema,
                        EvidenceConfidence.High,
                        joinTarget,
                    ),
                ),
                emptyList(),
            )
        val spec = twoTableSpec()
        val schema = Schema(listOf(table("orders"), table("items")))
        val low =
            refineRiskWithPlan(
                base,
                NormalizedQueryPlan(
                    joins = listOf(PlanJoinEvidence(setOf("t0", "t1"), 50)),
                    blockingOperations =
                        listOf(
                            PlanBlockingOperation(PlanOperationKind.Sort, setOf("t0", "t1"), 50),
                        ),
                ),
                spec,
                schema,
            )
        assertFalse(low.signals.any { it.target == joinTarget })
        assertEquals(1, low.signals.single { it.target == operationTarget }.points)

        val high =
            refineRiskWithPlan(
                base,
                NormalizedQueryPlan(
                    joins = listOf(PlanJoinEvidence(setOf("t0", "t1"), 150_000)),
                    blockingOperations =
                        listOf(
                            PlanBlockingOperation(
                                PlanOperationKind.Sort,
                                setOf("t0", "t1"),
                                25_000,
                            ),
                        ),
                ),
                spec,
                schema,
            )
        assertEquals(3, high.signals.single { it.target == operationTarget }.points)
        assertEquals(
            RiskSignalCode.PlanConfirmedJoinExpansion,
            high.signals.single { it.target == joinTarget }.code,
        )
        // Confirmed expansion must register in the score, not vanish under the category cap.
        assertEquals(6, high.categoryScores.getValue(RiskCategory.Joins))
        assertTrue(high.score > base.score)
        assertEquals(RiskGateState.Allowed, applyRiskGate(high, QueryRiskGate.Flexible).state)
    }

    @Test
    fun largeDrivingTableScanRaisesJoinRiskEvenWhenTheInnerLookupReportsOneRow() {
        val joinTarget = RiskTarget.Join(setOf("t0", "t1"))
        val refined =
            refineRiskWithPlan(
                buildAssessment(
                    "f",
                    listOf(
                        RiskSignal(
                            RiskSignalCode.AdditionalJoinedRelation,
                            RiskCategory.Joins,
                            RiskSubject(operation = "join 1"),
                            1,
                            SignalBasis.StaticSchema,
                            EvidenceConfidence.High,
                        ),
                    ),
                    emptyList(),
                ),
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            PlanRelationAccess(
                                table = "orders",
                                alias = "t0",
                                method = PlanAccessMethod.TableScan,
                                estimatedRows = 1_000_000,
                            ),
                            PlanRelationAccess(
                                table = "items",
                                alias = "t1",
                                method = PlanAccessMethod.BoundedLookup,
                                estimatedRows = 1,
                            ),
                        ),
                    joins = listOf(PlanJoinEvidence(setOf("t0", "t1"), 1)),
                ),
                twoTableSpec(),
                Schema(listOf(table("orders"), table("items"))),
            )

        val join = refined.signals.single { it.target == joinTarget }
        assertEquals(RiskSignalCode.PlanConfirmedJoinExpansion, join.code)
        assertEquals(
            RiskSignalCode.PlanConfirmedLargeScan,
            refined.signals.single { it.target == RiskTarget.Access("t0") }.code,
        )
        assertEquals(QueryRiskSeverity.High, refined.severity)
    }

    @Test
    fun largeRefInnerRaisesJoinRiskEvenWhenTheDrivingTableIsSmall() {
        val joinTarget = RiskTarget.Join(setOf("t0", "t1"))
        val refined =
            refineRiskWithPlan(
                buildAssessment(
                    "f",
                    listOf(
                        RiskSignal(
                            RiskSignalCode.AdditionalJoinedRelation,
                            RiskCategory.Joins,
                            RiskSubject(operation = "join 1"),
                            1,
                            SignalBasis.StaticSchema,
                            EvidenceConfidence.High,
                        ),
                    ),
                    emptyList(),
                ),
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            PlanRelationAccess(
                                table = "customers",
                                alias = "t1",
                                method = PlanAccessMethod.TableScan,
                                estimatedRows = 15,
                            ),
                            PlanRelationAccess(
                                table = "scan_events",
                                alias = "t0",
                                method = PlanAccessMethod.BoundedLookup,
                                estimatedRows = 313_725,
                            ),
                        ),
                    joins = listOf(PlanJoinEvidence(setOf("t0", "t1"), 941_176)),
                ),
                twoTableSpec(left = "scan_events", right = "customers"),
                Schema(listOf(table("scan_events"), table("customers"))),
            )

        assertEquals(
            RiskSignalCode.PlanConfirmedLargeScan,
            refined.signals.single { it.target == RiskTarget.Access("t0") }.code,
        )
        assertEquals(
            RiskSignalCode.PlanConfirmedJoinExpansion,
            refined.signals.single { it.target == joinTarget }.code,
        )
        assertEquals(QueryRiskSeverity.High, refined.severity)
    }

    @Test
    fun highJoinOutputRaisesJoinRiskWhenNeitherSideReportsALargePerAccessEstimate() {
        val joinTarget = RiskTarget.Join(setOf("t0", "t1"))
        val refined =
            refineRiskWithPlan(
                buildAssessment(
                    "f",
                    listOf(
                        RiskSignal(
                            RiskSignalCode.AdditionalJoinedRelation,
                            RiskCategory.Joins,
                            RiskSubject(operation = "join 1"),
                            1,
                            SignalBasis.StaticSchema,
                            EvidenceConfidence.High,
                        ),
                    ),
                    emptyList(),
                ),
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            PlanRelationAccess(
                                table = "customers",
                                alias = "t1",
                                method = PlanAccessMethod.TableScan,
                                estimatedRows = 15,
                            ),
                            PlanRelationAccess(
                                table = "scan_events",
                                alias = "t0",
                                method = PlanAccessMethod.BoundedLookup,
                                estimatedRows = 1,
                            ),
                        ),
                    joins = listOf(PlanJoinEvidence(setOf("t0", "t1"), 941_176)),
                ),
                twoTableSpec(left = "scan_events", right = "customers"),
                Schema(listOf(table("scan_events"), table("customers"))),
            )

        val join = refined.signals.single { it.target == joinTarget }
        assertEquals(RiskSignalCode.PlanConfirmedJoinExpansion, join.code)
        assertEquals(6, join.points)
        assertEquals(6, refined.categoryScores.getValue(RiskCategory.Joins))
        assertEquals(
            0,
            refined.signals.count { it.code == RiskSignalCode.PlanConfirmedLargeScan },
        )
        assertEquals(QueryRiskSeverity.High, refined.severity)
    }

    @Test
    fun smallLimitClearsStaticFkWithoutIndexAndJoinExpansion() {
        val joinTarget = RiskTarget.Join(setOf("t0", "t1"))
        val refined =
            refineRiskWithPlan(
                buildAssessment(
                    "f",
                    listOf(
                        RiskSignal(
                            RiskSignalCode.AdditionalJoinedRelation,
                            RiskCategory.Joins,
                            RiskSubject(operation = "join 1"),
                            1,
                            SignalBasis.StaticSchema,
                            EvidenceConfidence.High,
                        ),
                        RiskSignal(
                            RiskSignalCode.ForeignKeyWithoutSupportingIndex,
                            RiskCategory.Joins,
                            RiskSubject(tableAlias = "t0", table = "scan_events"),
                            2,
                            SignalBasis.StaticSchema,
                            EvidenceConfidence.High,
                            joinTarget,
                        ),
                        RiskSignal(
                            RiskSignalCode.JoinExpansionPossible,
                            RiskCategory.Joins,
                            RiskSubject(operation = "join"),
                            1,
                            SignalBasis.StaticSchema,
                            EvidenceConfidence.High,
                            joinTarget,
                        ),
                    ),
                    emptyList(),
                ),
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            PlanRelationAccess(
                                table = "scan_events",
                                alias = "t0",
                                method = PlanAccessMethod.TableScan,
                                estimatedRows = 1,
                            ),
                            PlanRelationAccess(
                                table = "customers",
                                alias = "t1",
                                method = PlanAccessMethod.BoundedLookup,
                                estimatedRows = 1,
                            ),
                        ),
                    joins = listOf(PlanJoinEvidence(setOf("t0", "t1"), 1)),
                ),
                twoTableSpec(left = "scan_events", right = "customers"),
                Schema(listOf(table("scan_events"), table("customers"))),
            )

        assertFalse(
            refined.signals.any {
                it.code == RiskSignalCode.ForeignKeyWithoutSupportingIndex ||
                    it.code == RiskSignalCode.JoinExpansionPossible
            },
        )
        assertEquals(QueryRiskSeverity.Minimal, refined.severity)
    }

    @Test
    fun selfJoinLargeScansKeepBothSidesInTheScoreWithoutRepeatingTheScanReason() {
        val refined =
            refineRiskWithPlan(
                buildAssessment(
                    "f",
                    listOf(
                        RiskSignal(
                            RiskSignalCode.AdditionalJoinedRelation,
                            RiskCategory.Joins,
                            RiskSubject(operation = "join"),
                            1,
                            SignalBasis.StaticSchema,
                            EvidenceConfidence.High,
                        ),
                    ),
                    emptyList(),
                ),
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            PlanRelationAccess(
                                table = "scan_events",
                                alias = "t0",
                                method = PlanAccessMethod.TableScan,
                                estimatedRows = 1_000_000,
                            ),
                            PlanRelationAccess(
                                table = "scan_events",
                                alias = "t1",
                                method = PlanAccessMethod.TableScan,
                                estimatedRows = 1_000_000,
                            ),
                        ),
                    joins = listOf(PlanJoinEvidence(setOf("t0", "t1"), 1_000_000)),
                ),
                twoTableSpec(left = "scan_events", right = "scan_events"),
                Schema(listOf(table("scan_events", TableSizeClass.Large, EvidenceConfidence.High))),
            )

        assertEquals(
            2,
            refined.signals.count { it.code == RiskSignalCode.PlanConfirmedLargeScan },
        )
        assertEquals(8, refined.score)
        assertEquals(QueryRiskSeverity.VeryHigh, refined.severity)
        val decision = applyRiskGate(refined, QueryRiskGate.Flexible)
        assertEquals(
            1,
            decision.reasons.count {
                it.message == "Plan evidence indicates a high-row scan of a large table."
            },
        )
    }

    @Test
    fun failClosedUncertaintiesRecordUnmappedAndMissingRowSignals() {
        val unmappedAndMissingRows =
            refineRiskWithPlan(
                buildAssessment("f", listOf(genericAccessSignal()), emptyList()),
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            PlanRelationAccess(
                                table = "unknown_tbl",
                                alias = "bogus",
                                method = PlanAccessMethod.TableScan,
                                estimatedRows = 100,
                            ),
                            PlanRelationAccess(
                                table = "orders",
                                schema = "public",
                                alias = "orders_scan",
                                method = PlanAccessMethod.BoundedRange,
                                estimatedRows = null,
                            ),
                        ),
                    blockingOperations =
                        listOf(
                            PlanBlockingOperation(
                                PlanOperationKind.Sort,
                                aliases = emptySet(),
                                estimatedRows = 10,
                            ),
                            PlanBlockingOperation(
                                PlanOperationKind.Grouping,
                                aliases = setOf("t0"),
                                estimatedRows = 10,
                            ),
                        ),
                    joins =
                        listOf(
                            PlanJoinEvidence(emptySet(), 50),
                            PlanJoinEvidence(setOf("t0"), null),
                        ),
                ),
                oneTableSpec(),
                Schema(listOf(table("orders"))),
            )

        val codes = unmappedAndMissingRows.uncertainties.map { it.code }.toSet()
        assertTrue("plan_relation_unmapped" in codes, codes.toString())
        assertTrue("plan_access_rows_unknown" in codes, codes.toString())
        assertTrue("plan_operation_unmapped" in codes, codes.toString())
        assertTrue("plan_join_unmapped" in codes, codes.toString())
        assertTrue("plan_join_rows_unknown" in codes, codes.toString())
    }

    @Test
    fun filteredOrUncappedFullScanOnLargeOrMediumTableFloorsLowPostFilterPlanRows() {
        val filteredSpec =
            QuerySpec(
                tables = listOf(TableRef("public", "scan_events", "t0")),
                columns = listOf(ColumnSel("t0", "id")),
                filters = FilterGroup.empty(),
                limit = 10,
                uncapped = false,
            )
        val largeSchema =
            Schema(listOf(table("scan_events", TableSizeClass.Large, EvidenceConfidence.High)))
        val mediumSchema =
            Schema(listOf(table("scan_events", TableSizeClass.Medium, EvidenceConfidence.High)))
        val smallSchema =
            Schema(listOf(table("scan_events", TableSizeClass.Small, EvidenceConfidence.High)))

        // Filtered Seq Scan with post-filter Plan Rows = 1 on a Large table stays Elevated even
        // with LIMIT 10.
        val filteredLarge =
            refineRiskWithPlan(
                buildAssessment("f", listOf(genericAccessSignal()), emptyList()),
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            PlanRelationAccess(
                                table = "scan_events",
                                alias = "t0",
                                method = PlanAccessMethod.TableScan,
                                estimatedRows = 1,
                                filteredScan = true,
                            ),
                        ),
                ),
                filteredSpec,
                largeSchema,
            )
        assertEquals(RiskSignalCode.PlanConfirmedLargeScan, filteredLarge.signals.single().code)
        assertEquals(QueryRiskSeverity.Elevated, filteredLarge.severity)
        assertEquals(
            RiskGateState.Blocked,
            applyRiskGate(filteredLarge, QueryRiskGate.Cautious).state,
        )

        // Uncapped FullIndexScan with post-filter rows = 1 on a Medium table also keeps
        // PlanConfirmedLargeScan.
        val uncappedMedium =
            refineRiskWithPlan(
                buildAssessment("f", listOf(genericAccessSignal()), emptyList()),
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            PlanRelationAccess(
                                table = "scan_events",
                                alias = "t0",
                                method = PlanAccessMethod.FullIndexScan,
                                estimatedRows = 1,
                            ),
                        ),
                ),
                filteredSpec.copy(uncapped = true),
                mediumSchema,
            )
        assertEquals(RiskSignalCode.PlanConfirmedLargeScan, uncappedMedium.signals.single().code)
        assertEquals(QueryRiskSeverity.Elevated, uncappedMedium.severity)

        // Small tables and indexed lookups still clear to Minimal (no false positives).
        val filteredSmall =
            refineRiskWithPlan(
                buildAssessment("f", listOf(genericAccessSignal()), emptyList()),
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            PlanRelationAccess(
                                table = "scan_events",
                                alias = "t0",
                                method = PlanAccessMethod.TableScan,
                                estimatedRows = 1,
                                filteredScan = true,
                            ),
                        ),
                ),
                filteredSpec,
                smallSchema,
            )
        assertTrue(filteredSmall.signals.isEmpty())

        val indexedLarge =
            refineRiskWithPlan(
                buildAssessment("f", listOf(genericAccessSignal()), emptyList()),
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            PlanRelationAccess(
                                table = "scan_events",
                                alias = "t0",
                                method = PlanAccessMethod.BoundedLookup,
                                estimatedRows = 1,
                                filteredScan = true,
                            ),
                        ),
                ),
                filteredSpec,
                largeSchema,
            )
        assertTrue(indexedLarge.signals.isEmpty())

        // A filtered Large-table scan in a join must not clear static join risk via
        // planRowsAreSmall.
        val joinTarget = RiskTarget.Join(setOf("t0", "t1"))
        val filteredJoin =
            refineRiskWithPlan(
                buildAssessment(
                    "f",
                    listOf(
                        genericAccessSignal(),
                        RiskSignal(
                            RiskSignalCode.ForeignKeyWithoutSupportingIndex,
                            RiskCategory.Joins,
                            RiskSubject(tableAlias = "t0", table = "scan_events"),
                            2,
                            SignalBasis.StaticSchema,
                            EvidenceConfidence.High,
                            joinTarget,
                        ),
                    ),
                    emptyList(),
                ),
                NormalizedQueryPlan(
                    relations =
                        listOf(
                            PlanRelationAccess(
                                table = "scan_events",
                                alias = "t0",
                                method = PlanAccessMethod.TableScan,
                                estimatedRows = 1,
                                filteredScan = true,
                            ),
                            PlanRelationAccess(
                                table = "customers",
                                alias = "t1",
                                method = PlanAccessMethod.BoundedLookup,
                                estimatedRows = 1,
                            ),
                        ),
                    joins = listOf(PlanJoinEvidence(setOf("t0", "t1"), 1)),
                ),
                twoTableSpec(left = "scan_events", right = "customers"),
                Schema(
                    listOf(
                        table("scan_events", TableSizeClass.Large, EvidenceConfidence.High),
                        table("customers", TableSizeClass.Small, EvidenceConfidence.High),
                    ),
                ),
            )
        assertTrue(filteredJoin.signals.any { it.code == RiskSignalCode.PlanConfirmedLargeScan })
        assertTrue(
            filteredJoin.signals.any { it.code == RiskSignalCode.PlanConfirmedJoinExpansion },
        )
        assertEquals(5, filteredJoin.score)
        assertEquals(QueryRiskSeverity.Elevated, filteredJoin.severity)
    }

    private fun refineAccess(
        method: PlanAccessMethod,
        rows: Long,
        size: TableSizeClass = TableSizeClass.Medium,
        confidence: EvidenceConfidence = EvidenceConfidence.Medium,
        signals: List<RiskSignal> = listOf(genericAccessSignal()),
    ): QueryRiskAssessment =
        refineRiskWithPlan(
            buildAssessment("f", signals, emptyList()),
            NormalizedQueryPlan(
                relations =
                    listOf(
                        PlanRelationAccess(
                            table = "orders",
                            alias = "t0",
                            method = method,
                            estimatedRows = rows,
                        ),
                    ),
            ),
            oneTableSpec(),
            Schema(listOf(table("orders", size, confidence))),
        )
}

private fun genericAccessSignal() =
    RiskSignal(
        RiskSignalCode.NoKnownCompatibleAccessPath,
        RiskCategory.Access,
        RiskSubject(tableAlias = "t0", table = "orders"),
        2,
        SignalBasis.StaticSchema,
        EvidenceConfidence.Medium,
        RiskTarget.Access("t0"),
    )

private fun oneTableSpec() =
    QuerySpec(
        tables = listOf(TableRef("public", "orders", "t0")),
        columns = listOf(ColumnSel("t0", "id")),
        filters = FilterGroup.empty(),
        limit = 100,
    )

private fun twoTableSpec(left: String = "orders", right: String = "items") =
    QuerySpec(
        tables = listOf(TableRef("public", left, "t0"), TableRef("public", right, "t1")),
        columns = listOf(ColumnSel("t0", "id")),
        joins = listOf(JoinSpec("t0", "id", "t1", "id")),
        filters = FilterGroup.empty(),
        limit = 100,
    )

private fun table(
    name: String,
    size: TableSizeClass = TableSizeClass.Medium,
    confidence: EvidenceConfidence = EvidenceConfidence.Medium,
): TableInfo =
    TableInfo(
        schema = "public",
        name = name,
        columns = listOf(ColumnInfo("id", "int", false, joinEligible = true)),
        indexes =
            listOf(
                IndexInfo(
                    "${name}_id",
                    columns = listOf("id"),
                    keys = listOf(IndexKey("id")),
                    capabilities = IndexCapabilities(equality = true, ordering = true),
                    isPartial = false,
                ),
            ),
        indexMetadata = MetadataCoverage.complete(),
        foreignKeyMetadata = MetadataCoverage.complete(),
        tableSize = TableSizeEstimate(size, MetadataCoverage.complete(), confidence),
    )

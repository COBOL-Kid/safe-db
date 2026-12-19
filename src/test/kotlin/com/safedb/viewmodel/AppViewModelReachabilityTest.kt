package com.safedb.viewmodel

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModelReachabilityTest {
    private val dispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun refreshDatabaseReachabilityClearsPreviousSuccessAndSkipsNullConnection() =
        runTest(dispatcher) {
            val service = FakeSafeDbService(testConnectionOutcome = Result.success("ok"))
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                assertEquals(
                    DatabaseReachability.Disconnected,
                    viewModel.databaseReachability.value,
                )

                viewModel.refreshDatabaseReachability(testConnection())
                runCurrent()
                assertEquals(DatabaseReachability.Connected, viewModel.databaseReachability.value)
                assertEquals(1, service.testConnectionCalls)

                viewModel.refreshDatabaseReachability(null)
                advanceTimeBy(ReachabilityPollInterval)
                runCurrent()

                assertEquals(
                    DatabaseReachability.Disconnected,
                    viewModel.databaseReachability.value,
                )
                assertEquals(1, service.testConnectionCalls)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun refreshDatabaseReachabilityBecomesConnectedAfterSuccessfulProbe() =
        runTest(dispatcher) {
            val service = FakeSafeDbService(testConnectionOutcome = Result.success("ok"))
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()

                viewModel.refreshDatabaseReachability(testConnection())
                runCurrent()

                assertEquals(DatabaseReachability.Connected, viewModel.databaseReachability.value)
                assertEquals(1, service.testConnectionCalls)
                assertNull(service.testConnectionPassword)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun refreshDatabaseReachabilityBecomesDisconnectedAfterFailedProbe() =
        runTest(dispatcher) {
            val service =
                FakeSafeDbService(
                    testConnectionOutcome = Result.failure(IllegalStateException("denied")),
                )
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()

                viewModel.refreshDatabaseReachability(testConnection())
                runCurrent()

                assertEquals(
                    DatabaseReachability.Disconnected,
                    viewModel.databaseReachability.value,
                )
                assertEquals(1, service.testConnectionCalls)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun refreshDatabaseReachabilityEntersCheckingOnConnectionSwitchBeforeResolving() =
        runTest(dispatcher) {
            val service = FakeSafeDbService(testConnectionOutcome = Result.success("ok"))
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()

                viewModel.refreshDatabaseReachability(testConnection())
                runCurrent()
                assertEquals(DatabaseReachability.Connected, viewModel.databaseReachability.value)

                val gate = CompletableDeferred<Unit>()
                service.testConnectionGate = gate
                service.testConnectionOutcome = Result.failure(IllegalStateException("unreachable"))

                viewModel.refreshDatabaseReachability(testConnection().copy(id = "c2"))
                assertEquals(DatabaseReachability.Checking, viewModel.databaseReachability.value)

                runCurrent()
                assertEquals(DatabaseReachability.Checking, viewModel.databaseReachability.value)
                assertEquals(2, service.testConnectionCalls)

                gate.complete(Unit)
                runCurrent()
                assertEquals(
                    DatabaseReachability.Disconnected,
                    viewModel.databaseReachability.value,
                )
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun refreshDatabaseReachabilityIgnoresResultFromReplacedConnection() =
        runTest(dispatcher) {
            val gate = CompletableDeferred<Unit>()
            val started = CompletableDeferred<Unit>()
            val service =
                FakeSafeDbService(
                    testConnectionGate = gate,
                    testConnectionStarted = started,
                    testConnectionOutcome = Result.success("ok"),
                )
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()

                viewModel.refreshDatabaseReachability(testConnection())
                runCurrent()
                assertTrue(started.isCompleted)
                assertEquals(DatabaseReachability.Checking, viewModel.databaseReachability.value)

                viewModel.refreshDatabaseReachability(null)
                gate.complete(Unit)
                advanceTimeBy(ReachabilityPollInterval)
                runCurrent()

                assertEquals(
                    DatabaseReachability.Disconnected,
                    viewModel.databaseReachability.value,
                )
                assertEquals(1, service.testConnectionCalls)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun refreshDatabaseReachabilityPollsTheSameConnectionAgainWithoutFlashing() =
        runTest(dispatcher) {
            val service = FakeSafeDbService(testConnectionOutcome = Result.success("ok"))
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()

                viewModel.refreshDatabaseReachability(testConnection())
                runCurrent()
                assertEquals(DatabaseReachability.Connected, viewModel.databaseReachability.value)
                assertEquals(1, service.testConnectionCalls)

                val gate = CompletableDeferred<Unit>()
                service.testConnectionGate = gate
                advanceTimeBy(ReachabilityPollInterval)
                runCurrent()

                assertEquals(2, service.testConnectionCalls)
                assertEquals(DatabaseReachability.Connected, viewModel.databaseReachability.value)
                assertNull(service.testConnectionPassword)

                gate.complete(Unit)
                runCurrent()
                assertEquals(DatabaseReachability.Connected, viewModel.databaseReachability.value)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun refreshDatabaseReachabilityStaysConnectedUntilALaterFailedPollReturns() =
        runTest(dispatcher) {
            val service = FakeSafeDbService(testConnectionOutcome = Result.success("ok"))
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()

                viewModel.refreshDatabaseReachability(testConnection())
                runCurrent()
                assertEquals(DatabaseReachability.Connected, viewModel.databaseReachability.value)
                assertEquals(1, service.testConnectionCalls)

                val gate = CompletableDeferred<Unit>()
                service.testConnectionGate = gate
                service.testConnectionOutcome = Result.failure(IllegalStateException("down"))

                advanceTimeBy(ReachabilityPollInterval)
                runCurrent()

                assertEquals(2, service.testConnectionCalls)
                assertEquals(DatabaseReachability.Connected, viewModel.databaseReachability.value)

                gate.complete(Unit)
                runCurrent()

                assertEquals(
                    DatabaseReachability.Disconnected,
                    viewModel.databaseReachability.value,
                )
                assertEquals(2, service.testConnectionCalls)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun inactiveWindowSkipsReachabilityProbesAndResumesOnReactivation() =
        runTest(dispatcher) {
            val service = FakeSafeDbService(testConnectionOutcome = Result.success("ok"))
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()

                viewModel.refreshDatabaseReachability(testConnection())
                runCurrent()
                assertEquals(DatabaseReachability.Connected, viewModel.databaseReachability.value)
                assertEquals(1, service.testConnectionCalls)

                viewModel.setWindowActive(false)
                viewModel.setWindowActive(false)
                advanceTimeBy(ReachabilityPollInterval)
                runCurrent()

                assertEquals(1, service.testConnectionCalls)
                assertEquals(DatabaseReachability.Connected, viewModel.databaseReachability.value)

                viewModel.setWindowActive(true)
                assertEquals(DatabaseReachability.Connected, viewModel.databaseReachability.value)
                runCurrent()

                assertEquals(2, service.testConnectionCalls)
                assertEquals(DatabaseReachability.Connected, viewModel.databaseReachability.value)

                // Redundant activation does not trigger an extra probe.
                viewModel.setWindowActive(true)
                runCurrent()
                assertEquals(2, service.testConnectionCalls)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun connectionSwitchWhileWindowInactiveStaysCheckingUntilWindowActivates() =
        runTest(dispatcher) {
            val service = FakeSafeDbService(testConnectionOutcome = Result.success("ok"))
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()

                viewModel.setWindowActive(false)
                viewModel.refreshDatabaseReachability(testConnection())
                runCurrent()

                assertEquals(DatabaseReachability.Checking, viewModel.databaseReachability.value)
                assertEquals(0, service.testConnectionCalls)

                viewModel.setWindowActive(true)
                runCurrent()

                assertEquals(DatabaseReachability.Connected, viewModel.databaseReachability.value)
                assertEquals(1, service.testConnectionCalls)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun passwordOnlySaveReprobesActiveConnectionImmediatelyWithoutWaitingForPollInterval() =
        runTest(dispatcher) {
            val service =
                FakeSafeDbService(
                    testConnectionOutcome = Result.failure(IllegalStateException("bad password")),
                )
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                val connection = testConnection()
                viewModel.refreshDatabaseReachability(connection)
                runCurrent()
                assertEquals(
                    DatabaseReachability.Disconnected,
                    viewModel.databaseReachability.value,
                )
                assertEquals(1, service.testConnectionCalls)

                service.testConnectionOutcome = Result.success("ok")

                // Saving without a password does not re-probe.
                viewModel.connections.saveConnection(
                    def = connection,
                    password = null,
                    editing = true,
                    credentialMaterialChanged = false,
                )
                runCurrent()
                assertEquals(1, service.testConnectionCalls)
                assertEquals(
                    DatabaseReachability.Disconnected,
                    viewModel.databaseReachability.value,
                )

                // Saving a password for a different connection does not re-probe the active one.
                viewModel.connections.saveConnection(
                    def = connection.copy(id = "c2"),
                    password = "secret",
                    editing = true,
                    credentialMaterialChanged = false,
                )
                runCurrent()
                assertEquals(1, service.testConnectionCalls)

                // Saving a password alongside credential-material changes (host/user/port) notifies
                // onConnectionChanged instead of firing a spurious in-place probe.
                var changedId: String? = null
                viewModel.connections.saveConnection(
                    def = connection.copy(host = "db2.local"),
                    password = "new-password",
                    editing = true,
                    credentialMaterialChanged = true,
                    onConnectionChanged = { changedId = it },
                )
                runCurrent()
                assertEquals(connection.id, changedId)
                assertEquals(1, service.testConnectionCalls)

                // Password-only save on the active connection triggers an immediate re-probe.
                viewModel.connections.saveConnection(
                    def = connection,
                    password = "new-password",
                    editing = true,
                    credentialMaterialChanged = false,
                )
                runCurrent()
                assertEquals(2, service.testConnectionCalls)
                assertEquals(DatabaseReachability.Connected, viewModel.databaseReachability.value)
            } finally {
                viewModel.close()
            }
        }

    @Test
    fun successfulSchemaLoadAndQueriesMarkActiveConnectionConnectedAndDiscardStaleFailedProbes() =
        runTest(dispatcher) {
            val gate = CompletableDeferred<Unit>()
            val started = CompletableDeferred<Unit>()
            val service =
                FakeSafeDbService(
                    testConnectionGate = gate,
                    testConnectionStarted = started,
                    testConnectionOutcome = Result.failure(IllegalStateException("stale failure")),
                )
            val viewModel = AppViewModel(service, dispatcher, dispatcher)
            try {
                advanceUntilIdle()
                val connection = testConnection()
                viewModel.refreshDatabaseReachability(connection)
                runCurrent()
                assertTrue(started.isCompleted)
                assertEquals(DatabaseReachability.Checking, viewModel.databaseReachability.value)
                assertEquals(1, service.testConnectionCalls)

                // Successful schema load marks Connected immediately without an extra probe.
                viewModel.schema.load(connection.id)
                runCurrent()
                assertEquals(DatabaseReachability.Connected, viewModel.databaseReachability.value)
                assertEquals(1, service.testConnectionCalls)

                // Completing the stale in-flight failed probe must not overwrite Connected.
                gate.complete(Unit)
                runCurrent()
                assertEquals(DatabaseReachability.Connected, viewModel.databaseReachability.value)
                assertEquals(1, service.testConnectionCalls)

                // After a later scheduled poll fails, SQL run and Builder run each restore
                // Connected.
                service.testConnectionGate = null
                advanceTimeBy(ReachabilityPollInterval)
                runCurrent()
                assertEquals(2, service.testConnectionCalls)
                assertEquals(
                    DatabaseReachability.Disconnected,
                    viewModel.databaseReachability.value,
                )

                val sqlText = "SELECT name FROM public.users"
                viewModel.sqlEditor.onTextChanged(
                    androidx.compose.ui.text.input.TextFieldValue(sqlText),
                )
                viewModel.sqlEditor.run(connection.id, sampleSpec(), sourceText = sqlText)
                runCurrent()
                assertEquals(DatabaseReachability.Connected, viewModel.databaseReachability.value)
                assertEquals(2, service.testConnectionCalls)

                // Fail the next scheduled poll again, then verify Builder query.run restores
                // Connected.
                advanceTimeBy(ReachabilityPollInterval)
                runCurrent()
                assertEquals(3, service.testConnectionCalls)
                assertEquals(
                    DatabaseReachability.Disconnected,
                    viewModel.databaseReachability.value,
                )

                viewModel.query.addTable(sampleTable())
                viewModel.query.run(connection.id)
                runCurrent()
                assertEquals(DatabaseReachability.Connected, viewModel.databaseReachability.value)
                assertEquals(3, service.testConnectionCalls)
            } finally {
                viewModel.close()
            }
        }
}

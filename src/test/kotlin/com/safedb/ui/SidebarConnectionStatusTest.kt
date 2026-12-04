package com.safedb.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import com.safedb.AppRoute
import com.safedb.ui.theme.SafeDbTheme
import com.safedb.viewmodel.DatabaseReachability
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SidebarConnectionStatusTest {
    @Test
    fun `collapsed status light follows reachability`() {
        var reachability by mutableStateOf(DatabaseReachability.Disconnected)
        withSidebar(collapsed = true, reachability = { reachability }) { scene ->
            scene.requireExact("Not connected")
            assertNull(scene.findExact("Connected"))
            assertNull(scene.findExact("Search commands"))

            reachability = DatabaseReachability.Checking
            scene.settle()
            scene.requireExact("Checking connection…")
            assertNull(scene.findExact("Not connected"))

            reachability = DatabaseReachability.Connected
            scene.settle()
            scene.requireExact("Connected")
            assertNull(scene.findExact("Checking connection…"))
        }
    }

    @Test
    fun `hovering status does not show tooltip popup in either sidebar mode`() {
        listOf(true, false).forEach { collapsed ->
            var reachability by mutableStateOf(DatabaseReachability.Disconnected)
            withSidebar(collapsed = collapsed, reachability = { reachability }) { scene ->
                scene.hoverStatus()
                scene.assertNoStatusTooltip("Not connected")
                scene.leaveStatus()
                scene.settle()

                reachability = DatabaseReachability.Checking
                scene.settle()
                scene.hoverStatus()
                scene.assertNoStatusTooltip("Checking connection…")
                scene.leaveStatus()
                scene.settle()

                reachability = DatabaseReachability.Connected
                scene.settle()
                scene.hoverStatus()
                scene.assertNoStatusTooltip("Connected")
                assertNull(scene.findExact("Not connected"))
            }
        }
    }

    @Test
    fun `idle status without active connection shows No connection in both sidebar modes`() {
        listOf(true, false).forEach { collapsed ->
            withSidebar(
                collapsed = collapsed,
                reachability = { DatabaseReachability.Disconnected },
                hasActiveConnection = false,
            ) { scene ->
                scene.requireExact("No connection")
                assertNull(scene.findExact("Not connected"))
                scene.hoverStatus()
                scene.assertNoStatusTooltip("No connection")
            }
        }
    }
}

private fun withSidebar(
    collapsed: Boolean,
    reachability: () -> DatabaseReachability,
    hasActiveConnection: Boolean = true,
    body: (ImageComposeScene) -> Unit,
) {
    withComposeScene(
        width = 240,
        height = 620,
        content = {
            SafeDbTheme(isDark = false) {
                Sidebar(
                    route = AppRoute.Home,
                    isDark = false,
                    collapsed = collapsed,
                    reachability = reachability(),
                    hasActiveConnection = hasActiveConnection,
                    onCollapsedChange = {},
                    onNavigate = {},
                    onOpenSettings = {},
                    onToggleTheme = {},
                )
            }
        },
        body = body,
    )
}

@OptIn(ExperimentalComposeUiApi::class)
private fun ImageComposeScene.hoverStatus() {
    val anchor = requireByTag(SIDEBAR_STATUS_TAG)
    sendPointerEvent(PointerEventType.Move, Offset(4f, 4f))
    sendPointerEvent(PointerEventType.Enter, Offset(4f, 4f))
    settle()
    sendPointerEvent(PointerEventType.Move, anchor.boundsInRoot.center)
    sendPointerEvent(PointerEventType.Enter, anchor.boundsInRoot.center)
    settle()
    settle()
}

@OptIn(ExperimentalComposeUiApi::class)
private fun ImageComposeScene.leaveStatus() {
    sendPointerEvent(PointerEventType.Exit, Offset(4f, 4f))
    sendPointerEvent(PointerEventType.Move, Offset(4f, 4f))
    settle()
}

private fun ImageComposeScene.assertNoStatusTooltip(label: String) {
    val matches = nodesLabeled(label)
    assertEquals(
        1,
        matches.size,
        "unexpected status tooltip '$label' shown on hover: ${
            allSemanticsNodes().map { it.label() }.filter { it.isNotEmpty() }
        }",
    )
}

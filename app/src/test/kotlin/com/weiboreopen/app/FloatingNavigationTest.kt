package com.weiboreopen.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FloatingNavigationTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var workspace: AppWorkspace
    private lateinit var parent: CoroutineScope
    private val tab = mutableStateOf(HomeTab.Feed)
    private val enabled = mutableStateOf(true)

    @Before
    fun setup() {
        val app = RuntimeEnvironment.getApplication()
        parent = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val database = openLoopbackDatabase(app, true)
        val api = WeiboAjaxClient("http://127.0.0.1:1", allowLoopback = true)
        val source = AppSource(api, database, WeiboRepository(api, database), parent, "loopback-isolated")
        workspace = AppWorkspace(source, WeiboAppViewModel(app), SnackbarHostState(), app) {}
    }

    @After
    fun cleanup() {
        runBlocking { workspace.source.retire().join() }
        workspace.source.database.close()
        parent.cancel()
    }

    @Test
    fun raisedDockAndComposeShareOneCenterAndClearTheLastRow() {
        openDock(320.dp)
        for (target in primaryTabs) {
            configure(target, left = false)
            val bottom =
                compose
                    .onNodeWithTag("dock-container")
                    .fetchSemanticsNode()
                    .boundsInRoot.bottom
            val dock = dockBounds()
            with(compose.density) {
                assertEquals(24.dp.toPx(), bottom - dock.bottom, 1f)
                val clearance = HomeDockPadding.toPx() - (bottom - dock.top)
                assertEquals("Last item clearance", 24.dp.toPx(), clearance, 1f)
            }
            if (target == HomeTab.Feed) {
                val fab = compose.onNodeWithContentDescription("写微博").fetchSemanticsNode().boundsInRoot
                assertEquals(dock.center.y, fab.center.y, 1f)
            }
        }
    }

    @Test
    fun hiddenComposeButtonLeavesNavigationCentered() {
        openDock()
        for (left in listOf(false, true)) {
            configure(HomeTab.Messages, left)
            assertCentered()
            configure(HomeTab.Discover, left)
            assertCentered()
            configure(HomeTab.Feed, left, canCompose = false)
            assertCentered()
            configure(HomeTab.Feed, left, hidden = true)
            assertCentered()
        }
    }

    @Test
    fun visibleComposeButtonLeavesNavigationCenteredOnEitherSide() {
        openDock()
        assertCenteredWithButtonOnEitherSide()
    }

    @Test
    fun narrowPhoneFitsBothControlsAndCentersAfterTabChanges() {
        openDock(320.dp)
        assertCenteredWithButtonOnEitherSide()
        configure(HomeTab.Messages, left = true)
        assertCentered()
        configure(HomeTab.Discover, left = false)
        assertCentered()
    }

    @Test
    fun narrowPhoneAnnouncesUnreadMessagesAcrossSelection() {
        openDock(320.dp, unreadTotal = 12)
        for (target in listOf(HomeTab.Feed, HomeTab.Messages)) {
            configure(target, left = false)
            compose.onNodeWithText("消息").assertHasClickAction()
            compose.onNodeWithContentDescription("未读消息 12 条").assertHasClickAction()
        }
    }

    private fun assertCenteredWithButtonOnEitherSide() {
        for (left in listOf(false, true)) {
            configure(HomeTab.Feed, left)
            val dock = dockBounds()
            val buttonNode = compose.onNodeWithContentDescription("写微博").assertHasClickAction()
            val button = buttonNode.fetchSemanticsNode().boundsInRoot
            val gap = if (left) dock.left - button.right else button.left - dock.right
            assertEquals("Navigation capsule center", containerCenter(), dock.center.x, 1f)
            assertTrue("Independent compose touch region", gap > 0f)
            assertEquals(button.width * 8f / 52f, gap, 1f)
            val composeTarget = buttonNode.getUnclippedBoundsInRoot()
            assertEquals(52f, (composeTarget.right - composeTarget.left).value, 1f)
            for (tab in primaryTabs) {
                val target = compose.onNodeWithText(tab.label).assertHasClickAction().getUnclippedBoundsInRoot()
                val width = target.right - target.left
                val height = target.bottom - target.top
                assertTrue("${tab.label} touch region", width >= 48.dp && height >= 48.dp)
            }
        }
    }

    private fun openDock(
        maxWidth: Dp = Dp.Infinity,
        unreadTotal: Int = 0,
    ) {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    Box(Modifier.widthIn(max = maxWidth).fillMaxWidth().testTag("dock-container")) {
                        FloatingNavigation(tab.value, unreadTotal, {}, composeEnabled = enabled.value)
                    }
                }
            }
        }
    }

    private fun configure(
        target: HomeTab,
        left: Boolean,
        hidden: Boolean = false,
        canCompose: Boolean = true,
    ) {
        compose.runOnIdle {
            tab.value = target
            enabled.value = canCompose
            workspace.model.updateReaderPreferences {
                it.copy(fabOnLeft = left, hideComposeButton = hidden, hideHotTab = false)
            }
        }
    }

    private fun assertCentered() {
        compose.onNodeWithContentDescription("写微博").assertDoesNotExist()
        assertEquals(containerCenter(), dockBounds().center.x, 2f)
    }

    private fun dockBounds() =
        compose
            .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup), useUnmergedTree = true)
            .fetchSemanticsNode()
            .boundsInRoot

    private fun containerCenter() =
        compose
            .onNodeWithTag("dock-container")
            .fetchSemanticsNode()
            .boundsInRoot.center.x
}

package com.weiboreopen.app.ui.profile

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProfileSearchFocusTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun submittingByButtonOrImeEndsEditingAndPreservesQuery() {
        val actions = mutableListOf<ProfileAction>()
        compose.setContent {
            MaterialTheme { ProfileSearch("synthetic-author", ProfileUiState(), { actions.add(it) }) }
        }
        val field = compose.onNodeWithContentDescription("搜索微博")
        field.performTextInput("portraitfixture")
        field.assertIsFocused()
        compose.onNodeWithText("搜索").performClick()
        field.assertIsNotFocused()
        assertEquals(listOf(ProfileAction.SearchUserPosts("synthetic-author", "portraitfixture")), actions)
        field.performClick()
        field.assertIsFocused()
        field.performImeAction()
        field.assertIsNotFocused()
        assertEquals(List(2) { ProfileAction.SearchUserPosts("synthetic-author", "portraitfixture") }, actions)
        compose.onNodeWithContentDescription("清空搜索").performClick()
        assertEquals(ProfileAction.ClearUserSearch, actions.last())
    }
}

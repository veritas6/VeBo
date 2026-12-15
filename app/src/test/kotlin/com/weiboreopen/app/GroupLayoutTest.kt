package com.weiboreopen.app

import com.weiboreopen.app.ui.profile.GroupOrderEditor
import com.weiboreopen.core.FeedGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupLayoutTest {
    @Test
    fun visibilityOnlyChangesSystemGroupsAndCustomOrderKeepsNewGroups() {
        val system = FeedGroup("s", "system", "9")
        val one = FeedGroup("1", "one", "20")
        val two = FeedGroup("2", "two", "20")
        val three = FeedGroup("3", "new", "20")
        val layout = GroupLayout(setOf("s", "1"), listOf("2", "removed", "1"))
        assertEquals(listOf(system, two, one, three), layout.ordered(listOf(system, one, two, three)))
        assertEquals(listOf(two, one, three), layout.visible(listOf(system, one, two, three)))
    }

    @Test
    fun dragMovesAcrossRowsAndMaintainsStagedOrderWhenGroupIsAdded() {
        val editor = GroupOrderEditor(listOf("a", "b", "c"))
        editor.start("a")
        editor.drag(20f, 100f)
        assertFalse(editor.dirty)
        editor.drag(32f, 100f)
        assertEquals(listOf("b", "a", "c"), editor.ids)
        editor.drag(100f, 100f)
        editor.end()
        assertEquals(listOf("b", "c", "a"), editor.ids)
        assertTrue(editor.dirty)
        editor.reconcile(listOf("a", "b", "c", "d"))
        assertEquals(listOf("b", "c", "a", "d"), editor.ids)
    }
}

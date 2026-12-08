package com.libremobileos.sidebar

import com.libremobileos.sidebar.room.SidebarAppsEntity
import com.libremobileos.sidebar.utils.contains
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SidebarUtilsTest {
    @Test
    fun sidebarAppsEntity_contains_matchesPackageActivityAndUser() {
        val list = listOf(
            SidebarAppsEntity(sortNum = 1, packageName = "com.a", activityName = "A", userId = 0),
            SidebarAppsEntity(sortNum = 2, packageName = "com.b", activityName = "B", userId = 10),
        )

        assertTrue(list.contains("com.a", "A", 0))
        assertTrue(list.contains("com.b", "B", 10))
        assertFalse(list.contains("com.a", "A", 10))
        assertFalse(list.contains("com.a", "Other", 0))
        assertFalse(list.contains("com.missing", "A", 0))
    }
}

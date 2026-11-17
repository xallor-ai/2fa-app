package com.xallor.app

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AppRouteTest {
    @Test fun `known keys map to typed routes and unknown keys fail closed to home`() {
        assertEquals(AppRoute.Detail, AppRoute.fromKey("detail"))
        assertEquals(AppRoute.Settings, AppRoute.fromKey("settings"))
        assertEquals(AppRoute.Home, AppRoute.fromKey("future-route"))
    }
    @Test fun `route keys are the only serialized navigation representation`() {
        assertEquals("groups", AppRoute.Groups.key)
        assertEquals("importReview", AppRoute.ImportReview.key)
    }
    @Test fun `every route round trips through the explicit boundary`() {
        assertEquals(AppRoute.entries.size, AppRoute.entries.map { it.key }.distinct().size)
        AppRoute.entries.forEach { assertEquals(it, AppRoute.fromKey(it.key)) }
    }
    @Test fun `system back follows existing group and import origins`() {
        assertEquals(AppRoute.Settings, AppRoute.Groups.back(AppRoute.Settings, false))
        assertEquals(AppRoute.Home, AppRoute.Groups.back(AppRoute.Home, false))
        assertEquals(AppRoute.Groups, AppRoute.GroupEdit.back(AppRoute.Home, false))
        assertEquals(AppRoute.GroupEdit, AppRoute.GroupDelete.back(AppRoute.Home, false))
        listOf(AppRoute.Scan, AppRoute.ImportReview).forEach {
            assertEquals(AppRoute.Migrate, it.back(AppRoute.Home, true))
            assertEquals(AppRoute.Home, it.back(AppRoute.Home, false))
        }
        listOf(AppRoute.About, AppRoute.Backup, AppRoute.Restore, AppRoute.Migrate, AppRoute.Account).forEach {
            assertEquals(AppRoute.Settings, it.back(AppRoute.Home, false))
        }
        listOf(AppRoute.Home, AppRoute.Detail, AppRoute.Add, AppRoute.Uri).forEach {
            assertEquals(AppRoute.Home, it.back(AppRoute.Home, false))
        }
    }
}

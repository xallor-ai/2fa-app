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
        val compatibleKeys = mapOf(
            AppRoute.Home to "home", AppRoute.Settings to "settings", AppRoute.Detail to "detail",
            AppRoute.Groups to "groups", AppRoute.GroupEdit to "groupEdit", AppRoute.GroupDelete to "groupDelete",
            AppRoute.Account to "account", AppRoute.Migrate to "migrate", AppRoute.Scan to "scan",
            AppRoute.ImportReview to "importReview", AppRoute.Add to "add", AppRoute.Uri to "uri",
            AppRoute.Backup to "backup", AppRoute.Restore to "restore", AppRoute.About to "about",
        )
        assertEquals(AppRoute.entries.toSet(), compatibleKeys.keys)
        compatibleKeys.forEach { (route, key) ->
            assertEquals(key, route.key)
            assertEquals(route, AppRoute.fromKey(key))
        }
    }
    @Test fun `external keys are case sensitive and never treated as enum names`() {
        listOf("", "Home", "Settings", "ImportReview", " home", "home ", "HOME", "future-route").forEach {
            assertEquals(AppRoute.Home, AppRoute.fromKey(it), "Unknown key: $it")
        }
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
        listOf(AppRoute.Home, AppRoute.Settings, AppRoute.Detail, AppRoute.Add, AppRoute.Uri).forEach {
            assertEquals(AppRoute.Home, it.back(AppRoute.Home, false))
        }
    }
}

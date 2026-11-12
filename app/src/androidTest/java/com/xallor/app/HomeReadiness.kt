package com.xallor.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule

/** A matching editable draft is not proof that an async save reached the home list. */
internal fun ComposeTestRule.awaitHomeToken(account: String) {
    waitUntil(20000) {
        onAllNodesWithContentDescription("搜索账号").fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty() &&
            onAllNodes(hasText(account) and !hasSetTextAction()).fetchSemanticsNodes(atLeastOneRootRequired=false).isNotEmpty()
    }
}

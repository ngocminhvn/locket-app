package com.locket.app.integration.shortcuts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppShortcutsTest {
    @Test fun picksEnabledAlias() {
        assertEquals(
            "com.locket.app.LauncherIcon12",
            AppShortcuts.pickLauncherAlias(listOf("com.locket.app.LauncherIcon12"))
        )
    }

    @Test fun picksLowestAliasWhenDuplicatesEnabled() {
        assertEquals(
            "com.locket.app.LauncherIcon3",
            AppShortcuts.pickLauncherAlias(
                listOf("com.locket.app.LauncherIcon12", "com.locket.app.LauncherIcon3")
            )
        )
    }

    @Test fun noAliasMeansDefaultAssociation() {
        assertNull(AppShortcuts.pickLauncherAlias(listOf("com.locket.app.MainActivity")))
        assertNull(AppShortcuts.pickLauncherAlias(emptyList()))
    }
}

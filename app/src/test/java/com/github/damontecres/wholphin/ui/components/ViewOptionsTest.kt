package com.github.damontecres.wholphin.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewOptionsTest {
    @Test
    fun `Libraries saved with the old card size get smaller cards`() {
        val saved = ViewOptionsPoster.copy(showBackdrop = true)
        assertEquals(ViewOptionsLibrary.copy(showBackdrop = true), saved.replaceOldDefault(ViewOptionsLibrary))
    }

    @Test
    fun `Card sizes that were chosen are kept`() {
        val saved = ViewOptionsPoster.copy(columns = 8)
        assertEquals(saved, saved.replaceOldDefault(ViewOptionsLibrary))
        // Going back to six later on
        val changed = ViewOptionsLibrary.copy(columns = 6)
        assertEquals(changed, changed.replaceOldDefault(ViewOptionsLibrary))
    }

    @Test
    fun `Other pages don't change`() {
        assertEquals(ViewOptionsPoster, ViewOptionsPoster.replaceOldDefault(ViewOptionsPoster))
    }
}

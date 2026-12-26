package org.threeform.idea.plugins.skills.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class FormSizingTest {
    @Test fun adaptsToContentAndPrefersHalfTheScreenForLongValues() {
        assertEquals(COMPACT, FormSizing.width(COMPACT, LARGE_SCREEN, MINIMUM))
        assertEquals(HALF_SCREEN, FormSizing.width(LONG_PATH, LARGE_SCREEN, MINIMUM))
    }

    @Test fun capsEvenTheMinimumWidthOnASmallScreen() {
        assertEquals(SMALL_LIMIT, FormSizing.width(LONG_PATH, SMALL_SCREEN, MINIMUM))
        assertEquals(LARGE_LIMIT, FormSizing.limit(LARGE_SCREEN))
    }

    private companion object {
        const val MINIMUM = 460
        const val COMPACT = 560
        const val LONG_PATH = 9000
        const val SMALL_SCREEN = 600
        const val SMALL_LIMIT = 400
        const val LARGE_SCREEN = 3840
        const val HALF_SCREEN = 1920
        const val LARGE_LIMIT = 2560
    }
}

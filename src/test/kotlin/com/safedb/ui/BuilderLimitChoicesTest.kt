package com.safedb.ui

import com.safedb.ui.util.limitFieldText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BuilderLimitChoicesTest {
    @Test
    fun limitFieldShowsAllOnlyWhenUncapped() {
        assertEquals("500", limitFieldText(500, false))
        assertEquals("10000", limitFieldText(10_000, false))
        assertEquals("2147483647", limitFieldText(Int.MAX_VALUE, false))
        assertEquals("ALL", limitFieldText(500, true))
        assertEquals("ALL", limitFieldText(Int.MAX_VALUE, true))
    }

    @Test
    fun draftCommitsANumericCapAndLeavesBlankOrZeroAlone() {
        assertEquals(10_000, commitBuilderLimitDraft("10000"))
        assertEquals(Int.MAX_VALUE, commitBuilderLimitDraft("2147483647"))
        assertEquals(Int.MAX_VALUE, commitBuilderLimitDraft("2147483648"))
        assertEquals(Int.MAX_VALUE, commitBuilderLimitDraft("99999999999999999999"))
        assertNull(commitBuilderLimitDraft(""))
        assertNull(commitBuilderLimitDraft("0"))
        assertNull(commitBuilderLimitDraft("000"))
        assertNull(commitBuilderLimitDraft("ALL"))
    }

    @Test
    fun invalidLimitDraftRejectsBlankAndZeroWhileAllowingUncappedAll() {
        assertTrue(isInvalidBuilderLimitDraft("", uncapped = false))
        assertTrue(isInvalidBuilderLimitDraft("", uncapped = true))
        assertTrue(isInvalidBuilderLimitDraft("0", uncapped = false))
        assertTrue(isInvalidBuilderLimitDraft("000", uncapped = true))
        assertTrue(isInvalidBuilderLimitDraft("ALL", uncapped = false))
        assertFalse(isInvalidBuilderLimitDraft("ALL", uncapped = true))
        assertFalse(isInvalidBuilderLimitDraft("1", uncapped = false))
        assertFalse(isInvalidBuilderLimitDraft("500", uncapped = false))
    }
}

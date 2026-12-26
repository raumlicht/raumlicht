package de.soerface.raumlicht.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BannerDismissalTest {
    /** Runs the banner through [keys] (what it reports over time); [swipeAt]: indices where it is swiped away. Returns its visibility per step. */
    private fun run(keys: List<Any?>, swipeAt: Set<Int>): List<Boolean> {
        var dismissed: Any? = null
        return keys.mapIndexed { i, k ->
            dismissed = BannerDismissal.reconcile(dismissed, k)
            val shown = BannerDismissal.visible(dismissed, k)
            if (i in swipeAt && shown) dismissed = k
            shown
        }
    }

    @Test
    fun staysAwayWhileTheStateIsTheSame() {
        val a = setOf("a")
        assertEquals(listOf(true, false, false), run(listOf(a, a, a), swipeAt = setOf(0)))
    }

    @Test
    fun comesBackAfterTheDeviceReturnedAndWentOfflineAgain() {
        val a = setOf("a")
        assertEquals(listOf(true, false, false, true), run(listOf(a, a, null, a), swipeAt = setOf(0)))
    }

    @Test
    fun comesBackWhenAnotherDeviceGoesOffline() {
        assertEquals(listOf(true, true), run(listOf(setOf("a"), setOf("a", "b")), swipeAt = setOf(0)))
        // and going back to the first set without a gap does not hide it again
        assertEquals(listOf(true, true, true), run(listOf(setOf("a"), setOf("a", "b"), setOf("a")), swipeAt = setOf(0)))
    }

    @Test
    fun nothingToShow() {
        assertFalse(BannerDismissal.visible(null, null))
        assertNull(BannerDismissal.reconcile("x", null))
        assertTrue(BannerDismissal.visible(null, "x"))
    }
}

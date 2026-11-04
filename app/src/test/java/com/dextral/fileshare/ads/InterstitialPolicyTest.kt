package com.dextral.fileshare.ads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InterstitialPolicyTest {
    private val policy = InterstitialPolicy()

    @Test
    fun notBeforeSecondCompletedTransfer() {
        assertFalse(policy.canShow(completedTransfers = 1, lastShownMs = 0, nowMs = 1_000_000))
        assertTrue(policy.canShow(completedTransfers = 2, lastShownMs = 0, nowMs = 1_000_000))
    }

    @Test
    fun atMostOncePerThreeMinutes() {
        assertFalse(policy.canShow(5, lastShownMs = 1_000_000, nowMs = 1_000_000 + 179_000))
        assertTrue(policy.canShow(5, lastShownMs = 1_000_000, nowMs = 1_000_000 + 180_000))
    }
}

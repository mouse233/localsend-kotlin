package io.github.mouse233.localsendkotlin.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransferHistoryRetentionTest {
    @Test
    fun persistenceIsOffByDefaultAndUsesTheChosenDurationWhenEnabled() {
        val dayMillis = 86_400_000L
        val now = 40 * dayMillis
        assertNull(TransferHistoryRetention.DEFAULT.cutoff(now))
        assertNull(TransferHistoryRetention.fromHours(0).cutoff(now))
        assertEquals(33 * dayMillis, TransferHistoryRetention.fromHours(168).cutoff(now))
        assertEquals(now - 3_600_000L, TransferHistoryRetention.fromHours(1).cutoff(now))
        assertEquals(39 * dayMillis, TransferHistoryRetention.fromHours(24).cutoff(now))
        assertEquals(10 * dayMillis, TransferHistoryRetention.fromHours(720).cutoff(now))
    }

    @Test
    fun foreverPersistsWithoutExpiring() {
        val now = 40 * 86_400_000L
        val forever = TransferHistoryRetention.fromHours(-1)
        assertEquals(TransferHistoryRetention.FOREVER, forever)
        assertNull(forever.cutoff(now))
        assertNull(forever.durationMillis)
        assertEquals(true, forever.persist)
        assertEquals(false, TransferHistoryRetention.SERVICE_ONLY.persist)
        assertEquals(true, TransferHistoryRetention.ONE_DAY.persist)
    }
}

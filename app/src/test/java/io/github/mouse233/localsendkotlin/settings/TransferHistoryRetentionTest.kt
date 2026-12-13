package io.github.mouse233.localsendkotlin.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class TransferHistoryRetentionTest {
    @Test
    fun retainsOneWeekByDefaultAndUsesTheChosenDuration() {
        val dayMillis = 86_400_000L
        val now = 40 * dayMillis
        assertEquals(33 * dayMillis, TransferHistoryRetention.fromHours(-1).cutoff(now))
        assertEquals(now - 3_600_000L, TransferHistoryRetention.fromHours(1).cutoff(now))
        assertEquals(39 * dayMillis, TransferHistoryRetention.fromHours(24).cutoff(now))
        assertEquals(10 * dayMillis, TransferHistoryRetention.fromHours(720).cutoff(now))
    }
}

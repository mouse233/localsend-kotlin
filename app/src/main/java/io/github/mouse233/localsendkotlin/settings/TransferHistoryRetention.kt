package io.github.mouse233.localsendkotlin.settings

internal enum class TransferHistoryRetention(val hours: Long) {
    ONE_HOUR(1),
    ONE_DAY(24),
    ONE_WEEK(7 * 24),
    THIRTY_DAYS(30 * 24);

    val durationMillis: Long get() = hours * 60 * 60 * 1000

    fun cutoff(now: Long): Long = now - durationMillis

    companion object {
        val DEFAULT = ONE_WEEK

        fun fromHours(hours: Long): TransferHistoryRetention =
            entries.firstOrNull { it.hours == hours } ?: DEFAULT
    }
}

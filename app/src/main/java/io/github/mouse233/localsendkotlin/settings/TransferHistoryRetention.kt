package io.github.mouse233.localsendkotlin.settings

internal enum class TransferHistoryRetention(val hours: Long) {
    SERVICE_ONLY(0),
    ONE_HOUR(1),
    ONE_DAY(24),
    ONE_WEEK(7 * 24),
    THIRTY_DAYS(30 * 24),
    FOREVER(-1);

    // FOREVER has no expiry; SERVICE_ONLY never persists either.
    val durationMillis: Long? = if (hours <= 0L) null else hours * 60 * 60 * 1000

    val persist: Boolean get() = this != SERVICE_ONLY

    fun cutoff(now: Long): Long? = durationMillis?.let { now - it }

    companion object {
        val DEFAULT = SERVICE_ONLY

        fun fromHours(hours: Long): TransferHistoryRetention =
            entries.firstOrNull { it.hours == hours } ?: DEFAULT
    }
}

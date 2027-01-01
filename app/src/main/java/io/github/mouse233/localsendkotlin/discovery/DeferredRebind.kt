package io.github.mouse233.localsendkotlin.discovery

/**
 * Runs a request to rebind discovery, or holds it back while [isBusy] reports an incoming
 * transfer that stopping the listener would cancel, and runs it once that transfer is over.
 * Such a transfer ends by itself when its network is really gone, so the wait is bounded.
 */
internal class DeferredRebind(
    private val isBusy: () -> Boolean,
    private val rebind: (refresh: Boolean) -> Unit
) {
    @Volatile var isPending: Boolean = false
        private set
    private var refreshPending = false

    @Synchronized fun request(refresh: Boolean = false) {
        defer(refresh)
        resume()
    }

    // Also called by the discovery worker when a session started after request().
    @Synchronized fun defer(refresh: Boolean) {
        isPending = true
        refreshPending = refreshPending || refresh
    }

    @Synchronized fun resume() {
        if (!isPending || isBusy()) return
        isPending = false
        val refresh = refreshPending
        refreshPending = false
        rebind(refresh)
    }
}

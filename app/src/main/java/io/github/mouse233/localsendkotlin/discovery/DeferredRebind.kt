package io.github.mouse233.localsendkotlin.discovery

/**
 * Runs a request to rebind discovery, or holds it back while [isBusy] reports an incoming
 * transfer that stopping the listener would cancel, and runs it once that transfer is over.
 * Such a transfer ends by itself when its network is really gone, so the wait is bounded.
 */
internal class DeferredRebind(
    private val isBusy: () -> Boolean,
    private val rebind: () -> Unit
) {
    @Volatile var isPending: Boolean = false
        private set

    @Synchronized fun request() {
        if (isBusy()) isPending = true else rebind()
    }

    /** Runs the pending request, if there is one and nothing blocks it any more. */
    @Synchronized fun resume() {
        if (!isPending || isBusy()) return
        isPending = false
        rebind()
    }
}

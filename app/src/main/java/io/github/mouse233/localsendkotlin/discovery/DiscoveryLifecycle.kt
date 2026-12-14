package io.github.mouse233.localsendkotlin.discovery

import java.util.concurrent.Executor

/** Replaces a service's discovery instance on a shared serial worker. */
internal class DiscoveryLifecycle<T : Any>(
    private val worker: Executor,
    private val stop: (T) -> Unit
) {
    @Volatile private var closed = false

    @Volatile var current: T? = null
        private set

    fun restart(start: () -> T) {
        worker.execute {
            if (closed) return@execute
            stopCurrent()
            if (!closed) current = start()
        }
    }

    /**
     * Replaces the current instance only when [isOutdated] finds that its environment, such as
     * the available networks, has changed. An instance that is still up to date is left alone
     * with everything it owns, including transfers in progress.
     */
    fun restartWhen(isOutdated: (T) -> Boolean, start: () -> T) {
        worker.execute {
            if (closed) return@execute
            if (current?.let(isOutdated) == false) return@execute
            stopCurrent()
            if (!closed) current = start()
        }
    }

    fun close() {
        closed = true
        worker.execute(::stopCurrent)
    }

    private fun stopCurrent() {
        val instance = current ?: return
        current = null
        stop(instance)
    }
}

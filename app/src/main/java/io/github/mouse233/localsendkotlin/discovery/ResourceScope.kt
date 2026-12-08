package io.github.mouse233.localsendkotlin.discovery

/**
 * Owns the resources of one discovery run: HTTP servers, the incoming transfer manager,
 * multicast sockets and their threads, the Wi-Fi multicast lock and the process network
 * binding.
 *
 * Every resource is created through [open], which holds the same lock as [close]. Once
 * close() has returned, everything opened so far has been released and nothing more can be
 * opened. A run that is stopped while it is still starting therefore releases what it would
 * have created instead of leaking, for example, a server that keeps the LocalSend port bound.
 */
internal class ResourceScope(private val onReleaseError: (Exception) -> Unit = {}) {
    private val lock = Any()
    private val releases = ArrayList<() -> Unit>()
    @Volatile private var closed = false

    val isOpen: Boolean
        get() = !closed

    /**
     * Calls [create] and registers [release] for its result. Returns null without calling
     * [create] once the scope is closed; [create] may also return null when it made nothing
     * that needs releasing. If [create] throws, nothing is registered.
     */
    fun <T : Any> open(create: () -> T?, release: (T) -> Unit): T? {
        synchronized(lock) {
            if (closed) return null
            val resource = create() ?: return null
            releases += { release(resource) }
            return resource
        }
    }

    /** Releases every resource, newest first. Safe to call more than once and from any thread. */
    fun close() {
        val pending = synchronized(lock) {
            if (closed) return
            closed = true
            releases.asReversed().toList().also { releases.clear() }
        }
        for (release in pending) {
            try {
                release()
            } catch (exception: Exception) {
                // Keep releasing the rest; one failure must not leak the others.
                onReleaseError(exception)
            }
        }
    }
}

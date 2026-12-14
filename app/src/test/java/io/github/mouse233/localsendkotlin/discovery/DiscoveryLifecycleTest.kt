package io.github.mouse233.localsendkotlin.discovery

import java.util.ArrayDeque
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryLifecycleTest {
    @Test
    fun closeDefersStopAndReleasesThePortBeforeTheNextServiceStarts() {
        val queued = ArrayDeque<Runnable>()
        val worker = Executor { queued.addLast(it) }
        val events = mutableListOf<String>()
        val original = DiscoveryLifecycle<String>(worker) { events += "stop $it" }
        val replacement = DiscoveryLifecycle<String>(worker) { events += "stop $it" }
        original.restart { "original".also { events += "start $it" } }
        queued.removeFirst().run()

        original.close()
        replacement.restart { "replacement".also { events += "start $it" } }
        assertEquals(listOf("start original"), events)

        queued.removeFirst().run()
        queued.removeFirst().run()
        assertEquals(listOf("start original", "stop original", "start replacement"), events)
        assertNull(original.current)
        assertEquals("replacement", replacement.current)
    }

    @Test
    fun closeSkipsAnAlreadyQueuedRestart() {
        val queued = ArrayDeque<Runnable>()
        val lifecycle = DiscoveryLifecycle<String>(Executor { queued.addLast(it) }) {}
        lifecycle.restart { error("Destroyed service must not start discovery") }
        lifecycle.close()
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertNull(lifecycle.current)
    }

    @Test
    fun closeDuringStartupStillStopsTheInstanceBeingStarted() {
        val queued = ArrayDeque<Runnable>()
        val stopped = mutableListOf<String>()
        val lifecycle = DiscoveryLifecycle<String>(Executor { queued.addLast(it) }, stopped::add)
        lifecycle.restart {
            lifecycle.close()
            "starting"
        }
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertEquals(listOf("starting"), stopped)
        assertNull(lifecycle.current)
    }

    @Test
    fun restartWhenKeepsAnInstanceThatIsStillUpToDate() {
        val queued = ArrayDeque<Runnable>()
        val events = mutableListOf<String>()
        val lifecycle = DiscoveryLifecycle<String>(Executor { queued.addLast(it) }) { events += "stop $it" }
        lifecycle.restart { "first".also { events += "start $it" } }
        lifecycle.restartWhen({ false }) { "second".also { events += "start $it" } }
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertEquals(listOf("start first"), events)
        assertEquals("first", lifecycle.current)
    }

    @Test
    fun restartWhenReplacesAnOutdatedInstance() {
        val queued = ArrayDeque<Runnable>()
        val events = mutableListOf<String>()
        val lifecycle = DiscoveryLifecycle<String>(Executor { queued.addLast(it) }) { events += "stop $it" }
        lifecycle.restart { "first".also { events += "start $it" } }
        lifecycle.restartWhen({ it == "first" }) { "second".also { events += "start $it" } }
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertEquals(listOf("start first", "stop first", "start second"), events)
        assertEquals("second", lifecycle.current)
    }

    @Test
    fun restartWhenStartsWhenNothingIsRunning() {
        val queued = ArrayDeque<Runnable>()
        val stopped = mutableListOf<String>()
        val lifecycle = DiscoveryLifecycle<String>(Executor { queued.addLast(it) }, stopped::add)
        lifecycle.restartWhen({ true }) { "only" }
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertEquals("only", lifecycle.current)
        assertTrue(stopped.isEmpty())
    }

    @Test
    fun closeSkipsAQueuedConditionalRestart() {
        val queued = ArrayDeque<Runnable>()
        val lifecycle = DiscoveryLifecycle<String>(Executor { queued.addLast(it) }) {}
        lifecycle.restartWhen({ true }) { error("Destroyed service must not start discovery") }
        lifecycle.close()
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertNull(lifecycle.current)
    }
}

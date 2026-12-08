package io.github.mouse233.localsendkotlin.discovery

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceScopeTest {
    private val released = CopyOnWriteArrayList<String>()

    @Test
    fun closeReleasesEverythingNewestFirst() {
        val scope = ResourceScope()
        scope.open({ "lock" }) { released += it }
        scope.open({ "server" }) { released += it }
        scope.open({ "socket" }) { released += it }

        scope.close()

        assertEquals(listOf("socket", "server", "lock"), released)
        assertFalse(scope.isOpen)
    }

    @Test
    fun nothingIsCreatedAfterClose() {
        // A run that is stopped while starting must not bind a server afterwards.
        val scope = ResourceScope()
        scope.close()
        var created = false

        val resource = scope.open({ created = true; "server" }) { released += it }

        assertNull(resource)
        assertFalse(created)
        assertTrue(released.isEmpty())
    }

    @Test
    fun closeIsIdempotent() {
        val scope = ResourceScope()
        scope.open({ "server" }) { released += it }
        scope.close()
        scope.close()
        assertEquals(listOf("server"), released)
    }

    @Test
    fun nullResourceRegistersNothingAndKeepsScopeOpen() {
        val scope = ResourceScope()
        assertNull(scope.open({ null as String? }) { released += "unexpected" })
        assertTrue(scope.isOpen)
        scope.close()
        assertTrue(released.isEmpty())
    }

    @Test
    fun failedCreateRegistersNothing() {
        val scope = ResourceScope()
        try {
            scope.open<String>({ throw IllegalStateException("bind failed") }) { released += "unexpected" }
        } catch (_: IllegalStateException) {
            // Expected: the caller handles creation failures.
        }
        assertTrue(scope.isOpen)
        scope.close()
        assertTrue(released.isEmpty())
    }

    @Test
    fun oneFailingReleaseDoesNotLeakTheOthers() {
        val errors = CopyOnWriteArrayList<Exception>()
        val scope = ResourceScope { errors += it }
        scope.open({ "server" }) { released += it }
        scope.open({ "socket" }) { throw IllegalStateException("close failed") }

        scope.close()

        assertEquals(listOf("server"), released)
        assertEquals(1, errors.size)
    }

    @Test(timeout = 10_000)
    fun closeDuringCreateWaitsAndReleasesTheNewResource() {
        // The race behind the leaked servers: stop() runs while the discovery thread is still
        // binding a server. close() must wait for it and release it, not return early.
        val scope = ResourceScope()
        val creating = CountDownLatch(1)
        val finishCreate = CountDownLatch(1)
        val opened = AtomicReference<String?>()
        val starter = Thread {
            opened.set(scope.open({
                creating.countDown()
                finishCreate.await(5, TimeUnit.SECONDS)
                "server"
            }) { released += it })
        }
        starter.start()
        assertTrue(creating.await(5, TimeUnit.SECONDS))

        val closer = Thread { scope.close() }
        closer.start()
        awaitBlocked(closer)
        // close() is waiting for the create in progress; nothing has been released yet.
        assertTrue(released.isEmpty())

        finishCreate.countDown()
        starter.join(5_000)
        closer.join(5_000)

        assertEquals("server", opened.get())
        assertEquals(listOf("server"), released)
        assertFalse(scope.isOpen)
    }

    private fun awaitBlocked(thread: Thread) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (thread.state != Thread.State.BLOCKED) {
            check(System.nanoTime() < deadline) { "close() did not wait for the resource being created" }
            Thread.sleep(5)
        }
    }
}

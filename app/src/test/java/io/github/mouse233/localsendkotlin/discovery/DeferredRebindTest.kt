package io.github.mouse233.localsendkotlin.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeferredRebindTest {
    private var receivingFile = false
    private val rebinds = mutableListOf<String>()
    private val rebind = DeferredRebind({ receivingFile }) { rebinds += "rebind" }

    @Test
    fun runsAtOnceWhenNoFileIsBeingReceived() {
        rebind.request()
        assertEquals(listOf("rebind"), rebinds)
        assertFalse(rebind.isPending)
    }

    @Test
    fun waitsForTheFileAndRunsOnceItIsOver() {
        receivingFile = true
        rebind.request()
        assertEquals(emptyList<String>(), rebinds)
        assertTrue(rebind.isPending)

        receivingFile = false
        rebind.resume()
        assertEquals(listOf("rebind"), rebinds)
        assertFalse(rebind.isPending)
    }

    @Test
    fun keepsWaitingWhileAnotherFileIsStillBeingReceived() {
        receivingFile = true
        rebind.request()
        rebind.resume()
        assertTrue(rebind.isPending)
        assertEquals(emptyList<String>(), rebinds)
    }

    @Test
    fun severalRequestsWhileBusyLeadToOneRebind() {
        receivingFile = true
        rebind.request()
        rebind.request()
        receivingFile = false
        rebind.resume()
        rebind.resume()
        assertEquals(listOf("rebind"), rebinds)
    }

    @Test
    fun resumeWithoutARequestDoesNothing() {
        rebind.resume()
        assertEquals(emptyList<String>(), rebinds)
        assertFalse(rebind.isPending)
    }
}

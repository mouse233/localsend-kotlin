package io.github.mouse233.localsendkotlin.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkInterfaceCatalogTest {
    private val interfaces = listOf(
        LocalNetworkInterface("rmnet_data2", listOf("10.0.0.2"), emptyList()),
        LocalNetworkInterface("wlan0", listOf("192.168.1.2"), emptyList()),
        LocalNetworkInterface("tun0", listOf("10.8.0.2"), emptyList())
    )

    @Test
    fun resolveSelectionKeepsOnlyAvailableConfiguredInterfaces() {
        assertEquals(
            setOf("wlan0"),
            NetworkInterfaceCatalog.resolveSelection(
                interfaces,
                setOf("wlan0", "missing0"),
                fallbackNames = setOf("rmnet_data2")
            )
        )
    }

    @Test
    fun resolveSelectionUsesFallbackWhenNothingWasConfigured() {
        assertEquals(
            setOf("rmnet_data2", "tun0"),
            NetworkInterfaceCatalog.resolveSelection(
                interfaces,
                configuredNames = null,
                fallbackNames = setOf("rmnet_data2", "tun0")
            )
        )
    }

    @Test
    fun sameBindingIgnoresTheEnumerationOrder() {
        assertTrue(NetworkInterfaceCatalog.sameBinding(interfaces, interfaces.reversed()))
        val wlan = LocalNetworkInterface("wlan0", listOf("fe80::1%wlan0", "192.168.1.2"), emptyList())
        assertTrue(NetworkInterfaceCatalog.sameBinding(listOf(wlan), listOf(wlan.copy(addresses = wlan.addresses.reversed()))))
    }

    @Test
    fun sameBindingDetectsJoinedAndLeftInterfaces() {
        // Mobile data only, then Wi-Fi: the selection of issue #71.
        assertTrue(NetworkInterfaceCatalog.sameBinding(listOf(interfaces[0]), listOf(interfaces[0])))
        assertFalse(NetworkInterfaceCatalog.sameBinding(listOf(interfaces[0]), listOf(interfaces[1])))
        assertFalse(NetworkInterfaceCatalog.sameBinding(interfaces, interfaces.drop(1)))
    }

    @Test
    fun sameBindingDetectsChangedAddresses() {
        val before = listOf(LocalNetworkInterface("wlan0", listOf("192.168.1.2"), emptyList()))
        val renewed = listOf(LocalNetworkInterface("wlan0", listOf("192.168.1.3"), emptyList()))
        val withIpv6 = listOf(LocalNetworkInterface("wlan0", listOf("192.168.1.2", "fe80::1%wlan0"), emptyList()))
        assertFalse(NetworkInterfaceCatalog.sameBinding(before, renewed))
        assertFalse(NetworkInterfaceCatalog.sameBinding(before, withIpv6))
        assertFalse(NetworkInterfaceCatalog.sameBinding(before, emptyList()))
    }
}

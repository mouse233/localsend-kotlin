package io.github.mouse233.localsendkotlin.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.StringRes
import io.github.mouse233.localsendkotlin.R
import io.github.mouse233.localsendkotlin.model.DeviceInfo
import io.github.mouse233.localsendkotlin.model.DeviceInfoPayload
import io.github.mouse233.localsendkotlin.model.FavoriteDevice
import io.github.mouse233.localsendkotlin.model.RegisterResponse
import io.github.mouse233.localsendkotlin.model.RemoteDevice
import io.github.mouse233.localsendkotlin.protocol.LocalSendProtocol
import io.github.mouse233.localsendkotlin.protocol.localSendJson
import io.github.mouse233.localsendkotlin.security.TlsIdentity
import io.github.mouse233.localsendkotlin.server.LocalSendServer
import io.github.mouse233.localsendkotlin.settings.AppLocale
import io.github.mouse233.localsendkotlin.settings.AppSettings
import io.github.mouse233.localsendkotlin.transfer.IncomingTransferManager
import io.github.mouse233.localsendkotlin.transfer.UploadClient
import java.io.IOException
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HostnameVerifier
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/** Foreground implementation of LocalSend v2 UDP multicast discovery. */
internal class DiscoveryManager(
    context: Context,
    private val listener: DiscoveryListener,
    verifiedHttpsFingerprints: VerifiedHttpsFingerprints
) {

    private val appContext = context.applicationContext
    private fun text(@StringRes resource: Int, vararg arguments: Any): String = AppLocale.text(appContext, resource, *arguments)
    private val identity = LocalIdentity(appContext)
    private val settings = AppSettings(appContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val devices = DiscoveredDevices(
        verifiedHttpsFingerprints,
        httpsFavoriteFingerprints = settings::httpsFavoriteFingerprints,
        onChanged = { snapshot ->
            val scope = runScope
            mainHandler.post {
                if (scope != null && runScope === scope && scope.isOpen) listener.onDevicesChanged(snapshot)
            }
        }
    )
    private val running = AtomicBoolean(false)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .writeTimeout(3, TimeUnit.SECONDS)
        .build()
    private fun createHttpsClient(expectedFingerprint: String? = null): OkHttpClient = identity.tlsIdentity.createSslContext(expectedFingerprint).let { sslContext ->
        OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, identity.tlsIdentity.trustManagerFor(expectedFingerprint))
            .hostnameVerifier(HostnameVerifier { _, _ -> true })
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .writeTimeout(3, TimeUnit.SECONDS)
            .build()
    }

    @Volatile private var executor: ExecutorService? = null
    @Volatile private var legacyScanExecutor: ExecutorService? = null
    /** Sockets used to send announcements; owned and closed by the current [runScope]. */
    @Volatile private var multicastSockets: List<MulticastSocket> = emptyList()
    @Volatile private var incomingTransfers: IncomingTransferManager? = null
    /** Resources of the current run. Replaced on every [start], closed by [stop]. */
    @Volatile private var runScope: ResourceScope? = null
    /**
     * Interfaces that [start] resolved for this run, which its servers and sockets are bound
     * to. Null for a manager that was never started, such as while the server is disabled.
     */
    @Volatile var selection: List<LocalNetworkInterface>? = null
        private set
    /** Serializes [start] and [stop] with each other and with a run ending on its own. */
    private val lifecycleLock = Any()

    /**
     * Binds a run to the interfaces that exist now. Call off the main thread: enumerating them
     * does I/O.
     */
    fun start() {
        // Resolved before the lock is taken so that stop() never waits for the enumeration.
        val interfaces = selectedInterfaces()
        synchronized(lifecycleLock) {
            if (!running.compareAndSet(false, true)) return
            selection = interfaces
            val scope = ResourceScope { exception -> Log.w(TAG, "Unable to release a discovery resource", exception) }
            runScope = scope
            val worker = Executors.newFixedThreadPool(2)
            executor = worker
            legacyScanExecutor = Executors.newFixedThreadPool(LEGACY_SCAN_PARALLELISM)
            worker.execute { runDiscovery(scope) }
        }
    }

    fun announce() {
        executor?.execute {
            if (running.get()) sendAnnouncement(announce = true)
        }
    }

    /** Clear the current peer snapshot before asking the network for fresh announcements. */
    fun refresh() {
        devices.clear()
        announce()
    }

    /**
     * Whether the interfaces to listen on changed since [start] resolved them, for example
     * after the device joined or left a network. False for a manager that was never started.
     * Call off the main thread: enumerating the interfaces does I/O.
     */
    fun isSelectionOutdated(): Boolean =
        selection?.let { !running.get() || !NetworkInterfaceCatalog.sameBinding(it, selectedInterfaces()) } ?: false

    /**
     * Stops discovery. When this returns, the run's servers, sockets, threads, multicast lock
     * and network binding are released, even if the run is still starting: anything it tries
     * to create afterwards is refused. Callers such as TransferService.restartNetwork rely on
     * this to rebind the port straight away.
     */
    fun stop() = stopRun(null)

    /** Stops the current run; with [scope], only if that run is still the current one. */
    private fun stopRun(scope: ResourceScope?) {
        synchronized(lifecycleLock) {
            val current = runScope
            if (scope != null && current !== scope) return
            if (!running.compareAndSet(true, false)) return
            runScope = null
            current?.close()
            multicastSockets = emptyList()
            executor?.shutdownNow()
            executor = null
            legacyScanExecutor?.shutdownNow()
            legacyScanExecutor = null
        }
    }

    private fun runDiscovery(scope: ResourceScope) {
        try {
            scope.open(::acquireMulticastLock) { lock -> if (lock.isHeld) lock.release() }
            if (!scope.isOpen) return
            val selectedInterfaces = selection ?: return
            if (selectedInterfaces.isEmpty()) {
                throw IOException(text(R.string.discovery_no_interface))
            }
            val transferManager = IncomingTransferManager(
                appContext,
                onTransferRequested = { request, decide ->
                    mainHandler.post {
                        if (scope.isOpen) listener.onIncomingTransferRequest(request, decide)
                    }
                },
                onSessionPrepared = { sessionId, request ->
                    mainHandler.post { listener.onIncomingSessionPrepared(sessionId, request) }
                },
                onTransferCancelRequested = { info, address, sessionId ->
                    cancelRemoteTransfer(info.protocol, address, info.port, info.fingerprint, sessionId)
                },
                onFileProgress = { sessionId, fileId, fileName, received, total ->
                    mainHandler.post { listener.onFileReceiveProgress(sessionId, fileId, fileName, received, total) }
                },
                onFileReceiveCancelled = { sessionId, fileId, fileName, sessionComplete ->
                    mainHandler.post { listener.onFileReceiveCancelled(sessionId, fileId, fileName, sessionComplete) }
                },
                onFileReceiveFailed = { sessionId, fileId, fileName, sessionComplete ->
                    mainHandler.post { listener.onFileReceiveFailed(sessionId, fileId, fileName, sessionComplete) }
                },
                onFileReceived = { sessionId, fileId, file, sessionComplete, senderAlias ->
                    mainHandler.post { listener.onFileReceived(sessionId, fileId, file, sessionComplete, senderAlias) }
                }
            )
            // Through the scope so that a run stopped while starting cannot replace the
            // manager of a later run on this instance. Released after the servers (scopes
            // release newest first): discards partially received files and stops the
            // manager's idle-session sweeper.
            scope.open({ transferManager.also { incomingTransfers = it } }) { manager ->
                if (incomingTransfers === manager) incomingTransfers = null
                manager.close()
            } ?: run {
                // Already stopped: the manager's sweeper thread started in its constructor.
                transferManager.close()
                return
            }
            // Load (on first launch: generate) the TLS identity before any server is opened;
            // key generation can take seconds on old devices and must not hold the scope lock.
            val tlsIdentity = identity.tlsIdentity
            val serverEncryptionEnabled = settings.encryptionEnabled()
            var startedServers = 0
            for (address in selectedInterfaces.flatMap { it.addresses }) {
                var localServer: LocalSendServer? = null
                try {
                    val server = LocalSendServer(
                        tlsIdentity,
                        identity::deviceInfo,
                        { device, remoteAddress ->
                            // With encryption on, LocalSendServer has already matched the
                            // fingerprint to the peer's TLS client certificate.
                            if (serverEncryptionEnabled) devices.markVerifiedHttps(device.fingerprint)
                            registerDevice(device, remoteAddress)
                        },
                        transferManager,
                        settings.port(),
                        serverEncryptionEnabled,
                        bindAddress = address,
                        receivePin = settings::receivePin,
                        onTransferCancelled = UploadClient::cancel
                    )
                    localServer = server
                    scope.open({ server.also { it.start(SOCKET_READ_TIMEOUT_MS, false) } }) { it.stop() } ?: return
                    startedServers++
                    Log.i(TAG, "Listening for LocalSend HTTP on $address:${settings.port()}")
                } catch (exception: Exception) {
                    // A failed bind leaves NanoHTTPD's server socket open.
                    localServer?.stop()
                    Log.w(TAG, "Unable to listen on $address:${settings.port()}", exception)
                }
            }
            if (startedServers == 0) throw IOException(text(R.string.discovery_listen_failed))

            val transports = selectedInterfaces.mapNotNull { createTransport(it) }
            scope.open({ if (bindProcessToNetwork(transports)) Unit else null }) {
                // setProcessDefaultNetwork is the API 21-compatible counterpart to socket binding.
                ConnectivityManager.setProcessDefaultNetwork(null)
            }
            val sockets = ArrayList<MulticastSocket>()
            for (transport in transports) {
                try {
                    // Publish inside open() so that stop(), which clears the list after closing
                    // the scope, always leaves it empty.
                    scope.open({
                        createMulticastSocket(transport).also { socket ->
                            sockets += socket
                            multicastSockets = sockets.toList()
                        }
                    }) { it.close() } ?: return
                    Log.i(TAG, "Listening for LocalSend discovery on ${transport.interfaceInfo.name}")
                } catch (exception: Exception) {
                    Log.w(TAG, "Unable to listen for multicast on ${transport.interfaceInfo.name}", exception)
                }
            }
            val receiveExecutor = scope.open({ Executors.newFixedThreadPool(sockets.size.coerceAtLeast(1)) }) {
                it.shutdownNow()
            } ?: return
            sockets.forEach { socket -> receiveExecutor.execute { receiveAnnouncements(socket, scope) } }
            sendAnnouncement(announce = true)
            scheduleMulticastRetries()
            scheduleStagedDiscovery()
            while (scope.isOpen) {
                try {
                    Thread.sleep(500L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        } catch (exception: Exception) {
            Log.e(TAG, "Unable to start LocalSend discovery", exception)
            // A failure caused by stop() closing things under a starting run is not an error.
            if (scope.isOpen) {
                reportError(text(R.string.discovery_start_failed, exception.message ?: text(R.string.discovery_network_error)))
            }
        } finally {
            // Stop only if this is still the current run, then make sure everything this run
            // opened is released even if a later start() replaced it.
            stopRun(scope)
            scope.close()
        }
    }

    fun reserveForRebind(onBusy: () -> Unit): Boolean =
        incomingTransfers?.reserveForRebind(onBusy) ?: true

    fun cancelIncomingTransfer(): Boolean = incomingTransfers?.cancelCurrent() == true

    fun cancelIncomingTransfer(sessionId: String): Boolean = incomingTransfers?.cancelSession(sessionId) == true

    fun cancelIncomingFile(sessionId: String, fileId: String): Boolean = incomingTransfers?.cancelFile(sessionId, fileId) == true

    private fun cancelRemoteTransfer(protocol: String, address: String, port: Int, fingerprint: String, sessionId: String) {
        try {
            val url = "$protocol://$address:$port${LocalSendProtocol.CANCEL_PATH}?sessionId=$sessionId"
            val request = Request.Builder().url(url).post(ByteArray(0).toRequestBody()).build()
            (if (protocol == "https") createHttpsClient(fingerprint) else httpClient).newCall(request).execute().use { }
        } catch (_: Exception) { }
    }

    private fun receiveAnnouncements(multicastSocket: MulticastSocket, scope: ResourceScope) {
        val buffer = ByteArray(MAX_PACKET_SIZE)
        while (scope.isOpen) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                multicastSocket.receive(packet)
                val message = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                val device = localSendJson.decodeFromString<DeviceInfoPayload?>(message)?.toDeviceInfo() ?: continue
                processAnnouncement(device, packet.address.hostAddress ?: continue)
            } catch (exception: IOException) {
                if (scope.isOpen) reportError(text(R.string.discovery_connection_lost))
                return
            } catch (exception: Exception) {
                // Ignore malformed packets from unrelated services on the multicast address.
            }
        }
    }

    private fun processAnnouncement(device: DeviceInfo, address: String) {
        if (!registerDevice(device, address)) return
        if (device.announce == true && !sendRegisterRequest(device, address)) {
            sendAnnouncement(announce = false)
        }
    }

    private fun sendRegisterRequest(device: DeviceInfo, address: String): Boolean {
        val expectedFingerprint = device.fingerprint.takeIf { device.protocol == "https" }
        val result = postRegistration(address, device.port, device.protocol, expectedFingerprint) ?: return false
        // The verified address can replace any HTTP entry removed during registration.
        if (result.peerFingerprint != null) registerDevice(device, address)
        return true
    }

    private fun postRegistration(address: String, port: Int, protocol: String, expectedFingerprint: String? = null): RegistrationResult? {
        val requestBody = localSendJson.encodeToString(identity.deviceInfo()).toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url("$protocol://$address:$port${LocalSendProtocol.REGISTER_PATH}")
            .post(requestBody)
            .build()
        return try {
            val client = if (protocol == "https") createHttpsClient(expectedFingerprint) else httpClient
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val peerFingerprint = if (protocol == "https") {
                    response.handshake?.peerCertificates?.firstOrNull()?.let(TlsIdentity::certificateFingerprint)
                } else null
                if (expectedFingerprint != null && !expectedFingerprint.equals(peerFingerprint, ignoreCase = true)) return null
                peerFingerprint?.let(devices::markVerifiedHttps)
                RegistrationResult(localSendJson.decodeFromString<RegisterResponse>(response.body.string()), peerFingerprint)
            }
        } catch (exception: Exception) {
            null
        }
    }

    /**
     * Mirrors LocalSend's staged discovery: probe known favorite endpoints first,
     * then fall back to a subnet scan only when none of them answered.
     */
    private fun scheduleStagedDiscovery() {
        legacyScanExecutor?.execute {
            try {
                val favoriteFutures = settings.favoriteDevices().mapNotNull { favorite ->
                    legacyScanExecutor?.submit { probeFavorite(favorite) }
                }
                favoriteFutures.forEach { future ->
                    try {
                        future.get()
                    } catch (_: Exception) {
                        // An unavailable favorite must not prevent other discovery stages.
                    }
                }
                Thread.sleep(LEGACY_SCAN_DELAY_MS)
                if (running.get() && devices.isEmpty()) scanLocalNetwork()
            } catch (exception: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private fun probeFavorite(favorite: FavoriteDevice) {
        if (!running.get()) return
        val response = postRegistration(favorite.address, favorite.port, favorite.protocol) ?: return
        val alias = response.body.alias ?: return
        val version = response.body.version ?: return
        val fingerprint = response.peerFingerprint ?: response.body.fingerprint ?: return
        registerDevice(
            DeviceInfo(
                alias = alias,
                version = version,
                deviceModel = response.body.deviceModel,
                deviceType = response.body.deviceType,
                fingerprint = fingerprint,
                port = favorite.port,
                protocol = favorite.protocol,
                download = response.body.download
            ),
            favorite.address
        )
    }

    /**
     * Match LocalSend's startup announcement burst: immediately (at startup), then after
     * roughly 500 ms and 2 s. This avoids missing peers that are still joining the group.
     */
    private fun scheduleMulticastRetries() {
        executor?.execute {
            for (delay in MULTICAST_RETRY_DELAYS_MS) {
                try {
                    Thread.sleep(delay)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return@execute
                }
                if (!running.get() || !devices.isEmpty()) return@execute
                Log.d(TAG, "Retrying LocalSend multicast announcement")
                sendAnnouncement(announce = true)
            }
        }
    }

    /** HTTP legacy-mode fallback for selected interfaces that suppress multicast packets. */
    private fun scanLocalNetwork() {
        val selectedInterfaces = selectedInterfaces()
        if (selectedInterfaces.isEmpty()) {
            reportError(text(R.string.discovery_no_interface))
            return
        }
        selectedInterfaces.flatMap { it.ipv4Addresses }.forEach { localAddress ->
            val effectivePrefix = maxOf(localAddress.prefixLength, MINIMUM_SCAN_PREFIX)
            val hostBits = 32 - effectivePrefix
            if (hostBits <= 1) return@forEach
            val networkAddress = ipv4ToInt(localAddress.address) and (-1 shl hostBits)
            val addressCount = 1 shl hostBits
            Log.i(TAG, "Starting HTTP legacy scan on ${localAddress.address.hostAddress} with ${addressCount - 2} hosts")
            orderedHostOffsets(networkAddress, addressCount, localAddress.address).forEach { offset ->
                legacyScanExecutor?.execute { scanAddress(intToIpv4(networkAddress + offset)) }
            }
        }
    }

    /** DHCP leases are usually adjacent, so check Wi-Fi neighbours before the rest of the subnet. */
    private fun orderedHostOffsets(networkAddress: Int, addressCount: Int, localAddress: Inet4Address): List<Int> {
        val localOffset = ipv4ToInt(localAddress) - networkAddress
        val offsets = ArrayList<Int>(addressCount - 2)
        for (distance in 1 until addressCount) {
            val lower = localOffset - distance
            if (lower > 0) offsets += lower
            val upper = localOffset + distance
            if (upper < addressCount - 1) offsets += upper
        }
        return offsets
    }

    private fun scanAddress(address: String) {
        if (!running.get()) return
        val response = postRegistration(address, settings.port(), if (settings.encryptionEnabled()) "https" else "http") ?: return
        val alias = response.body.alias ?: return
        val version = response.body.version ?: return
        val fingerprint = response.peerFingerprint ?: response.body.fingerprint ?: return
        registerDevice(
            DeviceInfo(
                alias = alias,
                version = version,
                deviceModel = response.body.deviceModel,
                deviceType = response.body.deviceType,
                fingerprint = fingerprint,
                port = settings.port(),
                protocol = if (settings.encryptionEnabled()) "https" else "http",
                download = response.body.download
            ),
            address
        )
    }

    private fun sendAnnouncement(announce: Boolean) {
        if (multicastSockets.isEmpty()) return
        val message = localSendJson.encodeToString(identity.deviceInfo().copy(announce = announce))
        val data = message.toByteArray(Charsets.UTF_8)
        multicastSockets.forEach { multicastSocket ->
            try {
                multicastSocket.send(
                    DatagramPacket(
                        data,
                        data.size,
                        InetAddress.getByName(settings.multicastAddress()),
                        settings.port()
                    )
                )
                Log.d(TAG, "Sent LocalSend multicast announcement on ${multicastSocket.networkInterface.name}")
            } catch (exception: IOException) {
                Log.w(TAG, "Unable to send device announcement on ${multicastSocket.networkInterface.name}", exception)
            }
        }
    }

    private fun registerDevice(device: DeviceInfo, address: String): Boolean {
        if (!isCompatible(device) || device.fingerprint == identity.deviceInfo().fingerprint) return false
        val accepted = devices.register(
            RemoteDevice(
                alias = device.alias,
                deviceModel = device.deviceModel,
                deviceType = device.deviceType,
                fingerprint = device.fingerprint,
                address = address,
                port = device.port,
                protocol = device.protocol,
                downloadEnabled = device.download
            )
        )
        if (!accepted) Log.w(TAG, "Ignoring plain-HTTP announcement from $address that claims a known HTTPS identity")
        return accepted
    }

    private fun isCompatible(device: DeviceInfo): Boolean =
        device.version.substringBefore('.') == LocalSendProtocol.VERSION.substringBefore('.') &&
            device.port in 1..65535 &&
            device.protocol in SUPPORTED_PROTOCOLS

    private fun reportError(message: String) {
        mainHandler.post { listener.onDiscoveryError(message) }
    }

    private fun acquireMulticastLock(): WifiManager.MulticastLock? {
        val wifiManager = appContext.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
        return wifiManager.createMulticastLock("localsend-discovery").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    /** Creates one IPv4 multicast socket for a selected interface. */
    @Throws(IOException::class)
    private fun createMulticastSocket(transport: InterfaceTransport): MulticastSocket {
        val group = InetAddress.getByName(settings.multicastAddress())
        val socket = MulticastSocket(null)
        try {
            return configureMulticastSocket(socket, transport, group)
        } catch (exception: Exception) {
            // Do not leak a half-configured socket that may already hold the port.
            socket.close()
            throw exception
        }
    }

    private fun configureMulticastSocket(socket: MulticastSocket, transport: InterfaceTransport, group: InetAddress): MulticastSocket {
        return socket.apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                transport.network?.bindSocket(this)
            }
            reuseAddress = true
            bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), settings.port()))
            networkInterface = transport.networkInterface
            timeToLive = 1
            loopbackMode = false
            joinGroup(
                InetSocketAddress(group, settings.port()),
                transport.networkInterface
            )
        }
    }

    private fun selectedInterfaces(): List<LocalNetworkInterface> {
        val available = NetworkInterfaceCatalog.list()
        val selected = NetworkInterfaceCatalog.resolveSelection(
            available,
            settings.networkInterfaceSelection(),
            NetworkInterfaceCatalog.defaultSelection(appContext, available)
        )
        val connectivity = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return emptyList()
        // A replacement Wi-Fi network can reuse both the interface name and IP.
        // Remember the very Network we will bind the multicast socket to.
        val networks = connectivity.allNetworks
        return available.filter { it.name in selected }.map { info ->
            val network = networks.firstOrNull { connectivity.getLinkProperties(it)?.interfaceName == info.name }
            info.copy(network = network)
        }
    }

    private fun createTransport(interfaceInfo: LocalNetworkInterface): InterfaceTransport? {
        val networkInterface = NetworkInterface.getByName(interfaceInfo.name) ?: return null
        if (!networkInterface.isUp || !networkInterface.supportsMulticast()) return null
        return InterfaceTransport(interfaceInfo, interfaceInfo.network, networkInterface)
    }

    /** Binds the process to the only selected network on Android 5.0; returns true if it did. */
    private fun bindProcessToNetwork(transports: List<InterfaceTransport>): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1 || transports.size != 1) return false
        val network = transports.first().network ?: return false
        if (!ConnectivityManager.setProcessDefaultNetwork(network)) {
            throw IOException(text(R.string.discovery_bind_failed))
        }
        return true
    }

    private fun ipv4ToInt(address: Inet4Address): Int {
        val bytes = address.address
        return ((bytes[0].toInt() and 0xff) shl 24) or
            ((bytes[1].toInt() and 0xff) shl 16) or
            ((bytes[2].toInt() and 0xff) shl 8) or
            (bytes[3].toInt() and 0xff)
    }

    private fun intToIpv4(value: Int): String = listOf(
        value ushr 24,
        (value ushr 16) and 0xff,
        (value ushr 8) and 0xff,
        value and 0xff
    ).joinToString(".")

    private companion object {
        const val TAG = "LocalSendDiscovery"
        const val MAX_PACKET_SIZE = 8 * 1024
        const val SOCKET_READ_TIMEOUT_MS = 60_000
        // The HTTP legacy scan is a fallback and must not race the multicast announcement burst.
        const val LEGACY_SCAN_DELAY_MS = 2_500L
        const val LEGACY_SCAN_PARALLELISM = 24
        val MULTICAST_RETRY_DELAYS_MS = longArrayOf(500L, 1_500L)
        const val MINIMUM_SCAN_PREFIX = 24
        val JSON_MEDIA_TYPE: MediaType = "application/json; charset=utf-8".toMediaType()
        val SUPPORTED_PROTOCOLS = setOf("http", "https")
    }

    private data class InterfaceTransport(
        val interfaceInfo: LocalNetworkInterface,
        val network: Network?,
        val networkInterface: NetworkInterface
    )

    private data class RegistrationResult(
        val body: RegisterResponse,
        val peerFingerprint: String?
    )
}

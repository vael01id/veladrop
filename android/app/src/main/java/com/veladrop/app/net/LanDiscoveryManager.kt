package com.veladrop.app.net

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import com.veladrop.app.data.VelaConfig
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.protocol.DiscoveryBeacon
import com.veladrop.app.protocol.ProtocolConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-config UDP LAN Auto-Discovery (port 3105):
 * Combines Wi-Fi broadcast, multicast (239.255.42.99 on wlan0), automatic unicast reply,
 * and a fast /24 subnet unicast sweep so devices discover each other in <200ms even on
 * routers/APs that drop Wi-Fi broadcast or multicast frames.
 */
class LanDiscoveryManager(
    private val context: Context,
    private val config: VelaConfig,
    private val scope: CoroutineScope,
    private val certFingerprintProvider: () -> String = { "" },
    private val guestStatusProvider: () -> Pair<Boolean, Int> = { false to 0 },
    private val onPeersChanged: (List<DeviceRecord>) -> Unit,
) {
    private val json = ProtocolConstants.json
    private val peers = ConcurrentHashMap<String, DeviceRecord>()
    private val lastUnicastReply = ConcurrentHashMap<String, Long>()
    private val sweepRunning = AtomicBoolean(false)
    @Volatile private var socket: MulticastSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var listenJob: Job? = null
    private var beaconJob: Job? = null

    fun start() {
        if (listenJob?.isActive == true) return
        acquireMulticastLock()

        listenJob = scope.launch(Dispatchers.IO) {
            try {
                val ms = MulticastSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(ProtocolConstants.DISCOVERY_UDP_PORT))
                    timeToLive = 2
                }
                runCatching {
                    val group = InetSocketAddress(
                        InetAddress.getByName(ProtocolConstants.DISCOVERY_MULTICAST_ADDR),
                        ProtocolConstants.DISCOVERY_UDP_PORT,
                    )
                    val wlanIface = findWifiInterface()
                    if (wlanIface != null) {
                        ms.joinGroup(group, wlanIface)
                    } else {
                        @Suppress("DEPRECATION")
                        ms.joinGroup(InetAddress.getByName(ProtocolConstants.DISCOVERY_MULTICAST_ADDR))
                    }
                }
                socket = ms
                Log.i(TAG, "LAN UDP discovery listening on :${ProtocolConstants.DISCOVERY_UDP_PORT}")

                scanNow()

                val buf = ByteArray(2048)
                while (isActive && !ms.isClosed) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        ms.receive(packet)
                        val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                        val remoteIp = packet.address?.hostAddress.orEmpty()
                        handlePacket(text, remoteIp)
                    } catch (_: Exception) {
                        if (ms.isClosed) break
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "UDP discovery bind warning: ${e.message}")
            }
        }

        beaconJob = scope.launch(Dispatchers.IO) {
            var tick = 0
            while (isActive) {
                delay(2200L)
                tick++
                sendPacket("vela_beacon")
                for (dev in peers.values) {
                    if (dev.lanIp.isNotBlank()) {
                        sendPacket("vela_beacon", dev.lanIp)
                    }
                }
                pruneStalePeers()
                if (peers.isEmpty() && tick % 5 == 0) {
                    sweepLocalSubnet()
                }
            }
        }
    }

    fun scanNow() {
        scope.launch(Dispatchers.IO) {
            sendPacket("vela_probe")
            sendPacket("vela_beacon")
            sweepLocalSubnet()
        }
    }

    fun stop() {
        beaconJob?.cancel()
        beaconJob = null
        listenJob?.cancel()
        listenJob = null
        runCatching { socket?.close() }
        socket = null
        releaseMulticastLock()
        peers.clear()
        lastUnicastReply.clear()
    }

    private fun findWifiInterface(): NetworkInterface? = runCatching {
        val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
        while (ifaces.hasMoreElements()) {
            val nif = ifaces.nextElement()
            if (nif.isUp && !nif.isLoopback && nif.name.lowercase(Locale.US).startsWith("wlan")) {
                return nif
            }
        }
        null
    }.getOrNull()

    private fun acquireMulticastLock() {
        runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lock = wm?.createMulticastLock("vela_lan_discovery")?.apply {
                setReferenceCounted(false)
                acquire()
            }
            multicastLock = lock
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        }
        multicastLock = null
    }

    private fun buildBeaconBytes(type: String): ByteArray {
        val (guestActive, guestSec) = guestStatusProvider()
        val beacon = DiscoveryBeacon(
            type = type,
            deviceId = config.deviceId,
            name = config.deviceName,
            kind = config.deviceKind,
            lanIp = NetworkUtils.detectLanIp(),
            tailscaleIp = NetworkUtils.detectTailscaleIp(),
            httpPort = config.httpPort,
            httpsPort = config.httpsPort,
            certFingerprint = certFingerprintProvider(),
            guestMode = guestActive,
            guestExpiresInSec = guestSec,
            accentColor = config.accentColor,
            ts = System.currentTimeMillis(),
        )
        return json.encodeToString(beacon).toByteArray(Charsets.UTF_8)
    }

    private fun computeBroadcastAddresses(): Set<InetAddress> {
        val out = linkedSetOf<InetAddress>()
        runCatching { out += InetAddress.getByName("255.255.255.255") }
        runCatching { out += InetAddress.getByName(ProtocolConstants.DISCOVERY_MULTICAST_ADDR) }
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return out
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                for (ia in iface.interfaceAddresses) {
                    val bcast = ia.broadcast
                    if (bcast is Inet4Address) {
                        out += bcast
                    }
                }
            }
        }
        return out
    }

    fun probeDirectIp(ip: String) {
        if (!NetworkUtils.isValidIpv4(ip)) return
        scope.launch(Dispatchers.IO) {
            sendPacket("vela_probe", ip)
            delay(180L)
            sendPacket("vela_beacon", ip)
        }
    }

    fun upsertDirectPeer(record: DeviceRecord) {
        if (record.deviceId.isBlank() || record.deviceId == config.deviceId) return
        peers[record.deviceId] = record.copy(
            online = true,
            lastSeen = System.currentTimeMillis(),
        )
        onPeersChanged(peers.values.toList())
    }

    private fun sendPacket(type: String, unicastIp: String? = null) {
        val sock = socket ?: return
        if (sock.isClosed) return
        val bytes = buildBeaconBytes(type)
        val targets = if (!unicastIp.isNullOrBlank()) {
            listOfNotNull(runCatching { InetAddress.getByName(unicastIp) }.getOrNull())
        } else {
            computeBroadcastAddresses().toList()
        }
        for (addr in targets) {
            runCatching {
                sock.send(DatagramPacket(bytes, bytes.size, addr, ProtocolConstants.DISCOVERY_UDP_PORT))
            }
        }
    }

    private suspend fun sweepLocalSubnet() {
        val sock = socket ?: return
        if (sock.isClosed || !sweepRunning.compareAndSet(false, true)) return
        try {
            val lanIp = NetworkUtils.detectLanIp()
            val parts = lanIp.split('.')
            if (parts.size != 4) return
            val prefix = "${parts[0]}.${parts[1]}.${parts[2]}."
            val selfOctet = parts[3].toIntOrNull() ?: -1
            val bytes = buildBeaconBytes("vela_probe")

            for (i in 1..254) {
                if (sock.isClosed) break
                if (i == selfOctet) continue
                runCatching {
                    val addr = InetAddress.getByName("$prefix$i")
                    sock.send(DatagramPacket(bytes, bytes.size, addr, ProtocolConstants.DISCOVERY_UDP_PORT))
                }
                if (i % 32 == 0) delay(10L)
            }
        } finally {
            sweepRunning.set(false)
        }
    }

    private fun handlePacket(raw: String, remoteIp: String) {
        val msg = runCatching { json.decodeFromString<DiscoveryBeacon>(raw) }.getOrNull() ?: return
        if (msg.type != "vela_beacon" && msg.type != "vela_probe") return
        if (msg.deviceId.isBlank() || msg.deviceId == config.deviceId) return
        if (msg.httpPort <= 0) return

        val resolvedLan = msg.lanIp.takeIf { it.isNotBlank() && it != "0.0.0.0" } ?: remoteIp
        if (resolvedLan.isBlank()) return

        val prev = peers[msg.deviceId]
        val now = System.currentTimeMillis()
        val rec = DeviceRecord(
            deviceId = msg.deviceId,
            name = msg.name.ifBlank { msg.deviceId }.take(48),
            kind = msg.kind.ifBlank { "pc" },
            online = true,
            lanIp = resolvedLan,
            tailscaleIp = msg.tailscaleIp.ifBlank { prev?.tailscaleIp.orEmpty() },
            httpPort = msg.httpPort,
            httpsPort = msg.httpsPort.takeIf { it > 0 } ?: (prev?.httpsPort ?: 0),
            certFingerprint = msg.certFingerprint.ifBlank { prev?.certFingerprint.orEmpty() },
            guestMode = msg.guestMode,
            guestExpiresInSec = msg.guestExpiresInSec,
            rttMs = prev?.rttMs,
            lastSeen = now,
            accentColor = msg.accentColor.ifBlank { "#0A59F7" },
        )
        val changed = prev == null ||
            prev.name != rec.name ||
            prev.lanIp != rec.lanIp ||
            prev.httpPort != rec.httpPort ||
            prev.guestMode != rec.guestMode ||
            !prev.online
        peers[msg.deviceId] = rec

        val lastReply = lastUnicastReply[msg.deviceId] ?: 0L
        if (remoteIp.isNotBlank() && (msg.type == "vela_probe" || prev == null || now - lastReply > 3000L)) {
            lastUnicastReply[msg.deviceId] = now
            sendPacket("vela_beacon", remoteIp)
        }
        if (changed) {
            onPeersChanged(peers.values.toList())
        }
    }

    private fun pruneStalePeers() {
        val now = System.currentTimeMillis()
        var changed = false
        val it = peers.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (now - entry.value.lastSeen > 12_000L) {
                it.remove()
                lastUnicastReply.remove(entry.key)
                changed = true
            }
        }
        if (changed) {
            onPeersChanged(peers.values.toList())
        }
    }

    companion object {
        private const val TAG = "LanDiscovery"
    }
}

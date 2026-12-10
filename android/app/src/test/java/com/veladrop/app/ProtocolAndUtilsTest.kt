package com.veladrop.app

import com.veladrop.app.data.AbortedTransferGuard
import com.veladrop.app.data.AutoMinimizeGate
import com.veladrop.app.data.CacheHygiene
import com.veladrop.app.data.DeviceModelCatalog
import com.veladrop.app.data.GuestTokenStore
import com.veladrop.app.data.IncomingBeamState
import com.veladrop.app.data.QuickBeamItem
import com.veladrop.app.data.VelaConfig
import com.veladrop.app.data.VelaRepository
import com.veladrop.app.net.BeamTransferEngine
import com.veladrop.app.net.BleBeaconCodec
import com.veladrop.app.net.BleBeaconSeenThrottle
import com.veladrop.app.net.BleProximityStateMachine
import com.veladrop.app.net.LocalHttpReceiver
import com.veladrop.app.net.NetworkUtils
import com.veladrop.app.net.NfcPairUriCodec
import com.veladrop.app.net.NfcPeerDescriptor
import com.veladrop.app.net.OfflineQrEncoder
import com.veladrop.app.net.ProximityPeerPhase
import com.veladrop.app.net.QrEccLevel
import com.veladrop.app.net.VelaTlsManager
import com.veladrop.app.net.WebDropAuthResult
import com.veladrop.app.net.WebDropManager
import com.veladrop.app.service.ClipboardSyncEchoGuard
import com.veladrop.app.service.VelaNfcHceService
import com.veladrop.app.service.NfcHceProtocol
import com.veladrop.app.ui.components.SEND_IMPACT_DELAY_MS
import com.veladrop.app.ui.components.SEND_IMPACT_INGEST_MS
import com.veladrop.app.ui.components.SEND_PORTAL_COLLAPSE_MS
import com.veladrop.app.ui.components.SEND_PORTAL_HOLD_MS
import com.veladrop.app.ui.components.SEND_VACUUM_TOTAL_MS
import com.veladrop.app.ui.components.SMALL_FILE_SEAMLESS_PORTAL_MAX_BYTES
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import com.veladrop.app.protocol.BatchAckResponse
import com.veladrop.app.protocol.BatchAnnounceItem
import com.veladrop.app.protocol.BatchAnnouncePayload
import com.veladrop.app.protocol.BatchCancelPayload
import com.veladrop.app.protocol.BatchItemStatus
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.protocol.DiscoveryBeacon
import com.veladrop.app.protocol.HealthResponse
import com.veladrop.app.protocol.OutgoingBatchState
import com.veladrop.app.protocol.PairRequestPayload
import com.veladrop.app.protocol.PairRespondPayload
import com.veladrop.app.protocol.PairedDeviceRecord
import com.veladrop.app.protocol.PeerClipboardRequest
import com.veladrop.app.protocol.ProtocolConstants
import com.veladrop.app.protocol.UploadChunkResponse
import com.veladrop.app.protocol.UploadResponse
import com.veladrop.app.protocol.WsBeamClipboardMessage
import com.veladrop.app.protocol.WsBeamCompleteMessage
import com.veladrop.app.protocol.WsBeamPrepareMessage
import com.veladrop.app.protocol.WsBeamProgressMessage
import com.veladrop.app.protocol.WsDevicesMessage
import com.veladrop.app.protocol.WsHelloMessage
import com.veladrop.app.ui.shaders.CARD_HALO_PAD_DP
import com.veladrop.app.ui.shaders.PORTAL_CANVAS_HEIGHT_DP
import com.veladrop.app.ui.shaders.computePortalArchMetrics
import com.veladrop.app.ui.shaders.evaluateLiquidCardIn
import com.veladrop.app.ui.shaders.evaluateLiquidCardOut
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolAndUtilsTest {
    private val json = ProtocolConstants.json

    @Test
    fun discoveryBeaconAndPairingRoundTrip() {
        val beacon = DiscoveryBeacon(
            type = "vela_beacon",
            deviceId = "android-a1b2c3d4",
            name = "Pixel 9",
            kind = "phone",
            lanIp = "10.0.0.15",
            httpPort = 3103,
        )
        val encodedBeacon = json.encodeToString(beacon)
        assertEquals(beacon, json.decodeFromString<DiscoveryBeacon>(encodedBeacon))

        val pairReq = PairRequestPayload(
            requestId = "req-1",
            fromId = "pc-12345678",
            fromName = "Workstation",
            fromKind = "pc",
            fromLanIp = "10.0.0.10",
            fromHttpPort = 3102,
            code = "482-915",
            secret = "deadbeef",
        )
        assertEquals(pairReq, json.decodeFromString<PairRequestPayload>(json.encodeToString(pairReq)))

        val pairResp = PairRespondPayload(
            requestId = "req-1",
            fromId = "android-a1b2c3d4",
            fromName = "Pixel 9",
            fromKind = "phone",
            fromLanIp = "10.0.0.15",
            fromHttpPort = 3103,
            accepted = true,
        )
        assertEquals(pairResp, json.decodeFromString<PairRespondPayload>(json.encodeToString(pairResp)))
    }

    @Test
    fun wsHelloRoundTripMatchesWireContract() {
        val msg = WsHelloMessage(
            deviceId = "android-1234",
            name = "Demo Phone",
            kind = "phone",
            lanIp = "10.0.0.20",
            tailscaleIp = "100.64.0.2",
            httpPort = 3103,
            accentColor = "#0A59F7",
        )
        val encoded = json.encodeToString(msg)
        assertTrue(encoded.contains("\"type\":\"hello\""))
        assertTrue(encoded.contains("\"deviceId\":\"android-1234\""))
        assertTrue(encoded.contains("\"httpPort\":3103"))
        assertEquals(msg, json.decodeFromString<WsHelloMessage>(encoded))
    }

    @Test
    fun wsDevicesParsesServerPayloadWithNullableRtt() {
        val raw = """
            {
              "type": "devices",
              "serverTs": 1733400000000,
              "devices": [
                {
                  "deviceId": "pc-alpha",
                  "name": "Desktop Alpha",
                  "kind": "pc",
                  "online": true,
                  "paired": true,
                  "lanIp": "10.0.0.5",
                  "tailscaleIp": "",
                  "httpPort": 3102,
                  "rttMs": null,
                  "lastSeen": 1733400000000,
                  "accentColor": "#0A59F7"
                },
                {
                  "deviceId": "pc-beta",
                  "name": "Desktop Beta",
                  "kind": "pc",
                  "online": false,
                  "paired": false,
                  "lanIp": "10.0.0.6",
                  "tailscaleIp": "",
                  "httpPort": 3102,
                  "rttMs": 2,
                  "lastSeen": 1733400000000,
                  "accentColor": "#38BDF8"
                }
              ]
            }
        """.trimIndent()

        val msg = json.decodeFromString<WsDevicesMessage>(raw)
        assertEquals(2, msg.devices.size)
        assertTrue(msg.devices[0].isReady)
        assertTrue(msg.devices[0].paired)
        assertFalse(msg.devices[1].isReady)
        assertEquals(2L, msg.devices[1].rttMs)
    }

    @Test
    fun relayMessagesPassiveClipboardAndSavedFolderSerializeCleanly() {
        val hash = NetworkUtils.sha256Hex("hello vela v2")
        assertEquals(64, hash.length)

        val prep = WsBeamPrepareMessage(
            transferId = "t-1",
            fromId = "phone-a",
            fromName = "Phone A",
            toId = "pc-a",
            kind = "image",
            filename = "photo.jpg",
            mime = "image/jpeg",
            sizeBytes = 102400,
            thumbBase64 = "abc123",
        )
        val prog = WsBeamProgressMessage(
            transferId = "t-1",
            fromId = "phone-a",
            toId = "pc-a",
            sentBytes = 51200,
            totalBytes = 102400,
            pct = 50,
        )
        val comp = WsBeamCompleteMessage(
            transferId = "t-1",
            fromId = "phone-a",
            toId = "pc-a",
            filename = "photo.jpg",
            savedPath = "/Downloads/Vela/photo.jpg",
            savedFolder = "Vela",
            autoOpened = true,
            via = ProtocolConstants.VIA_DIRECT_LAN,
            ok = true,
        )
        val passiveClip = WsBeamClipboardMessage(
            transferId = "t-2",
            fromId = "phone-a",
            fromName = "Phone A",
            toId = "all",
            text = "hello vela v2",
            passive = true,
            hash = hash,
        )
        val omittedToIdClip = json.decodeFromString<WsBeamClipboardMessage>(
            """{"type":"beam_clipboard","transferId":"t-3","fromId":"pc-a","fromName":"PC A","text":"hi","passive":true,"hash":"$hash"}"""
        )
        val upload = UploadResponse(
            ok = true,
            transferId = "t-1",
            filename = "photo.jpg",
            savedPath = "/storage/emulated/0/Pictures/Vela/photo.jpg",
            savedFolder = "Gallery · Pictures/Vela",
            autoOpened = true,
            sizeBytes = 102400,
            via = ProtocolConstants.VIA_DIRECT_LAN,
        )
        val peerClip = PeerClipboardRequest("t-2", "pc-a", "PC A", "hello", passive = true, hash = hash)

        assertEquals(prep, json.decodeFromString<WsBeamPrepareMessage>(json.encodeToString(prep)))
        assertEquals(prog, json.decodeFromString<WsBeamProgressMessage>(json.encodeToString(prog)))
        assertEquals(comp, json.decodeFromString<WsBeamCompleteMessage>(json.encodeToString(comp)))
        assertEquals(passiveClip, json.decodeFromString<WsBeamClipboardMessage>(json.encodeToString(passiveClip)))
        assertNull(omittedToIdClip.toId)
        assertEquals(upload, json.decodeFromString<UploadResponse>(json.encodeToString(upload)))
        assertEquals(peerClip, json.decodeFromString<PeerClipboardRequest>(json.encodeToString(peerClip)))
    }

    @Test
    fun pairedDevicesOnlyAppearInPortalTargets() {
        val self = DeviceRecord("phone-self", "My Phone", "phone", online = true, paired = false, httpPort = 3103)
        val pairedOnline = DeviceRecord("pc-1", "Office PC", "pc", online = true, paired = true, httpPort = 3102)
        val pairedOffline = DeviceRecord("pc-2", "Laptop", "pc", online = false, paired = true, httpPort = 3102)
        val nearbyUnpaired = DeviceRecord("pc-3", "Guest PC", "pc", online = true, paired = false, httpPort = 3102)

        val all = listOf(self, pairedOffline, nearbyUnpaired, pairedOnline)
        val targets = VelaRepository.sortPairedTargetDevices(all, "phone-self")
        assertEquals(listOf("pc-1", "pc-2"), targets.map { it.deviceId })

        val nearby = VelaRepository.sortNearbyUnpairedDevices(all, "phone-self")
        assertEquals(listOf("pc-3"), nearby.map { it.deviceId })
    }

    @Test
    fun tailscaleIpCheckWorks() {
        assertTrue(NetworkUtils.isTailscaleIp("100.64.0.1"))
        assertTrue(NetworkUtils.isTailscaleIp("100.64.12.34"))
        assertTrue(NetworkUtils.isTailscaleIp("100.127.255.254"))
        assertFalse(NetworkUtils.isTailscaleIp("100.63.255.254"))
        assertFalse(NetworkUtils.isTailscaleIp("100.128.0.1"))
        assertFalse(NetworkUtils.isTailscaleIp("100.64.0.300"))
        assertFalse(NetworkUtils.isTailscaleIp("10.0.0.5"))
    }

    @Test
    fun parseHostPortValidatesIpAndOptionalPort() {
        assertEquals("100.64.0.2" to null, NetworkUtils.parseHostPort(" 100.64.0.2 "))
        assertEquals("100.64.0.2" to 3102, NetworkUtils.parseHostPort("100.64.0.2:3102"))
        assertEquals("10.0.0.15" to 3103, NetworkUtils.parseHostPort("http://10.0.0.15:3103/health"))
        assertEquals("workstation.ts.net" to null, NetworkUtils.parseHostPort("workstation.ts.net"))
        assertNull(NetworkUtils.parseHostPort(""))
        assertNull(NetworkUtils.parseHostPort("100.64.0.2:0"))
        assertNull(NetworkUtils.parseHostPort("100.64.0.2:70000"))
        assertNull(NetworkUtils.parseHostPort("100.64.0.2:abc"))
        assertNull(NetworkUtils.parseHostPort("999.64.0.2"))
        assertNull(NetworkUtils.parseHostPort("100.64.0.2 extra"))
    }

    @Test
    fun mergePeerStatesHandlesTailscaleReachabilityAndLanPriority() {
        val tsPeer = PairedDeviceRecord(
            deviceId = "pc-remote",
            name = "RemotePC",
            kind = "pc",
            sharedSecret = "sec-1",
            lanIp = "",
            tailscaleIp = "100.64.10.5",
            httpPort = 3102,
        )
        val dualPeer = PairedDeviceRecord(
            deviceId = "pc-dual",
            name = "DualPC",
            kind = "pc",
            sharedSecret = "sec-2",
            lanIp = "10.0.0.20",
            tailscaleIp = "100.64.10.6",
            httpPort = 3102,
        )

        val polled = mapOf(
            "pc-remote" to VelaRepository.PolledPeerState(online = true, rttMs = 24L, viaTailscale = true),
            "pc-dual" to VelaRepository.PolledPeerState(online = false, rttMs = null, viaTailscale = true),
        )
        val discovered = listOf(
            DeviceRecord(
                deviceId = "pc-dual",
                name = "DualPC",
                kind = "pc",
                online = true,
                lanIp = "10.0.0.20",
                tailscaleIp = "",
                httpPort = 3102,
            )
        )

        val merged = VelaRepository.mergePeerStates(
            paired = listOf(tsPeer, dualPeer),
            polled = polled,
            server = emptyList(),
            discovered = discovered,
        ).associateBy { it.deviceId }

        val remote = merged.getValue("pc-remote")
        assertTrue(remote.online)
        assertTrue(remote.paired)
        assertEquals(24L, remote.rttMs)
        assertEquals(ProtocolConstants.VIA_DIRECT_TAILSCALE, remote.route)
        assertEquals("", remote.lanIp)
        assertEquals("100.64.10.5", remote.tailscaleIp)

        val dual = merged.getValue("pc-dual")
        assertTrue(dual.online)
        assertTrue(dual.paired)
        assertEquals(ProtocolConstants.VIA_DIRECT_LAN, dual.route)
        assertEquals("10.0.0.20", dual.lanIp)
        assertEquals("100.64.10.6", dual.tailscaleIp)
    }

    @Test
    fun canonicalHeadersMatchSharedProtocol() {
        assertEquals("X-Vela-Token", ProtocolConstants.HEADER_TOKEN)
        assertEquals("X-Vela-Transfer-Id", ProtocolConstants.HEADER_TRANSFER_ID)
        assertEquals("X-Vela-Filename", ProtocolConstants.HEADER_FILENAME)
        assertEquals("X-Vela-Sender", ProtocolConstants.HEADER_SENDER_ID)
        assertEquals("X-Vela-Target", ProtocolConstants.HEADER_TARGET_ID)
        assertEquals("X-Vela-Mime", ProtocolConstants.HEADER_MIME)
    }

    @Test
    fun classifyFileCategoryCoversAllSevenCategories() {
        assertEquals("Images", NetworkUtils.classifyFileCategory("photo.jpg"))
        assertEquals("Images", NetworkUtils.classifyFileCategory("shot.webp"))
        assertEquals("Images", NetworkUtils.classifyFileCategory("unnamed", "image/png"))

        assertEquals("Videos", NetworkUtils.classifyFileCategory("clip.mp4"))
        assertEquals("Videos", NetworkUtils.classifyFileCategory("movie.mkv"))
        assertEquals("Videos", NetworkUtils.classifyFileCategory("stream", "video/webm"))

        assertEquals("Audio", NetworkUtils.classifyFileCategory("track.mp3"))
        assertEquals("Audio", NetworkUtils.classifyFileCategory("voice.m4a"))
        assertEquals("Audio", NetworkUtils.classifyFileCategory("snippet", "audio/flac"))

        assertEquals("Documents", NetworkUtils.classifyFileCategory("report.pdf"))
        assertEquals("Documents", NetworkUtils.classifyFileCategory("notes.md"))
        assertEquals("Documents", NetworkUtils.classifyFileCategory("sheet.xlsx"))
        assertEquals("Documents", NetworkUtils.classifyFileCategory("readme", "text/plain"))
        assertEquals("Documents", NetworkUtils.classifyFileCategory("doc", "application/pdf"))

        assertEquals("Archives", NetworkUtils.classifyFileCategory("bundle.zip"))
        assertEquals("Archives", NetworkUtils.classifyFileCategory("backup.tar.gz"))
        assertEquals("Archives", NetworkUtils.classifyFileCategory("disc.iso"))

        assertEquals("Apps", NetworkUtils.classifyFileCategory("vela.apk"))
        assertEquals("Apps", NetworkUtils.classifyFileCategory("installer.exe"))
        assertEquals("Apps", NetworkUtils.classifyFileCategory("pkg.msi"))

        assertEquals("Others", NetworkUtils.classifyFileCategory("firmware.bin"))
        assertEquals("Others", NetworkUtils.classifyFileCategory("rawdata", "application/octet-stream"))
    }

    @Test
    fun planSmartDestinationRoutesSortedAndUnsortedCleanly() {
        val drop = VelaConfig.DEFAULT_DROP_DIR

        val img = NetworkUtils.planSmartDestination(drop, "pic.png", "image/png", sortByCategory = true)
        assertEquals("$drop/Images", img.dirPath)
        assertEquals("Download/Vela/Images", img.folderLabel)
        assertTrue(img.isMedia)

        val vid = NetworkUtils.planSmartDestination(drop, "clip.mp4", "video/mp4", sortByCategory = true)
        assertEquals("$drop/Videos", vid.dirPath)
        assertEquals("Download/Vela/Videos", vid.folderLabel)
        assertTrue(vid.isMedia)

        val doc = NetworkUtils.planSmartDestination(drop, "invoice.pdf", "application/pdf", sortByCategory = true)
        assertEquals("$drop/Documents", doc.dirPath)
        assertEquals("Download/Vela/Documents", doc.folderLabel)
        assertFalse(doc.isMedia)

        val arch = NetworkUtils.planSmartDestination(drop, "pack.zip", "application/zip", sortByCategory = true)
        assertEquals("$drop/Archives", arch.dirPath)
        assertEquals("Download/Vela/Archives", arch.folderLabel)

        val aud = NetworkUtils.planSmartDestination(drop, "song.mp3", "audio/mpeg", sortByCategory = true)
        assertEquals("$drop/Audio", aud.dirPath)
        assertEquals("Download/Vela/Audio", aud.folderLabel)

        val app = NetworkUtils.planSmartDestination(drop, "tool.apk", "application/vnd.android.package-archive", sortByCategory = true)
        assertEquals("$drop/Apps", app.dirPath)
        assertEquals("Download/Vela/Apps", app.folderLabel)

        val other = NetworkUtils.planSmartDestination(drop, "blob.bin", "application/octet-stream", sortByCategory = true)
        assertEquals("$drop/Others", other.dirPath)
        assertEquals("Download/Vela/Others", other.folderLabel)

        // When sortByCategory = false, all files save directly into defaultDropDir while preserving isMedia scan flag
        val flatVid = NetworkUtils.planSmartDestination(drop, "clip.mp4", "video/mp4", sortByCategory = false)
        assertEquals(drop, flatVid.dirPath)
        assertEquals("Download/Vela", flatVid.folderLabel)
        assertTrue(flatVid.isMedia)

        val flatDoc = NetworkUtils.planSmartDestination(drop, "invoice.pdf", "application/pdf", sortByCategory = false)
        assertEquals(drop, flatDoc.dirPath)
        assertEquals("Download/Vela", flatDoc.folderLabel)
        assertFalse(flatDoc.isMedia)

        assertEquals("Download/Vela/Images", NetworkUtils.mediaStoreRelativePath(img))
        assertEquals("Download/Vela/Videos", NetworkUtils.mediaStoreRelativePath(vid))
        assertEquals("Download/Vela/Documents", NetworkUtils.mediaStoreRelativePath(doc))
        assertEquals("Download/Vela", NetworkUtils.mediaStoreRelativePath(flatDoc))
    }

    @Test
    fun batchAnnounceAndCancelPayloadsRoundTripWireContract() {
        assertEquals("/beam/batch-announce", ProtocolConstants.PATH_BATCH_ANNOUNCE)
        assertEquals("/beam/batch-cancel", ProtocolConstants.PATH_BATCH_CANCEL)
        assertEquals("X-Vela-Batch-Id", ProtocolConstants.HEADER_BATCH_ID)
        assertEquals("X-Vela-Batch-Index", ProtocolConstants.HEADER_BATCH_INDEX)
        assertEquals("X-Vela-Batch-Total", ProtocolConstants.HEADER_BATCH_TOTAL)
        assertEquals("X-Vela-Batch-Total-Bytes", ProtocolConstants.HEADER_BATCH_TOTAL_BYTES)

        val announce = BatchAnnouncePayload(
            batchId = "batch-42",
            fromId = "pc-alpha",
            fromName = "Workstation",
            totalFiles = 3,
            totalBytes = 12_500_000L,
            items = listOf(
                BatchAnnounceItem(0, "t-0", "photo.jpg", "image/jpeg", "image", 4_000_000L, "data:image/jpeg;base64,/9j/4AAQ"),
                BatchAnnounceItem(1, "t-1", "slides.pdf", "application/pdf", "file", 3_500_000L, null),
                BatchAnnounceItem(2, "t-2", "clip.mp4", "video/mp4", "image", 5_000_000L, "AAAA"),
            ),
        )
        val encodedAnnounce = json.encodeToString(announce)
        assertEquals(announce, json.decodeFromString<BatchAnnouncePayload>(encodedAnnounce))

        val cancel = BatchCancelPayload(
            batchId = "batch-42",
            fromId = "pc-alpha",
            reason = "user_cancelled",
        )
        assertEquals(cancel, json.decodeFromString<BatchCancelPayload>(json.encodeToString(cancel)))

        val ack = BatchAckResponse(ok = true, batchId = "batch-42")
        assertEquals(ack, json.decodeFromString<BatchAckResponse>(json.encodeToString(ack)))
    }

    @Test
    fun batchStateTransitionsPeelProgressFallbackAndCancel() {
        val announce = BatchAnnouncePayload(
            batchId = "b-1",
            fromId = "pc-1",
            fromName = "Workstation",
            totalFiles = 2,
            totalBytes = 10_000L,
            items = listOf(
                BatchAnnounceItem(0, "t-0", "a.jpg", "image/jpeg", "image", 4_000L, "data:image/jpeg;base64,QUJD"),
                BatchAnnounceItem(1, "t-1", "b.pdf", "application/pdf", "file", 6_000L, null),
            ),
        )

        var state = VelaRepository.reduceBatchAnnounce(announce, ProtocolConstants.VIA_DIRECT_LAN, 1000L)
        assertEquals(0, state.activeIndex)
        assertEquals(BatchItemStatus.RECEIVING, state.items[0].status)
        assertEquals(BatchItemStatus.QUEUED, state.items[1].status)
        assertEquals("QUJD", state.items[0].thumbBase64)

        state = VelaRepository.reduceBatchItemProgress(state, 0, "t-0", 2_000L, 4_000L, 18.5, 1100L)
        assertEquals(50, state.items[0].pct)
        assertEquals(20, state.aggregatePct)

        state = VelaRepository.reduceBatchItemPeeling(
            cur = state,
            index = 0,
            transferId = "t-0",
            savedPath = "/storage/emulated/0/Pictures/Vela/a.jpg",
            saveDir = "/storage/emulated/0/Pictures/Vela",
            savedFolder = "Gallery · Pictures/Vela",
            writtenBytes = 4_000L,
            ok = true,
            nowMs = 1200L,
        )
        assertEquals(BatchItemStatus.PEELING, state.items[0].status)
        assertEquals(1, state.completedCount)
        assertFalse(state.finished)

        state = VelaRepository.reduceBatchItemPeelDone(state, 0, "t-0", 1360L)
        assertEquals(BatchItemStatus.COMPLETE, state.items[0].status)
        assertEquals(1, state.activeIndex)
        assertFalse(state.finished)

        // Cancel after 1 file saved -> finalizes immediately to summary with savedCount = 1
        val cancelledSummary = VelaRepository.reduceBatchCancel(state, "user_cancelled", 1400L)
        assertTrue(cancelledSummary != null)
        assertTrue(cancelledSummary!!.cancelled)
        assertTrue(cancelledSummary.finished)
        assertEquals(1, cancelledSummary.completedCount)
        assertEquals(BatchItemStatus.CANCELLED, cancelledSummary.items[1].status)

        // Cancel with 0 files saved -> returns null for clean dismissal
        val fresh = VelaRepository.reduceBatchAnnounce(announce, ProtocolConstants.VIA_DIRECT_LAN, 2000L)
        assertNull(VelaRepository.reduceBatchCancel(fresh, "user_cancelled", 2050L))

        // Backward-compatible upload arriving without prior batch-announce
        val fallback = VelaRepository.reduceBatchUploadStart(
            cur = null,
            batchId = "b-no-announce",
            index = 0,
            totalFiles = 3,
            totalBytes = 9_000L,
            transferId = "tx-0",
            fromId = "pc-1",
            fromName = "Workstation",
            filename = "doc.pdf",
            mime = "application/pdf",
            kind = "file",
            sizeBytes = 3_000L,
            via = ProtocolConstants.VIA_DIRECT_LAN,
            nowMs = 3000L,
        )
        assertEquals(3, fallback.items.size)
        assertEquals("doc.pdf", fallback.items[0].filename)
        assertEquals(BatchItemStatus.RECEIVING, fallback.items[0].status)
        assertEquals(BatchItemStatus.QUEUED, fallback.items[1].status)

        // Floating outgoing overlay rule: >1 file OR single file >= 2 MB
        val smallSingle = OutgoingBatchState("o1", "pc", "PC", totalFiles = 1, totalBytes = 500_000L)
        val largeSingle = OutgoingBatchState("o2", "pc", "PC", totalFiles = 1, totalBytes = 3L * 1024L * 1024L)
        val multiBatch = OutgoingBatchState("o3", "pc", "PC", totalFiles = 4, totalBytes = 400_000L)
        assertFalse(smallSingle.shouldShowFloatingOverlay)
        assertTrue(largeSingle.shouldShowFloatingOverlay)
        assertTrue(multiBatch.shouldShowFloatingOverlay)
    }

    @Test
    fun strictUploadCopyThrowsOnTruncatedFixedAndChunkedStreams() {
        // Exact fixed stream succeeds
        val fullBytes = ByteArray(1024) { it.toByte() }
        val outOk = ByteArrayOutputStream()
        assertEquals(1024L, LocalHttpReceiver.copyFixedStrict(ByteArrayInputStream(fullBytes), outOk, 1024L) {})

        // Truncated fixed stream MUST throw EOFException
        var threwFixed = false
        try {
            LocalHttpReceiver.copyFixedStrict(ByteArrayInputStream(ByteArray(128)), ByteArrayOutputStream(), 1024L) {}
        } catch (_: EOFException) {
            threwFixed = true
        }
        assertTrue("Expected EOFException on truncated fixed upload", threwFixed)

        // Valid chunked stream succeeds
        val validChunked = "5\r\nhello\r\n0\r\n\r\n".toByteArray(Charsets.US_ASCII)
        val outChunkOk = ByteArrayOutputStream()
        assertEquals(
            5L,
            LocalHttpReceiver.copyChunkedStrict(BufferedInputStream(ByteArrayInputStream(validChunked)), outChunkOk) {},
        )
        assertEquals("hello", outChunkOk.toString(Charsets.UTF_8.name()))

        // Truncated chunked stream (missing 0 terminator or cut mid-chunk) MUST throw EOFException
        var threwChunked = false
        try {
            val truncatedChunk = "a\r\nhel".toByteArray(Charsets.US_ASCII)
            LocalHttpReceiver.copyChunkedStrict(BufferedInputStream(ByteArrayInputStream(truncatedChunk)), ByteArrayOutputStream()) {}
        } catch (_: EOFException) {
            threwChunked = true
        }
        assertTrue("Expected EOFException on truncated chunked upload", threwChunked)
    }

    @Test
    fun twoWayCancelScopesAndOptimisticRapidConsecutiveSkips() {
        // Wire contract: scope="item" + transferId AND legacy payload omitting scope defaults to "all"
        val itemCancel = BatchCancelPayload(
            batchId = "b-9",
            fromId = "android-1",
            scope = "item",
            transferId = "t-2",
            reason = "receiver_skipped",
        )
        val itemJson = json.encodeToString(itemCancel)
        assertTrue(itemJson.contains("\"scope\":\"item\""))
        assertTrue(itemJson.contains("\"transferId\":\"t-2\""))
        assertEquals(itemCancel, json.decodeFromString<BatchCancelPayload>(itemJson))

        val legacyCancel = json.decodeFromString<BatchCancelPayload>("""{"batchId":"b-9","fromId":"pc-1"}""")
        assertEquals("all", legacyCancel.scope)
        assertNull(legacyCancel.transferId)

        // Optimistic rapid consecutive skip across 3-item batch
        val announce = BatchAnnouncePayload(
            batchId = "b-skip",
            fromId = "pc-1",
            fromName = "Workstation",
            totalFiles = 3,
            totalBytes = 9_000L,
            items = listOf(
                BatchAnnounceItem(0, "t-0", "one.jpg", "image/jpeg", "image", 3_000L, null),
                BatchAnnounceItem(1, "t-1", "two.pdf", "application/pdf", "file", 3_000L, null),
                BatchAnnounceItem(2, "t-2", "three.zip", "application/zip", "file", 3_000L, null),
            ),
        )
        var s = VelaRepository.reduceBatchAnnounce(announce, ProtocolConstants.VIA_DIRECT_LAN, 1000L)
        // Skip item 0 at 0ms -> activeIndex jumps to 1 immediately
        s = VelaRepository.reduceBatchSkipItem(s, "t-0", "receiver_skipped", 1010L)!!
        assertEquals(BatchItemStatus.CANCELLED, s.items[0].status)
        assertEquals(1, s.activeIndex)
        assertEquals(BatchItemStatus.RECEIVING, s.items[1].status)
        assertFalse(s.finished)

        // Rapid consecutive skip of item 1 -> activeIndex jumps to 2 immediately
        s = VelaRepository.reduceBatchSkipItem(s, "t-1", "receiver_skipped", 1020L)!!
        assertEquals(BatchItemStatus.CANCELLED, s.items[1].status)
        assertEquals(2, s.activeIndex)
        assertEquals(BatchItemStatus.RECEIVING, s.items[2].status)
        assertFalse(s.finished)

        // Skipping last remaining item with 0 saved -> returns null for immediate dismissal
        assertNull(VelaRepository.reduceBatchSkipItem(s, "t-2", "receiver_skipped", 1030L))

        // If 1 file was already completed, skipping last remaining item finalizes cleanly to summary
        var s2 = VelaRepository.reduceBatchAnnounce(announce, ProtocolConstants.VIA_DIRECT_LAN, 2000L)
        s2 = VelaRepository.reduceBatchItemPeeling(s2, 0, "t-0", "/p/one.jpg", "/p", "Pictures", 3_000L, true, null, 2100L)
        s2 = VelaRepository.reduceBatchItemPeelDone(s2, 0, "t-0", 2260L)
        s2 = VelaRepository.reduceBatchSkipItem(s2, "t-1", "receiver_skipped", 2270L)!!
        val finalCancelled = VelaRepository.reduceBatchSkipItem(s2, "t-2", "receiver_skipped", 2280L)
        assertTrue(finalCancelled != null)
        assertTrue(finalCancelled!!.finished)
        assertTrue(finalCancelled.cancelled)
        assertEquals(1, finalCancelled.completedCount)
    }

    @Test
    fun cameraRawAndVideoExtensionsAutoSortCorrectly() {
        val rawExts = listOf("arw", "dng", "cr2", "cr3", "nef", "raf", "orf", "rw2", "pef", "srw", "raw")
        for (ext in rawExts) {
            assertEquals("RAW .$ext -> Images", "Images", NetworkUtils.classifyFileCategory("DSC001.$ext", "application/octet-stream"))
            assertEquals("RAW .${ext.uppercase()} -> Images", "Images", NetworkUtils.classifyFileCategory("DSC001.${ext.uppercase()}", null))
            assertTrue("RAW .$ext isMediaFile", NetworkUtils.isMediaFile("DSC001.$ext", "application/octet-stream"))
        }

        val camVideoExts = listOf("mts", "m2ts", "ts", "mpg", "mpeg", "mxf")
        for (ext in camVideoExts) {
            assertEquals("CamVideo .$ext -> Videos", "Videos", NetworkUtils.classifyFileCategory("CLIP001.$ext", "application/octet-stream"))
            assertEquals("CamVideo .${ext.uppercase()} -> Videos", "Videos", NetworkUtils.classifyFileCategory("CLIP001.${ext.uppercase()}", null))
            assertTrue("CamVideo .$ext isMediaFile", NetworkUtils.isMediaFile("CLIP001.$ext", "application/octet-stream"))
        }
    }

    @Test
    fun portalArchMetrics260dpMatchesLegacy450dpPixelParityAndLiquidKinematics() {
        val density = 3.0f
        val portal260Px = PORTAL_CANVAS_HEIGHT_DP * density
        val legacy450Px = 450f * density

        // Resting open dome (expand = 1, pull = 0, ingest = 0)
        val rest = computePortalArchMetrics(portal260Px, expand = 1f, pull = 0f, ingest = 0f)
        assertEquals(0.048f * legacy450Px, rest.archPeakPx, 0.02f)
        assertEquals(0.145f * legacy450Px, rest.archCurvePx, 0.02f)
        assertEquals(0.48f, rest.spanFraction, 0.0001f)

        // Surging pull + peak ingest (expand = 1, pull = 0.95, ingest = 0.5)
        val surge = computePortalArchMetrics(portal260Px, expand = 1f, pull = 0.95f, ingest = 0.5f)
        val expectedPeak = (0.048f + 0.95f * 0.014f + 0.010f) * legacy450Px
        assertEquals(expectedPeak, surge.archPeakPx, 0.02f)
        assertEquals(0.145f * legacy450Px, surge.archCurvePx, 0.02f)
        assertEquals(0.48f + 0.05f * 0.95f + 0.04f, surge.spanFraction, 0.001f)

        // Liquid OUT kinematics: elastic vertical stretch early, top narrower than tail, piercing seam active at mid-swallow
        val settledTopPx = (34f + 72f) * density
        val cardH = 66f * density
        val padPx = CARD_HALO_PAD_DP * density
        val earlyOut = evaluateLiquidCardOut(0.28f, settledTopPx, settledTopPx, cardH, rest.archPeakPx, portal260Px, padPx)
        assertTrue("Expected elastic vertical stretch on OUT (scaleY=${earlyOut.scaleY})", earlyOut.scaleY > 1.08f)
        assertTrue("Expected top pinched narrower than tail", earlyOut.topWidth < earlyOut.botWidth)
        assertTrue(earlyOut.visible)

        val midOut = evaluateLiquidCardOut(0.48f, settledTopPx, settledTopPx, cardH, surge.archPeakPx, portal260Px, padPx)
        assertTrue("Expected piercing seam bloom at mid-swallow (pierce=${midOut.pierceActive})", midOut.pierceActive > 0.8f)

        // Liquid IN kinematics: hidden at p=0, 1.5% settle overshoot near end, warp=0 at p=1 (renderEffect=null)
        val hiddenIn = evaluateLiquidCardIn(0f, settledTopPx, cardH, rest.archPeakPx, portal260Px, padPx)
        assertFalse(hiddenIn.visible)
        val settledIn = evaluateLiquidCardIn(1f, settledTopPx, cardH, rest.archPeakPx, portal260Px, padPx)
        assertTrue(settledIn.visible)
        assertEquals(0f, settledIn.warp, 0.0001f)
        assertEquals(1f, settledIn.scaleX, 0.0001f)
        assertEquals(1f, settledIn.scaleY, 0.0001f)
        val settleOverIn = evaluateLiquidCardIn(0.87f, settledTopPx, cardH, rest.archPeakPx, portal260Px, padPx)
        assertTrue("Expected subtle ~1.5% settle overshoot", settleOverIn.scaleX > 1.01f && settleOverIn.scaleX <= 1.02f)
    }

    @Test
    fun bleBeacon18ByteEncodeDecodeRoundtrip() {
        val deviceId = "pc-workstation-alpha"
        val raw = BleBeaconCodec.encode(
            deviceId = deviceId,
            isPc = true,
            hasPairedPeers = true,
            lanIp = "192.168.1.42",
            httpPort = 3102,
            nonce = 0xABCD,
        )
        assertEquals(ProtocolConstants.BLE_PAYLOAD_LEN, raw.size)
        assertEquals(0x56.toByte(), raw[0]) // 'V'
        assertEquals(0x4C.toByte(), raw[1]) // 'L'
        assertEquals(0x07.toByte(), raw[2]) // bit0=pc | bit1=paired | bit2=lanIpv4
        assertEquals((-59).toByte(), raw[9])
        assertEquals(0x0C.toByte(), raw[14]) // 3102 = 0x0C1E big-endian
        assertEquals(0x1E.toByte(), raw[15])
        assertEquals(0xAB.toByte(), raw[16])
        assertEquals(0xCD.toByte(), raw[17])

        val decoded = BleBeaconCodec.decode(raw)
        assertTrue(decoded != null)
        assertTrue(decoded!!.isPc)
        assertEquals("pc", decoded.kind)
        assertTrue(decoded.hasPairedPeers)
        assertTrue(decoded.hasValidLanIpv4)
        assertEquals(NetworkUtils.sha256Hex(deviceId).take(12), decoded.deviceIdHashHex)
        assertEquals((-59).toByte(), decoded.txPower)
        assertEquals("192.168.1.42", decoded.lanIp)
        assertEquals(3102, decoded.httpPort)
        assertEquals(0xABCD, decoded.nonce)

        // Tailscale or blank IP encodes as 0.0.0.0 with hasValidLanIpv4 = false
        val noLan = BleBeaconCodec.encode(
            deviceId = "android-phone-1",
            isPc = false,
            hasPairedPeers = false,
            lanIp = "100.64.10.5",
            httpPort = 3103,
            nonce = 0x0042,
        )
        val decNoLan = BleBeaconCodec.decode(noLan)!!
        assertFalse(decNoLan.isPc)
        assertEquals("phone", decNoLan.kind)
        assertFalse(decNoLan.hasPairedPeers)
        assertFalse(decNoLan.hasValidLanIpv4)
        assertEquals("", decNoLan.lanIp)
        assertEquals(3103, decNoLan.httpPort)

        // Invalid magic / wrong length rejected
        assertNull(BleBeaconCodec.decode(ByteArray(17)))
        val badMagic = raw.copyOf().apply { this[0] = 0x00 }
        assertNull(BleBeaconCodec.decode(badMagic))
    }

    @Test
    fun bleProximity4StateMachineAntiFalseTriggerAndCooldown() {
        val ownHash = BleBeaconCodec.hashDeviceIdHex("android-self")
        val peerBeacon = BleBeaconCodec.decode(
            BleBeaconCodec.encode(
                deviceId = "pc-desk-1",
                isPc = true,
                hasPairedPeers = true,
                lanIp = "192.168.1.25",
                httpPort = 3102,
                nonce = 1,
            ),
        )!!
        val sm = BleProximityStateMachine(ownHash)

        // 1. Static desk phone sitting across a desk at moderate -68 dBm NEVER false-triggers
        var t = 1_000L
        val staticRssis = listOf(-68, -67, -69, -68, -67, -68, -69, -68, -67, -68)
        for (rssi in staticRssis) {
            assertNull("Static moderate-distance device must never trigger lock", sm.onSample(peerBeacon, rssi, t))
            t += 200L
        }
        assertEquals(ProximityPeerPhase.DETECTED, sm.phaseOf(peerBeacon.deviceIdHashHex, t))

        // 2. Silence > 6s reverts cleanly to IDLE
        t += 6_500L
        assertEquals(ProximityPeerPhase.IDLE, sm.phaseOf(peerBeacon.deviceIdHashHex, t))

        // 3. Real approach: -72 dBm -> rises >= +8 dBm within 2.0s & >= -62 dBm -> holds >= -58 dBm for >= 450ms -> LOCK
        assertNull(sm.onSample(peerBeacon, -72, t))
        assertEquals(ProximityPeerPhase.DETECTED, sm.phaseOf(peerBeacon.deviceIdHashHex, t))
        t += 250L; assertNull(sm.onSample(peerBeacon, -64, t))
        t += 250L; assertNull(sm.onSample(peerBeacon, -56, t))
        t += 250L; assertNull(sm.onSample(peerBeacon, -54, t)) // ema=-60.88, delta=11.12 -> APPROACHING
        assertEquals(ProximityPeerPhase.APPROACHING, sm.phaseOf(peerBeacon.deviceIdHashHex, t))

        // Hold >= -58 dBm (staying below -56 dBm): climb EMA >= -58, then verify <450ms doesn't lock & >=450ms locks!
        t += 200L; assertNull(sm.onSample(peerBeacon, -55, t)) // ema=-58.82
        t += 200L; assertNull(sm.onSample(peerBeacon, -55, t)) // ema=-57.48 -> starts 450ms hold timer
        t += 250L; assertNull(sm.onSample(peerBeacon, -57, t)) // 250ms < 450ms -> still APPROACHING
        t += 250L
        val lockEvent = sm.onSample(peerBeacon, -57, t) // 500ms >= 450ms -> PROXIMITY_LOCKED!
        assertTrue("Expected PROXIMITY_LOCKED after continuous >=450ms hold >= -58 dBm", lockEvent != null)
        assertEquals(peerBeacon.deviceIdHashHex, lockEvent!!.beacon.deviceIdHashHex)
        assertEquals(ProximityPeerPhase.COOLDOWN, sm.phaseOf(peerBeacon.deviceIdHashHex, t))

        // 4. 60s cooldown suppresses any re-triggers until 60_000ms elapses
        val duringCooldown = t + 30_000L
        assertNull(sm.onSample(peerBeacon, -72, duringCooldown))
        assertNull(sm.onSample(peerBeacon, -40, duringCooldown + 500L))
        assertEquals(ProximityPeerPhase.COOLDOWN, sm.phaseOf(peerBeacon.deviceIdHashHex, duringCooldown + 500L))

        val afterCooldown = t + 60_001L
        assertEquals(ProximityPeerPhase.IDLE, sm.phaseOf(peerBeacon.deviceIdHashHex, afterCooldown))
    }

    @Test
    fun nfcPairUriBuildParseAndHceSelectAidRoundtrip() {
        val uri = NfcPairUriCodec.buildPairUri(
            deviceId = "pc-studio-01",
            name = "My Workstation (Desk)",
            lanIp = "192.168.1.88",
            tailscaleIp = "100.88.12.34",
            httpPort = 3102,
            kind = "pc",
        )
        assertTrue(uri.startsWith("vela://pair?"))
        val parsed = NfcPairUriCodec.parsePairUri(uri)
        assertTrue(parsed != null)
        assertEquals("pc-studio-01", parsed!!.deviceId)
        assertEquals("My Workstation (Desk)", parsed.name)
        assertEquals("192.168.1.88", parsed.lanIp)
        assertEquals("100.88.12.34", parsed.tailscaleIp)
        assertEquals(3102, parsed.httpPort)
        assertEquals("pc", parsed.kind)

        assertNull(NfcPairUriCodec.parsePairUri("https://example.com/pair?id=x"))
        assertNull(NfcPairUriCodec.parsePairUri("vela://pair?name=MissingId"))

        // HCE SELECT AID F056454C4144524F50 command -> JSON + 90 00 response roundtrip
        val localDesc = NfcPeerDescriptor(
            v = 1,
            deviceId = "android-garnet-7",
            name = "Redmi Note 13 Pro",
            kind = "phone",
            lanIp = "192.168.1.77",
            tailscaleIp = "100.90.1.2",
            httpPort = 3103,
        )
        assertTrue(NfcHceProtocol.isSelectVelaAid(NfcHceProtocol.SELECT_AID_APDU))
        val resp = NfcHceProtocol.handleCommandApdu(NfcHceProtocol.SELECT_AID_APDU) { localDesc }
        assertEquals(0x90.toByte(), resp[resp.size - 2])
        assertEquals(0x00.toByte(), resp[resp.size - 1])
        val decodedDesc = NfcHceProtocol.parseSelectResponse(resp)
        assertEquals(localDesc, decodedDesc)

        // Wrong AID -> 6A 82, unsupported INS -> 6D 00
        val wrongAid = NfcHceProtocol.SELECT_AID_APDU.copyOf().apply { this[5] = 0x00 }
        val notFound = NfcHceProtocol.handleCommandApdu(wrongAid) { localDesc }
        assertEquals(0x6A.toByte(), notFound[0])
        assertEquals(0x82.toByte(), notFound[1])

        val badIns = byteArrayOf(0x00, 0xB0.toByte(), 0x00, 0x00)
        val insErr = NfcHceProtocol.handleCommandApdu(badIns) { localDesc }
        assertEquals(0x6D.toByte(), insErr[0])
        assertEquals(0x00.toByte(), insErr[1])

        // HCE recent-touch window guard
        VelaNfcHceService.markRecentHceTouch(10_000L)
        assertTrue(VelaNfcHceService.wasTouchedRecently(15_000L, nowMs = 20_000L))
        assertFalse(VelaNfcHceService.wasTouchedRecently(15_000L, nowMs = 30_000L))
    }

    @Test
    fun abortedTransferGuardSuppressesZombieRevivalAndMatchesSingleFileTwoWayCancel() {
        // 1. Bounded 64-entry / 2-minute TTL guard recorded BEFORE socket close suppresses zombie revival
        val guard = AbortedTransferGuard(maxSize = 64, ttlMs = 120_000L)
        val t0 = 10_000L
        guard.markAborted("tx-single-1", t0)
        assertTrue("Aborted transfer must be suppressed immediately", guard.isAborted("tx-single-1", t0 + 5L))
        assertTrue("Still suppressed within 2-min TTL", guard.isAborted("tx-single-1", t0 + 119_000L))
        assertFalse("Expires cleanly after 2-min TTL", guard.isAborted("tx-single-1", t0 + 120_001L))
        assertFalse("Unrelated transfer is not suppressed", guard.isAborted("tx-other", t0 + 5L))

        // LRU eviction keeps guard strictly bounded to 64 entries
        for (i in 0 until 70) {
            guard.markAborted("tx-fill-$i", t0 + 200_000L + i)
        }
        assertFalse("Oldest entry evicted past maxSize=64", guard.isAborted("tx-fill-0", t0 + 200_100L))
        assertTrue("Newest entry retained", guard.isAborted("tx-fill-69", t0 + 200_100L))

        // 2. Single-file 2-way cancel JSON supports omitted or blank batchId + transferId
        val singleCancelOmitted = json.decodeFromString<BatchCancelPayload>(
            """{"fromId":"pc-1","scope":"item","transferId":"tx-single-99","reason":"receiver_cancelled"}""",
        )
        assertEquals("", singleCancelOmitted.batchId)
        assertEquals("tx-single-99", singleCancelOmitted.transferId)
        assertTrue(
            "Single outgoing transfer matches blank-batchId cancel by transferId",
            BeamTransferEngine.matchesRemoteCancel(
                activeBatchId = "tx-single-99",
                activeTransferId = "tx-single-99",
                payload = singleCancelOmitted,
            ),
        )
        assertFalse(
            "Unrelated single outgoing transfer must not match",
            BeamTransferEngine.matchesRemoteCancel(
                activeBatchId = "tx-single-100",
                activeTransferId = "tx-single-100",
                payload = singleCancelOmitted,
            ),
        )

        // 3. Batch item skip matches by batchId OR active transferId
        val batchItemCancel = BatchCancelPayload(
            batchId = "batch-42",
            fromId = "pc-1",
            scope = "item",
            transferId = "tx-item-3",
        )
        assertTrue(
            BeamTransferEngine.matchesRemoteCancel(
                activeBatchId = "batch-42",
                activeTransferId = "tx-item-3",
                payload = batchItemCancel,
            ),
        )
        assertTrue(
            "Matches even when batchId is blank if transferId matches active item",
            BeamTransferEngine.matchesRemoteCancel(
                activeBatchId = "batch-42",
                activeTransferId = "tx-item-3",
                payload = batchItemCancel.copy(batchId = ""),
            ),
        )
    }

    @Test
    fun passiveClipboardImageHashValidationAndEchoGuard() {
        // Wire contract constants
        assertEquals("/beam/clipboard-image", ProtocolConstants.PATH_PEER_CLIPBOARD_IMAGE)
        assertEquals("X-Vela-Clip-Hash", ProtocolConstants.HEADER_CLIP_HASH)
        assertEquals(12 * 1024 * 1024, ProtocolConstants.MAX_CLIPBOARD_IMAGE_BYTES)

        // MIME normalization, extension mapping, and 12 MB cap
        assertEquals("image/png", ClipboardSyncEchoGuard.normalizeImageMime("image/png; charset=binary"))
        assertEquals("image/jpeg", ClipboardSyncEchoGuard.normalizeImageMime("IMAGE/JPG"))
        assertEquals("image/webp", ClipboardSyncEchoGuard.normalizeImageMime("image/webp"))
        assertNull(ClipboardSyncEchoGuard.normalizeImageMime("text/plain"))
        assertEquals("jpg", ClipboardSyncEchoGuard.extensionForImageMime("image/jpeg"))
        assertEquals("webp", ClipboardSyncEchoGuard.extensionForImageMime("image/webp"))
        assertEquals("png", ClipboardSyncEchoGuard.extensionForImageMime("image/png"))
        assertFalse(ClipboardSyncEchoGuard.isWithinImageCap(0))
        assertTrue(ClipboardSyncEchoGuard.isWithinImageCap(1))
        assertTrue(ClipboardSyncEchoGuard.isWithinImageCap(12 * 1024 * 1024))
        assertFalse(ClipboardSyncEchoGuard.isWithinImageCap(12 * 1024 * 1024 + 1))

        // SHA-256 bytes hash + echo-loop suppression (both hash and FileProvider URI)
        val pngStub = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val imgHash = NetworkUtils.sha256HexBytes(pngStub)
        assertEquals(64, imgHash.length)
        assertEquals(imgHash, NetworkUtils.sha256HexBytes(pngStub.copyOf()))

        val guard = ClipboardSyncEchoGuard(windowMs = 8_000L)
        val clipUri = "content://com.veladrop.app.fileprovider/clip_sync/clip_1.png"
        val t0 = 50_000L
        assertFalse(guard.shouldSkipOutgoingHash(imgHash, t0))
        assertFalse(guard.shouldSkipOutgoingUri(clipUri, t0))

        guard.recordIncoming(hash = imgHash, uriString = clipUri, nowMs = t0)
        assertTrue("Incoming hash must not echo back", guard.shouldSkipOutgoingHash(imgHash, t0 + 500L))
        assertTrue("Incoming FileProvider URI must not echo back within window", guard.shouldSkipOutgoingUri(clipUri, t0 + 500L))
        assertFalse("URI echo window expires after 8s", guard.shouldSkipOutgoingUri(clipUri, t0 + 8_001L))

        val secondHash = NetworkUtils.sha256HexBytes(byteArrayOf(1, 2, 3, 4))
        assertFalse("New distinct image hash is allowed", guard.shouldSkipOutgoingHash(secondHash, t0 + 500L))
        guard.markBroadcast(secondHash)
        assertTrue("Already-broadcast hash is deduplicated", guard.shouldSkipOutgoingHash(secondHash, t0 + 10_000L))
    }

    @Test
    fun autoMinimizeGateIgnoresProgressTicksAndSenderPortalTimingsMatchSpec() {
        val gate = AutoMinimizeGate()
        // First progress tick arms the 3.5s countdown once
        assertTrue(
            gate.tryArm(
                activeId = "tx-1",
                isActiveTransfer = true,
                isMinimized = false,
                isMinimizing = false,
                isInteracting = false,
            ),
        )
        // Subsequent 50ms progress ticks for the same transfer must NEVER re-arm / reset countdown
        for (tick in 1..50) {
            assertFalse(
                "Progress tick $tick must not restart auto-minimize timer",
                gate.tryArm(
                    activeId = "tx-1",
                    isActiveTransfer = true,
                    isMinimized = false,
                    isMinimizing = false,
                    isInteracting = false,
                ),
            )
        }
        // Touch pause disarms and blocks re-arming while finger is held down
        gate.disarm()
        assertFalse(
            gate.tryArm(
                activeId = "tx-1",
                isActiveTransfer = true,
                isMinimized = false,
                isMinimizing = false,
                isInteracting = true,
            ),
        )
        // Releasing touch without minimizing re-arms cleanly once
        assertTrue(
            gate.tryArm(
                activeId = "tx-1",
                isActiveTransfer = true,
                isMinimized = false,
                isMinimizing = false,
                isInteracting = false,
            ),
        )
        // While minimized or completed, never arms
        gate.disarm()
        assertFalse(gate.tryArm("tx-1", isActiveTransfer = true, isMinimized = true, isMinimizing = false, isInteracting = false))
        assertFalse(gate.tryArm("tx-1", isActiveTransfer = false, isMinimized = false, isMinimizing = false, isInteracting = false))

        // Tap-to-expand clears minimized + disarms so fresh 3.5s timer arms cleanly once
        assertTrue(gate.tryArm("tx-1", isActiveTransfer = true, isMinimized = false, isMinimizing = false, isInteracting = false))
        // New transfer ID arms cleanly without needing manual disarm
        assertTrue(gate.tryArm("tx-2", isActiveTransfer = true, isMinimized = false, isMinimizing = false, isInteracting = false))

        // v12.1 Sender portal timing contract:
        // 0–520ms suction, 280–980ms impact bloom & rim sweep, 980–1380ms calm exhale pause (400ms), 420ms easeOutCubic collapse
        assertEquals(520, SEND_VACUUM_TOTAL_MS)
        assertEquals(280L, SEND_IMPACT_DELAY_MS)
        assertEquals(700, SEND_IMPACT_INGEST_MS)
        assertEquals(1380L, SEND_PORTAL_HOLD_MS)
        assertEquals(400L, SEND_PORTAL_HOLD_MS - SEND_IMPACT_DELAY_MS - SEND_IMPACT_INGEST_MS)
        assertEquals(420, SEND_PORTAL_COLLAPSE_MS)
    }

    @Test
    fun detectLanInterfaceFilterAndPairedEndpointsIgnoreStaleOffline() {
        // 1. Virtual/VPN/cellular interfaces must be rejected; genuine Wi-Fi/Ethernet/Hotspot accepted
        val rejected = listOf(
            "tun0", "TUN1", "tap0", "rmnet0", "rmnet_data0", "ccmni0",
            "pdp0", "ppp0", "wg0", "tailscale0", "v4-rmnet0", "dummy0", "lo", "",
        )
        for (name in rejected) {
            assertFalse("Expected interface '$name' to be rejected", NetworkUtils.isGenuineLanInterfaceName(name))
        }
        val accepted = listOf("wlan0", "WLAN1", "eth0", "ap0", "swlan0")
        for (name in accepted) {
            assertTrue("Expected interface '$name' to be accepted", NetworkUtils.isGenuineLanInterfaceName(name))
        }

        // 2. Paired peer with STALE online=false must STILL produce direct LAN + Tailscale endpoints
        val stalePairedTs = DeviceRecord(
            deviceId = "pc-1",
            name = "Workstation",
            kind = "pc",
            online = false,
            paired = true,
            lanIp = "192.168.1.50",
            tailscaleIp = "100.64.10.20",
            httpPort = 3102,
            route = ProtocolConstants.VIA_DIRECT_TAILSCALE,
        )
        val tsFirst = BeamTransferEngine.buildDirectEndpoints(stalePairedTs, ProtocolConstants.PATH_PEER_UPLOAD)
        assertEquals(
            listOf(
                ProtocolConstants.VIA_DIRECT_TAILSCALE to "http://100.64.10.20:3102/beam/upload",
                ProtocolConstants.VIA_DIRECT_LAN to "http://192.168.1.50:3102/beam/upload",
            ),
            tsFirst,
        )

        // Blank LAN IP also prefers Tailscale directly even when stale offline
        val blankLanPaired = stalePairedTs.copy(lanIp = "", route = "")
        val tsOnly = BeamTransferEngine.buildDirectEndpoints(blankLanPaired, ProtocolConstants.PATH_PEER_CLIPBOARD)
        assertEquals(
            listOf(ProtocolConstants.VIA_DIRECT_TAILSCALE to "http://100.64.10.20:3102/beam/clipboard"),
            tsOnly,
        )

        // Active LAN route keeps LAN first with Tailscale fallback
        val lanFirst = BeamTransferEngine.buildDirectEndpoints(
            stalePairedTs.copy(online = true, route = ProtocolConstants.VIA_DIRECT_LAN),
            ProtocolConstants.PATH_PEER_CLIPBOARD_IMAGE,
        )
        assertEquals(
            listOf(
                ProtocolConstants.VIA_DIRECT_LAN to "http://192.168.1.50:3102/beam/clipboard-image",
                ProtocolConstants.VIA_DIRECT_TAILSCALE to "http://100.64.10.20:3102/beam/clipboard-image",
            ),
            lanFirst,
        )

        // Unpaired offline peer and always-on vault return no direct endpoints
        assertTrue(
            BeamTransferEngine.buildDirectEndpoints(stalePairedTs.copy(paired = false, online = false), ProtocolConstants.PATH_PEER_UPLOAD).isEmpty(),
        )
        assertTrue(
            BeamTransferEngine.buildDirectEndpoints(stalePairedTs.copy(alwaysOn = true), ProtocolConstants.PATH_PEER_UPLOAD).isEmpty(),
        )

        // Host ordering respects preferTailscale and deduplicates
        assertEquals(
            listOf("100.64.10.20", "192.168.1.50"),
            BeamTransferEngine.orderPeerHosts("192.168.1.50", "100.64.10.20", preferTailscale = true),
        )
        assertEquals(
            listOf("192.168.1.50", "100.64.10.20"),
            BeamTransferEngine.orderPeerHosts("192.168.1.50", "100.64.10.20", preferTailscale = false),
        )
        assertTrue(BeamTransferEngine.isTimeoutFailure(java.net.SocketTimeoutException("connect timed out")))
        assertFalse(BeamTransferEngine.isTimeoutFailure(IllegalStateException("HTTP 401")))

        // 3. Fast-fail LAN (800-900ms) & Tailscale (5000ms) connect timeouts
        assertTrue(BeamTransferEngine.LAN_CONNECT_TIMEOUT_MS in 800L..900L)
        assertEquals(5_000L, BeamTransferEngine.TAILSCALE_CONNECT_TIMEOUT_MS)

        // 4. Self-healing LAN & Tailscale IP sync from /health
        val health = json.decodeFromString<com.veladrop.app.protocol.HealthResponse>(
            """{"ok":true,"deviceId":"pc-1","name":"Workstation-New","service":"vela-desktop","lanIp":"192.168.1.99","tailscaleIp":"100.64.20.30"}""",
        )
        assertEquals("192.168.1.99", health.lanIp)
        assertEquals("100.64.20.30", health.tailscaleIp)

        val basePaired = PairedDeviceRecord(
            deviceId = "pc-1",
            name = "Workstation",
            kind = "pc",
            sharedSecret = "sec-1",
            lanIp = "192.168.1.50",
            tailscaleIp = "100.64.10.20",
            httpPort = 3102,
        )
        val healed = VelaRepository.mergeSelfHealedPeer(
            existing = basePaired,
            updatedName = health.name,
            updatedLanIp = health.lanIp,
            updatedTailscaleIp = health.tailscaleIp,
        )
        assertEquals("Workstation-New", healed.name)
        assertEquals("192.168.1.99", healed.lanIp)
        assertEquals("100.64.20.30", healed.tailscaleIp)

        // Blank, CGNAT, or link-local lanIp must NEVER overwrite saved lanIp; non-CGNAT must NEVER overwrite tailscaleIp
        val preserved = VelaRepository.mergeSelfHealedPeer(
            existing = healed,
            updatedName = "",
            updatedLanIp = "100.64.20.30",
            updatedTailscaleIp = "192.168.1.99",
        )
        assertEquals("Workstation-New", preserved.name)
        assertEquals("192.168.1.99", preserved.lanIp)
        assertEquals("100.64.20.30", preserved.tailscaleIp)
        assertFalse(NetworkUtils.isGenuineLanIp("100.64.20.30"))
        assertFalse(NetworkUtils.isGenuineLanIp("169.254.1.2"))
        assertFalse(NetworkUtils.isGenuineLanIp("127.0.0.1"))
        assertTrue(NetworkUtils.isGenuineLanIp("192.168.1.99"))
        assertTrue(NetworkUtils.isGenuineLanIp("10.0.0.15"))

        // 5. Zero-side-effect pair-check on /beam/clipboard (omitted fromName or malformed JSON never writes raw JSON to clipboard)
        val (pairCheckParsed, pairCheckText) = LocalHttpReceiver.parseClipboardPayload(
            bodyStr = """{"transferId":"pair-check","fromId":"pc-1","text":"","passive":true}""",
            contentType = "application/json; charset=utf-8",
        )
        assertTrue(pairCheckParsed != null)
        assertEquals("pair-check", pairCheckParsed?.transferId)
        assertEquals("pc-1", pairCheckParsed?.fromId)
        assertEquals("", pairCheckText)

        val (badJsonParsed, badJsonText) = LocalHttpReceiver.parseClipboardPayload(
            bodyStr = """{"fromId":"pc-1","broken":""",
            contentType = "application/json",
        )
        assertNull(badJsonParsed)
        assertEquals("Malformed JSON must never fall back to raw clipboard text", "", badJsonText)

        val (plainParsed, plainText) = LocalHttpReceiver.parseClipboardPayload(
            bodyStr = "hello plain clipboard",
            contentType = "text/plain",
        )
        assertNull(plainParsed)
        assertEquals("hello plain clipboard", plainText)
    }

    @Test
    fun runtimePermissionHelperCoversApiLevelsAndFiltersGranted() {
        // 1. Progressive startup: ONLY POST_NOTIFICATIONS on API 33+, ZERO popups on API 26..32
        assertEquals(listOf(android.Manifest.permission.POST_NOTIFICATIONS), MainActivity.startupRuntimePermissions(35))
        assertEquals(listOf(android.Manifest.permission.POST_NOTIFICATIONS), MainActivity.startupRuntimePermissions(33))
        assertTrue(MainActivity.startupRuntimePermissions(32).isEmpty())
        assertTrue(MainActivity.startupRuntimePermissions(30).isEmpty())
        assertTrue(MainActivity.startupRuntimePermissions(28).isEmpty())
        assertTrue(MainActivity.startupRuntimePermissions(26).isEmpty())

        // 2. Just-in-Time Media Gallery permissions across API 26..35
        assertEquals(
            listOf(
                android.Manifest.permission.READ_MEDIA_IMAGES,
                android.Manifest.permission.READ_MEDIA_VIDEO,
            ),
            MainActivity.mediaGalleryRuntimePermissions(33),
        )
        assertEquals(
            listOf(android.Manifest.permission.READ_EXTERNAL_STORAGE),
            MainActivity.mediaGalleryRuntimePermissions(32),
        )
        assertEquals(
            listOf(android.Manifest.permission.READ_EXTERNAL_STORAGE),
            MainActivity.mediaGalleryRuntimePermissions(26),
        )

        // 3. Legacy Downloads write permission ONLY on API 26..28 (API 29+ uses Scoped Storage)
        assertEquals(listOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), MainActivity.legacyStorageWritePermissions(26))
        assertEquals(listOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), MainActivity.legacyStorageWritePermissions(28))
        assertTrue(MainActivity.legacyStorageWritePermissions(29).isEmpty())
        assertTrue(MainActivity.legacyStorageWritePermissions(35).isEmpty())

        // 4. Just-in-Time BLE permissions (API 31+ Bluetooth runtime, API 26..30 Fine Location)
        assertEquals(
            listOf(
                android.Manifest.permission.BLUETOOTH_SCAN,
                android.Manifest.permission.BLUETOOTH_ADVERTISE,
                android.Manifest.permission.BLUETOOTH_CONNECT,
            ),
            MainActivity.bleRuntimePermissions(31),
        )
        assertEquals(
            listOf(android.Manifest.permission.ACCESS_FINE_LOCATION),
            MainActivity.bleRuntimePermissions(30),
        )
        assertEquals(
            listOf(android.Manifest.permission.ACCESS_FINE_LOCATION),
            MainActivity.bleRuntimePermissions(26),
        )

        // 5. Missing startup runtime filter
        assertEquals(
            listOf(android.Manifest.permission.POST_NOTIFICATIONS),
            MainActivity.missingRuntimePermissions(35) { false },
        )
        assertTrue(
            MainActivity.missingRuntimePermissions(35) { it == android.Manifest.permission.POST_NOTIFICATIONS }.isEmpty(),
        )
        assertTrue(MainActivity.missingRuntimePermissions(31) { false }.isEmpty())
    }

    @Test
    fun pairedPeerReinstallDeduplicationEvictsStaleGhosts() {
        val oldTsGhost = PairedDeviceRecord(
            deviceId = "pc-old-ts",
            name = "DeskPC",
            kind = "pc",
            sharedSecret = "sec-old",
            lanIp = "192.168.1.40",
            tailscaleIp = "100.64.10.22",
            httpPort = 3102,
            pairedAt = 1_000L,
        )
        val newTsPeer = PairedDeviceRecord(
            deviceId = "pc-new-ts",
            name = "DeskPC-Renamed",
            kind = "pc",
            sharedSecret = "sec-new",
            lanIp = "192.168.1.41",
            tailscaleIp = "100.64.10.22",
            httpPort = 3102,
            pairedAt = 2_000L,
        )
        val oldLanGhost = PairedDeviceRecord(
            deviceId = "pc-old-lan",
            name = "StudioBox",
            kind = "pc",
            sharedSecret = "sec-lan-1",
            lanIp = "192.168.1.55",
            tailscaleIp = "",
            httpPort = 3102,
            pairedAt = 1_500L,
        )
        val newLanPeer = PairedDeviceRecord(
            deviceId = "pc-new-lan",
            name = "studiobox",
            kind = "pc",
            sharedSecret = "sec-lan-2",
            lanIp = "192.168.1.55",
            tailscaleIp = "",
            httpPort = 3102,
            pairedAt = 3_000L,
        )
        val unrelatedPeer = PairedDeviceRecord(
            deviceId = "phone-other",
            name = "Pixel",
            kind = "phone",
            sharedSecret = "sec-3",
            lanIp = "192.168.1.90",
            tailscaleIp = "100.64.99.9",
            httpPort = 3103,
            pairedAt = 1_200L,
        )

        val deduped = VelaRepository.deduplicatePairedPeers(
            listOf(oldTsGhost, newTsPeer, oldLanGhost, newLanPeer, unrelatedPeer),
        )
        assertEquals(setOf("pc-new-ts", "pc-new-lan", "phone-other"), deduped.map { it.deviceId }.toSet())

        // Upsert on fresh pair removes older ghost sharing tailscaleIp or (name + lanIp + httpPort)
        val afterUpsert = VelaRepository.upsertPairedPeers(
            existing = listOf(oldTsGhost, oldLanGhost, unrelatedPeer),
            incoming = newTsPeer,
        )
        assertEquals(setOf("pc-new-ts", "pc-old-lan", "phone-other"), afterUpsert.map { it.deviceId }.toSet())
        val afterLanUpsert = VelaRepository.upsertPairedPeers(
            existing = afterUpsert,
            incoming = newLanPeer,
        )
        assertEquals(setOf("pc-new-ts", "pc-new-lan", "phone-other"), afterLanUpsert.map { it.deviceId }.toSet())

        // Blank IPs must NOT cause false dedup across distinct peers
        val blankA = PairedDeviceRecord(deviceId = "dev-a", name = "SameName", kind = "pc", sharedSecret = "a", lanIp = "", tailscaleIp = "", httpPort = 3102, pairedAt = 100L)
        val blankB = PairedDeviceRecord(deviceId = "dev-b", name = "SameName", kind = "pc", sharedSecret = "b", lanIp = "", tailscaleIp = "", httpPort = 3102, pairedAt = 200L)
        assertFalse(VelaRepository.isStaleDuplicatePeer(blankA, blankB))
        assertEquals(2, VelaRepository.deduplicatePairedPeers(listOf(blankA, blankB)).size)
    }

    @Test
    fun peerHealthCheckRejectsMismatchedDeviceId() {
        val matching = HealthResponse(
            ok = true,
            deviceId = "pc-new-123",
            name = "Workstation",
            lanIp = "192.168.1.20",
            tailscaleIp = "100.64.10.22",
        )
        val ghostMismatch = matching.copy(deviceId = "pc-reinstalled-999")
        val notOk = matching.copy(ok = false)
        val blankId = matching.copy(deviceId = "")

        assertTrue(VelaRepository.isMatchingPeerHealth("pc-new-123", matching))
        assertFalse(VelaRepository.isMatchingPeerHealth("pc-new-123", ghostMismatch))
        assertFalse(VelaRepository.isMatchingPeerHealth("pc-new-123", notOk))
        assertFalse(VelaRepository.isMatchingPeerHealth("pc-new-123", blankId))
        assertFalse(VelaRepository.isMatchingPeerHealth("pc-new-123", null))
        assertFalse(VelaRepository.isMatchingPeerHealth("", matching))
    }

    @Test
    fun tlsSelfSignedCertGenerationPersistenceAndStrictPinning() {
        val tmpDir = java.nio.file.Files.createTempDirectory("vela-tls-test").toFile()
        try {
            val mgr1 = VelaTlsManager.fromDirectory(tmpDir, "android-test-1")
            val fp1 = mgr1.certFingerprint
            assertEquals(64, fp1.length)
            assertTrue(VelaTlsManager.isValidFingerprint(fp1))
            assertEquals(3, mgr1.identity.certificate.version)
            assertTrue(mgr1.identity.certificate.sigAlgName.uppercase().contains("ECDSA"))
            assertEquals(fp1, VelaTlsManager.sha256Hex(mgr1.identity.certificate.encoded))

            // Reload from persisted PKCS12 keystore -> identical certFingerprint
            val mgr2 = VelaTlsManager.fromDirectory(tmpDir, "android-test-1")
            assertEquals(fp1, mgr2.certFingerprint)

            // Generate a second unrelated identity (forged / MITM peer)
            val forged = VelaTlsManager.generateSelfSignedIdentity("Forged-Peer")
            assertFalse(forged.certFingerprint == fp1)

            // Direct pin verification accepts matching cert & throws SSLPeerUnverifiedException on mismatch
            VelaTlsManager.verifyPinnedCertificate(mgr1.identity.certificate, fp1)
            var mismatchThrown = false
            try {
                VelaTlsManager.verifyPinnedCertificate(forged.certificate, fp1)
            } catch (e: javax.net.ssl.SSLPeerUnverifiedException) {
                mismatchThrown = e.message?.contains("TLS_PIN_MISMATCH") == true
            }
            assertTrue("Expected SSLPeerUnverifiedException(TLS_PIN_MISMATCH)", mismatchThrown)

            // TrustManager accepts matching cert & rejects forged cert
            val tm = VelaTlsManager.createPinnedTrustManager(fp1)
            tm.checkServerTrusted(arrayOf(mgr1.identity.certificate), "EC")
            var tmRejected = false
            try {
                tm.checkServerTrusted(arrayOf(forged.certificate), "EC")
            } catch (e: Exception) {
                tmRejected = VelaTlsManager.isPinMismatchError(e)
            }
            assertTrue("Pinned TrustManager must reject mismatched cert", tmRejected)

            // Live loopback TLS handshake: valid pin succeeds, wrong pin fails hard!
            val server = mgr1.createServerSocket(0)
            val port = server.localPort
            val serverThread = Thread {
                repeat(2) {
                    runCatching {
                        server.accept().use { s ->
                            (s as javax.net.ssl.SSLSocket).startHandshake()
                            s.getOutputStream().write("OK".toByteArray())
                            s.getOutputStream().flush()
                        }
                    }
                }
            }.apply { start() }

            val (goodCtx, _) = VelaTlsManager.createPinnedSslContext(fp1)
            (goodCtx.socketFactory.createSocket("127.0.0.1", port) as javax.net.ssl.SSLSocket).use { sock ->
                sock.soTimeout = 3000
                sock.startHandshake()
                val peerCert = sock.session.peerCertificates.first() as java.security.cert.X509Certificate
                assertEquals(fp1, VelaTlsManager.certificateFingerprint(peerCert))
            }

            val (badCtx, _) = VelaTlsManager.createPinnedSslContext(forged.certFingerprint)
            var badHandshakeFailed = false
            try {
                (badCtx.socketFactory.createSocket("127.0.0.1", port) as javax.net.ssl.SSLSocket).use { sock ->
                    sock.soTimeout = 3000
                    sock.startHandshake()
                }
            } catch (e: Exception) {
                badHandshakeFailed = VelaTlsManager.isPinMismatchError(e) || e is javax.net.ssl.SSLException
            }
            assertTrue("Mismatched TLS pin handshake MUST fail hard", badHandshakeFailed)

            server.close()
            serverThread.join(2000)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun relPathSanitizerRejectsTraversalAndPreservesNestedScopedStorage() {
        // Valid nested paths (including URI-encoded spaces & Windows backslashes)
        val nested = NetworkUtils.sanitizeRelativePath("MyFolder/Sub%20Dir/report%201.pdf")
        assertTrue(nested != null)
        assertEquals("MyFolder/Sub Dir", nested!!.relDir)
        assertEquals("report 1.pdf", nested.fileName)
        assertEquals("MyFolder/Sub Dir/report 1.pdf", nested.relPath)

        val winSlash = NetworkUtils.sanitizeRelativePath("\\Projects\\2026\\notes.txt")
        assertTrue(winSlash != null)
        assertEquals("Projects/2026", winSlash!!.relDir)
        assertEquals("notes.txt", winSlash.fileName)

        // Header encode -> sanitize round-trip
        val encoded = NetworkUtils.encodeRelativePathHeader("Camera Roll/Day 1/IMG 001.jpg")
        assertEquals("Camera%20Roll/Day%201/IMG%20001.jpg", encoded)
        val roundTripped = NetworkUtils.sanitizeRelativePath(encoded)
        assertEquals("Camera Roll/Day 1/IMG 001.jpg", roundTripped?.relPath)

        // Scoped Storage plan skips category sorting and targets Download/Vela/<relDir>/
        val plan = NetworkUtils.planSmartDestination(
            defaultDropDir = VelaConfig.DEFAULT_DROP_DIR,
            rawName = "IMG 001.jpg",
            mime = "image/jpeg",
            sortByCategory = true,
            relPath = roundTripped,
        )
        assertEquals("Download/Vela/Camera Roll/Day 1/", NetworkUtils.mediaStoreRelativePath(plan))
        assertEquals("Download/Vela/Camera Roll/Day 1", plan.folderLabel)

        // Strict path-traversal & illegal input rejection
        assertNull(NetworkUtils.sanitizeRelativePath("../../etc/passwd"))
        assertNull(NetworkUtils.sanitizeRelativePath("MyFolder/../secret.txt"))
        assertNull(NetworkUtils.sanitizeRelativePath("%2e%2e/escape.bin"))
        assertNull(NetworkUtils.sanitizeRelativePath("C:\\Windows\\win.ini"))
        assertNull(NetworkUtils.sanitizeRelativePath("D:evil/file.txt"))
        assertNull(NetworkUtils.sanitizeRelativePath("dir/bad\u0000name.txt"))
        assertNull(NetworkUtils.sanitizeRelativePath(".."))
        assertNull(NetworkUtils.sanitizeRelativePath("   "))
    }

    @Test
    fun chunkUploadResumeAndRecoveryStateMachine() {
        assertEquals(25L * 1024L * 1024L, ProtocolConstants.CHUNK_THRESHOLD_BYTES)
        assertEquals(4 * 1024 * 1024, ProtocolConstants.CHUNK_SIZE_BYTES)
        assertEquals(10, ProtocolConstants.HTTPS_PORT_OFFSET)

        val totalSize = 10L * 1024L * 1024L
        val chunkSize = ProtocolConstants.CHUNK_SIZE_BYTES

        // 1. Normal 200 partial chunk advances offset
        val d1 = BeamTransferEngine.decideChunkResponse(
            httpCode = 200,
            resp = UploadChunkResponse(ok = true, receivedBytes = chunkSize.toLong(), totalSize = totalSize, completed = false),
            requestedOffset = 0L,
            sentLength = chunkSize,
            totalSize = totalSize,
        )
        assertTrue(d1 is BeamTransferEngine.Companion.ChunkStepDecision.Continue)
        assertEquals(chunkSize.toLong(), (d1 as BeamTransferEngine.Companion.ChunkStepDecision.Continue).nextOffset)

        // 2. 409 offset_mismatch syncs to server receivedBytes for clean resume
        val d409 = BeamTransferEngine.decideChunkResponse(
            httpCode = 409,
            resp = UploadChunkResponse(ok = false, receivedBytes = 2L * chunkSize, totalSize = totalSize, error = "offset_mismatch"),
            requestedOffset = chunkSize.toLong(),
            sentLength = chunkSize,
            totalSize = totalSize,
        )
        assertTrue(d409 is BeamTransferEngine.Companion.ChunkStepDecision.RetrySameChunk)
        assertEquals(2L * chunkSize, (d409 as BeamTransferEngine.Companion.ChunkStepDecision.RetrySameChunk).syncedOffset)

        // 3. 422 chunk_hash_mismatch retries at server-truncated offset
        val d422 = BeamTransferEngine.decideChunkResponse(
            httpCode = 422,
            resp = UploadChunkResponse(ok = false, receivedBytes = chunkSize.toLong(), totalSize = totalSize, error = "chunk_hash_mismatch"),
            requestedOffset = chunkSize.toLong(),
            sentLength = chunkSize,
            totalSize = totalSize,
        )
        assertTrue(d422 is BeamTransferEngine.Companion.ChunkStepDecision.RetrySameChunk)
        assertEquals(chunkSize.toLong(), (d422 as BeamTransferEngine.Companion.ChunkStepDecision.RetrySameChunk).syncedOffset)

        // 4. 409 cancelled fails hard without blind retries
        val dCancel = BeamTransferEngine.decideChunkResponse(
            httpCode = 409,
            resp = UploadChunkResponse(ok = false, error = "transfer skipped or batch cancelled"),
            requestedOffset = chunkSize.toLong(),
            sentLength = chunkSize,
            totalSize = totalSize,
        )
        assertTrue(dCancel is BeamTransferEngine.Companion.ChunkStepDecision.FailHard)

        // 5. Final 200 completed=true returns Complete
        val dDone = BeamTransferEngine.decideChunkResponse(
            httpCode = 200,
            resp = UploadChunkResponse(ok = true, receivedBytes = totalSize, totalSize = totalSize, completed = true, filename = "movie.mp4"),
            requestedOffset = 2L * chunkSize,
            sentLength = (totalSize - 2L * chunkSize).toInt(),
            totalSize = totalSize,
        )
        assertTrue(dDone is BeamTransferEngine.Companion.ChunkStepDecision.Complete)
        assertEquals("movie.mp4", (dDone as BeamTransferEngine.Companion.ChunkStepDecision.Complete).response.filename)

        // 6. 500 server error yields FailTransient (triggers backoff + LAN<->Tailscale failover + /beam/upload-status)
        val d500 = BeamTransferEngine.decideChunkResponse(
            httpCode = 500,
            resp = null,
            requestedOffset = 0L,
            sentLength = chunkSize,
            totalSize = totalSize,
        )
        assertTrue(d500 is BeamTransferEngine.Companion.ChunkStepDecision.FailTransient)
    }

    @Test
    fun formatConciseFailureReasonProducesCleanShortLabels() {
        assertEquals("401", BeamTransferEngine.formatConciseFailureReason("""HTTP 401: {"ok":false,"error":"device not paired"}"""))
        assertEquals("TLS mismatch", BeamTransferEngine.formatConciseFailureReason("TLS_PIN_MISMATCH: expected=aaa actual=bbb"))
        assertEquals("TLS required", BeamTransferEngine.formatConciseFailureReason("""HTTP 426: {"ok":false,"error":"tls_required"}"""))
        assertEquals("timeout", BeamTransferEngine.formatConciseFailureReason("java.net.SocketTimeoutException: connect timed out"))
        assertEquals("unreachable", BeamTransferEngine.formatConciseFailureReason("failed to connect to /192.168.0.103 (port 3112): ECONNREFUSED"))
        assertEquals("500", BeamTransferEngine.formatConciseFailureReason("HTTP 500: Internal Server Error"))
        assertEquals("", BeamTransferEngine.formatConciseFailureReason(null))
    }

    @Test
    fun abruptClientSocketResetDoesNotCrashOrStopListener() {
        val ss = java.net.ServerSocket(0)
        val port = ss.localPort
        val caughtErrors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val healthyResponses = java.util.concurrent.atomic.AtomicInteger(0)

        val serverThread = Thread {
            repeat(2) {
                val client = ss.accept()
                LocalHttpReceiver.runClientSafely(
                    socket = client,
                    onError = { err -> caughtErrors += err },
                ) { s ->
                    s.soTimeout = 2000
                    val input = BufferedInputStream(s.getInputStream())
                    val line = LocalHttpReceiver.readAsciiLineStrict(input) ?: return@runClientSafely
                    if (line.startsWith("GET /health")) {
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nOK".toByteArray())
                        out.flush()
                        healthyResponses.incrementAndGet()
                    }
                }
            }
        }.apply { start() }

        // Client 1: send partial line and force abrupt TCP RST (SO_LINGER=0)
        java.net.Socket("127.0.0.1", port).use { rstSock ->
            rstSock.setSoLinger(true, 0)
            rstSock.getOutputStream().write("GET /half".toByteArray())
            rstSock.getOutputStream().flush()
        }

        // Client 2: healthy request MUST still be accepted and answered cleanly
        java.net.Socket("127.0.0.1", port).use { okSock ->
            okSock.soTimeout = 2000
            okSock.getOutputStream().write("GET /health HTTP/1.1\r\n\r\n".toByteArray())
            okSock.getOutputStream().flush()
            val resp = okSock.getInputStream().bufferedReader().readText()
            assertTrue("Listener must survive abrupt RST and answer next client", resp.contains("200 OK"))
        }

        serverThread.join(3000)
        ss.close()
        assertEquals(1, healthyResponses.get())
    }

    @Test
    fun offlineQrEncoderGeneratesValidSquareMatrixAndFinders() {
        val url = "http://192.168.0.105:3103/drop?pin=482910"
        val qrL = OfflineQrEncoder.encode(url, QrEccLevel.L)
        assertTrue("Version must be in 1..6", qrL.version in 1..6)
        assertEquals(17 + 4 * qrL.version, qrL.size)
        assertEquals(qrL.size * qrL.size, qrL.modules.size)

        // Verify all 3 7x7 finder corners (outer ring dark, inner 3x3 dark, ring-1 light)
        val finderOrigins = listOf(0 to 0, (qrL.size - 7) to 0, 0 to (qrL.size - 7))
        for ((ox, oy) in finderOrigins) {
            for (dy in 0..6) {
                for (dx in 0..6) {
                    val expectedDark = dx == 0 || dx == 6 || dy == 0 || dy == 6 || (dx in 2..4 && dy in 2..4)
                    assertEquals("Finder mismatch at ($ox+$dx,$oy+$dy)", expectedDark, qrL.isDark(ox + dx, oy + dy))
                }
            }
        }

        // Verify dark/light balance is reasonable (not degenerate all-black / all-white)
        val darkCount = qrL.modules.count { it }
        val ratio = darkCount.toDouble() / qrL.modules.size.toDouble()
        assertTrue("QR dark ratio should be balanced (got $ratio)", ratio in 0.25..0.75)

        // ECC M also encodes cleanly
        val qrM = OfflineQrEncoder.encode("http://10.0.0.5:3103/drop", QrEccLevel.M)
        assertTrue(qrM.version in 1..6)
        assertEquals(17 + 4 * qrM.version, qrM.size)
    }

    @Test
    fun webDropManagerPinAuthExpiryAndSharedFilesFlow() {
        val mgr = WebDropManager()
        val t0 = 1_700_000_000_000L

        // Inactive by default
        assertFalse(mgr.isActive(t0))
        assertEquals(WebDropAuthResult.Inactive, mgr.authenticatePin("192.168.0.20", "123456", t0))
        assertFalse(mgr.validateSessionToken("anything", t0))
        assertTrue(mgr.renderDropHtml("Garnet", t0).contains("inactive", ignoreCase = true))

        // Start session -> 6-digit PIN + active HTML with zero external CDNs
        val started = mgr.start(t0)
        assertTrue(started.active)
        assertEquals(6, started.pin.length)
        assertTrue(started.pin.all { it.isDigit() })
        val html = mgr.renderDropHtml("Garnet", t0)
        assertFalse("Offline Web Drop HTML must not load external CDNs", html.contains("https://"))
        assertFalse("Offline Web Drop HTML must not load external CDNs", html.contains("http://"))

        // Wrong PIN fails and triggers rate limit after 10 tries
        val wrongPin = if (started.pin == "000000") "999999" else "000000"
        repeat(10) {
            assertEquals(WebDropAuthResult.InvalidPin, mgr.authenticatePin("192.168.0.21", wrongPin, t0 + it))
        }
        assertEquals(WebDropAuthResult.RateLimited, mgr.authenticatePin("192.168.0.21", started.pin, t0 + 15))

        // Valid PIN from non-rate-limited client returns sessionToken
        val auth = mgr.authenticatePin("192.168.0.22", started.pin, t0 + 20)
        assertTrue(auth is WebDropAuthResult.Success)
        val token = (auth as WebDropAuthResult.Success).sessionToken
        assertTrue(token.length >= 32)
        assertTrue(mgr.validateSessionToken(token, t0 + 30))
        assertFalse(mgr.validateSessionToken("wrong-token", t0 + 30))

        // Shared file staging & removal
        val shared = mgr.addSharedFile("deck.pdf", "application/pdf", 2048L)
        assertEquals(1, mgr.listSharedFiles(t0 + 40).size)
        assertEquals("deck.pdf", mgr.findSharedFile(shared.id, t0 + 40)?.name)
        mgr.removeSharedFile(shared.id)
        assertTrue(mgr.listSharedFiles(t0 + 50).isEmpty())

        // Auto-expires after 15 minutes
        val after15m = t0 + WebDropManager.SESSION_DURATION_MS + 1L
        assertFalse(mgr.isActive(after15m))
        assertFalse(mgr.validateSessionToken(token, after15m))
        assertEquals(WebDropAuthResult.Inactive, mgr.authenticatePin("192.168.0.22", started.pin, after15m))

        // Explicit stop invalidates active session immediately
        val s2 = mgr.start(t0 + 100)
        val ok2 = mgr.authenticatePin("192.168.0.22", s2.pin, t0 + 110) as WebDropAuthResult.Success
        assertTrue(mgr.validateSessionToken(ok2.sessionToken, t0 + 120))
        mgr.stop()
        assertFalse(mgr.validateSessionToken(ok2.sessionToken, t0 + 130))
    }

    @Test
    fun guestModeSingleUseTokenExpiryAndNonPersistence() {
        val store = GuestTokenStore()
        val t0 = 1_700_100_000_000L

        assertFalse(store.isGuestModeActive(t0))
        assertEquals(0, store.guestExpiresInSec(t0))

        val expiresAt = store.setGuestMode(true, t0)
        assertEquals(t0 + ProtocolConstants.GUEST_MODE_DURATION_MS, expiresAt)
        assertTrue(store.isGuestModeActive(t0 + 1_000L))
        assertEquals(599, store.guestExpiresInSec(t0 + 1_000L))

        val token = store.mintSingleUseToken(
            transferId = "tx-guest-1",
            fromDeviceId = "phone-stranger",
            fromName = "Visitor Phone",
            nowMs = t0 + 2_000L,
        )
        // Wrong transferId rejected
        assertNull(store.validateGuestToken(token, "tx-other", consume = false, nowMs = t0 + 3_000L))
        // Non-consuming peek succeeds (for chunked upload-status / intermediate chunks)
        val peek = store.validateGuestToken(token, "tx-guest-1", consume = false, nowMs = t0 + 3_000L)
        assertEquals("Visitor Phone", peek?.fromName)
        // Consuming validation succeeds ONCE and burns the token immediately
        val consumed = store.validateGuestToken(token, "tx-guest-1", consume = true, nowMs = t0 + 4_000L)
        assertEquals("tx-guest-1", consumed?.transferId)
        assertNull("Guest token must be strictly single-use", store.validateGuestToken(token, "tx-guest-1", consume = false, nowMs = t0 + 5_000L))

        // Guest mode expires cleanly after 10 minutes
        assertFalse(store.isGuestModeActive(t0 + ProtocolConstants.GUEST_MODE_DURATION_MS + 1L))
        assertEquals(0, store.guestExpiresInSec(t0 + ProtocolConstants.GUEST_MODE_DURATION_MS + 1L))

        // Token expires after TTL even if unused
        val token2 = store.mintSingleUseToken("tx-guest-2", "p2", "Guest 2", nowMs = t0, ttlMs = 300_000L)
        assertNull(store.validateGuestToken(token2, "tx-guest-2", consume = false, nowMs = t0 + 300_001L))
    }

    @Test
    fun extractSingleHandoffUrlValidatesStrictlyAndThresholdMatches8Mb() {
        assertEquals("https://github.com/org/repo?tab=1", NetworkUtils.extractSingleHandoffUrl("  https://github.com/org/repo?tab=1  "))
        assertEquals("http://192.168.0.10:8080/drop", NetworkUtils.extractSingleHandoffUrl("http://192.168.0.10:8080/drop"))
        assertEquals("http://localhost:3000", NetworkUtils.extractSingleHandoffUrl("http://localhost:3000"))
        assertEquals("github.com", NetworkUtils.extractHandoffDomain("https://www.github.com/org/repo"))

        // Reject unsafe schemes, multi-line, sentences, and non-URLs
        assertNull(NetworkUtils.extractSingleHandoffUrl("javascript:alert(1)"))
        assertNull(NetworkUtils.extractSingleHandoffUrl("file:///etc/passwd"))
        assertNull(NetworkUtils.extractSingleHandoffUrl("data:text/html,<h1>hi</h1>"))
        assertNull(NetworkUtils.extractSingleHandoffUrl("check https://example.com"))
        assertNull(NetworkUtils.extractSingleHandoffUrl("https://example.com\nhttps://other.com"))
        assertNull(NetworkUtils.extractSingleHandoffUrl("hello world"))
        assertNull(NetworkUtils.extractSingleHandoffUrl("   "))
        assertNull(NetworkUtils.extractSingleHandoffUrl(null))

        // Small-file seamless outgoing portal threshold is strictly 8 MB
        assertEquals(8L * 1024L * 1024L, SMALL_FILE_SEAMLESS_PORTAL_MAX_BYTES)
    }

    @Test
    fun cacheHygieneCleansStagedDropFilesAndPrunesStartupCaches() {
        val root = java.nio.file.Files.createTempDirectory("vela-cache-hygiene").toFile()
        try {
            // 1. Immediate drop_stage cleanup deletes staged file & timestamp parent dir, NEVER touches external files
            val stageParent = java.io.File(root, "drop_stage/1700000000").apply { mkdirs() }
            val stagedFile = java.io.File(stageParent, "big_clip.mp4").apply { writeBytes(ByteArray(1024)) }
            val externalFile = java.io.File(root, "keep_outside.txt").apply { writeText("keep") }

            val removed = CacheHygiene.cleanupStagedDropFiles(root, listOf(stagedFile, externalFile))
            assertEquals(1, removed)
            assertFalse("Staged drop file must be deleted immediately", stagedFile.exists())
            assertFalse("Empty drop_stage timestamp parent dir must be deleted", stageParent.exists())
            assertTrue("External non-staged file must NEVER be deleted", externalFile.exists())

            // 2. Startup prune: drop_stage > 5m, vela-partial > 24h, clip_sync keep max 10 newest
            val nowMs = 1_750_000_000_000L
            val freshStage = java.io.File(root, "drop_stage/fresh").apply {
                mkdirs()
                java.io.File(this, "a.bin").writeText("fresh")
                setLastModified(nowMs - 60_000L)
            }
            val staleStage = java.io.File(root, "drop_stage/stale").apply {
                mkdirs()
                java.io.File(this, "b.bin").writeText("stale")
                setLastModified(nowMs - CacheHygiene.DROP_STAGE_MAX_AGE_MS - 1_000L)
            }
            val freshPartial = java.io.File(root, "vela-partial/tx_fresh.part").apply {
                parentFile?.mkdirs()
                writeText("ok")
                setLastModified(nowMs - 2L * 3_600_000L)
            }
            val stalePartial = java.io.File(root, "vela-partial/tx_stale.part").apply {
                parentFile?.mkdirs()
                writeText("old")
                setLastModified(nowMs - CacheHygiene.PARTIAL_MAX_AGE_MS - 1_000L)
            }
            val clipDir = java.io.File(root, "clip_sync").apply { mkdirs() }
            val clipFiles = (1..14).map { idx ->
                java.io.File(clipDir, "clip_$idx.png").apply {
                    writeText("img-$idx")
                    setLastModified(nowMs - (15 - idx) * 1_000L)
                }
            }

            val stats = CacheHygiene.pruneStartupCache(root, nowMs)
            assertEquals(1, stats.dropStageDeleted)
            assertEquals(1, stats.partialDeleted)
            assertEquals(4, stats.clipSyncDeleted)
            assertTrue(freshStage.exists())
            assertFalse(staleStage.exists())
            assertTrue(freshPartial.exists())
            assertFalse(stalePartial.exists())
            assertEquals(10, clipDir.listFiles()?.size ?: 0)
            // Newest 10 (indices 5..14) must survive, oldest 4 (1..4) must be pruned
            assertFalse(clipFiles[0].exists())
            assertFalse(clipFiles[3].exists())
            assertTrue(clipFiles[4].exists())
            assertTrue(clipFiles[13].exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun bleDirectUltraCloseSustainedLockApproach58DbmAndBeaconSeenRateLimit() {
        val ownHash = BleBeaconCodec.hashDeviceIdHex("android-self-v201")
        val peerBeacon = BleBeaconCodec.decode(
            BleBeaconCodec.encode(
                deviceId = "pc-desk-v201",
                isPc = true,
                hasPairedPeers = false,
                lanIp = "192.168.0.103",
                httpPort = 3102,
                nonce = 77,
            ),
        )!!
        val sm = BleProximityStateMachine(ownHash)

        // 1. Direct sustained ultra-close (-54 dBm, delta == 0) locks at >= 800ms and enters COOLDOWN
        var t = 5_000L
        assertNull(sm.onSample(peerBeacon, -54, t)) // 0ms
        t += 200L; assertNull(sm.onSample(peerBeacon, -54, t)) // 200ms
        t += 200L; assertNull(sm.onSample(peerBeacon, -54, t)) // 400ms
        t += 200L; assertNull(sm.onSample(peerBeacon, -54, t)) // 600ms (< 800ms)
        t += 200L
        val directLock = sm.onSample(peerBeacon, -54, t) // 800ms >= 800ms -> LOCK!
        assertTrue("Direct sustained -54 dBm (>=800ms) must trigger proximity lock", directLock != null)
        assertEquals(ProximityPeerPhase.COOLDOWN, sm.phaseOf(peerBeacon.deviceIdHashHex, t))
        // Follow-up sample during cooldown must NOT re-trigger
        assertNull(sm.onSample(peerBeacon, -50, t + 1_000L))

        // 2. After cooldown, approach gesture settling at ~-57.2 dBm (strictly between -58 and -56) locks at >= 450ms
        t += BleProximityStateMachine.COOLDOWN_MS + 100L
        assertNull(sm.onSample(peerBeacon, -72, t))
        t += 200L; assertNull(sm.onSample(peerBeacon, -64, t))
        t += 200L; assertNull(sm.onSample(peerBeacon, -56, t))
        t += 200L; assertNull(sm.onSample(peerBeacon, -54, t)) // ema=-60.88 -> APPROACHING
        t += 200L; assertNull(sm.onSample(peerBeacon, -55, t)) // ema=-58.82
        t += 200L; assertNull(sm.onSample(peerBeacon, -55, t)) // ema=-57.48 >= -58 -> starts 450ms hold
        t += 250L; assertNull(sm.onSample(peerBeacon, -57, t)) // 250ms < 450ms
        t += 250L
        val approachLock = sm.onSample(peerBeacon, -57, t) // 500ms >= 450ms -> LOCK!
        assertTrue("Approach holding >= -58 dBm for >= 450ms must trigger lock", approachLock != null)
        assertEquals(ProximityPeerPhase.COOLDOWN, sm.phaseOf(peerBeacon.deviceIdHashHex, t))

        // 3. 8-second per-deviceIdHash rate limit on onBeaconSeen
        val throttle = BleBeaconSeenThrottle()
        val h1 = peerBeacon.deviceIdHashHex
        val h2 = BleBeaconCodec.hashDeviceIdHex("phone-guest-v201")
        assertTrue(throttle.shouldEmit(h1, 10_000L))
        assertFalse(throttle.shouldEmit(h1, 14_000L))
        assertFalse(throttle.shouldEmit(h1, 17_999L))
        assertTrue("Different peer hash must not be blocked", throttle.shouldEmit(h2, 10_100L))
        assertTrue("Same peer hash must emit again at >= 8000ms", throttle.shouldEmit(h1, 18_000L))
    }

    @Test
    fun nfcHceRecentTouchDefaultPauseWindowIs2500Ms() {
        val t0 = 50_000L
        VelaNfcHceService.markRecentHceTouch(t0)
        assertEquals(t0, VelaNfcHceService.lastTouchedAtMs)
        assertTrue(VelaNfcHceService.wasTouchedRecently(nowMs = t0 + 1_200L))
        assertTrue(VelaNfcHceService.wasTouchedRecently(nowMs = t0 + 2_500L))
        assertFalse(VelaNfcHceService.wasTouchedRecently(nowMs = t0 + 2_501L))
    }

    @Test
    fun quickGalleryAlbumAggregationPaginationAndMultiSelectOrdering() {
        // 1. Album aggregation ignores blanks, sums counts, keeps max modified timestamp, sorts recency -> count -> name
        val albums = VelaRepository.aggregateAndSortAlbums(
            listOf(
                "Screenshots" to 100L,
                "Camera" to 250L,
                "Camera" to 180L,
                "   " to 999L,
                "WhatsApp Images" to 250L,
                "WhatsApp Images" to 210L,
                "WhatsApp Images" to 220L,
                "Download" to 50L,
            ),
        )
        assertEquals(4, albums.size)
        // WhatsApp Images & Camera tie on latestModifiedSec=250 -> WhatsApp Images wins on count (3 vs 2)
        assertEquals("WhatsApp Images", albums[0].name)
        assertEquals(3, albums[0].count)
        assertEquals(250L, albums[0].latestModifiedSec)
        assertEquals("Camera", albums[1].name)
        assertEquals(2, albums[1].count)
        assertEquals("Screenshots", albums[2].name)
        assertEquals(1, albums[2].count)
        assertEquals("Download", albums[3].name)

        // 2. 60-item pagination across 145 older media items
        val allItems = (1..145).map { "img_$it" }
        val (p0, off1, more1) = VelaRepository.paginateSlice(allItems, offset = 0, pageSize = VelaRepository.GALLERY_PAGE_SIZE)
        assertEquals(60, p0.size)
        assertEquals("img_1", p0.first())
        assertEquals("img_60", p0.last())
        assertEquals(60, off1)
        assertTrue(more1)

        val (p1, off2, more2) = VelaRepository.paginateSlice(allItems, offset = off1, pageSize = VelaRepository.GALLERY_PAGE_SIZE)
        assertEquals(60, p1.size)
        assertEquals("img_61", p1.first())
        assertEquals("img_120", p1.last())
        assertEquals(120, off2)
        assertTrue(more2)

        val (p2, off3, more3) = VelaRepository.paginateSlice(allItems, offset = off2, pageSize = VelaRepository.GALLERY_PAGE_SIZE)
        assertEquals(25, p2.size)
        assertEquals("img_121", p2.first())
        assertEquals("img_145", p2.last())
        assertEquals(145, off3)
        assertFalse(more3)

        val (pEnd, _, moreEnd) = VelaRepository.paginateSlice(allItems, offset = off3, pageSize = VelaRepository.GALLERY_PAGE_SIZE)
        assertTrue(pEnd.isEmpty())
        assertFalse(moreEnd)

        // 3. Multi-select numbered order preserves insertion order and re-indexes cleanly on deselect
        var sel = emptyList<String>()
        sel = VelaRepository.toggleMultiSelectOrder(sel, "img_10")
        sel = VelaRepository.toggleMultiSelectOrder(sel, "vid_22")
        sel = VelaRepository.toggleMultiSelectOrder(sel, "img_35")
        assertEquals(listOf("img_10", "vid_22", "img_35"), sel)
        sel = VelaRepository.toggleMultiSelectOrder(sel, "vid_22")
        assertEquals(listOf("img_10", "img_35"), sel)
        sel = VelaRepository.toggleMultiSelectOrder(sel, "img_99")
        assertEquals(listOf("img_10", "img_35", "img_99"), sel)
    }

    @Test
    fun quickBeamMediaTimestampNormalizationSortingVisibilityAndOnlineTargetOrdering() {
        val nowSec = 1_765_200_000L // Dec 2025 realistic epoch

        // 1. 13-digit ms -> sec normalization, bogus future (> now + 300s) demoted to 0L, negative -> 0L
        assertEquals(nowSec - 10L, VelaRepository.normalizeMediaTimestampSec((nowSec - 10L) * 1000L, nowSec))
        assertEquals(nowSec + 250L, VelaRepository.normalizeMediaTimestampSec(nowSec + 250L, nowSec))
        assertEquals(0L, VelaRepository.normalizeMediaTimestampSec(nowSec + 301L, nowSec))
        assertEquals(0L, VelaRepository.normalizeMediaTimestampSec((nowSec + 86_400L) * 1000L, nowSec))
        assertEquals(0L, VelaRepository.normalizeMediaTimestampSec(-5L, nowSec))

        // 2. Fresh DATE_ADDED always beats old 2025/corrupt DATE_MODIFIED and bogus future timestamps;
        //    numeric mediaId tie-break NEVER biases "vid_" over "img_"!
        val freshScreenshot = QuickBeamItem(
            id = "img_90050",
            label = "Screenshot_now.png",
            subtitle = "1.2 MB",
            kind = "image",
            mediaId = 90050L,
            dateAddedSec = VelaRepository.normalizeMediaTimestampSec(nowSec - 10L, nowSec),
            dateModifiedSec = nowSec - 10L,
        )
        val sameSecOlderVideo = QuickBeamItem(
            id = "vid_80010",
            label = "Screenrecord_old.mp4",
            subtitle = "12 MB",
            kind = "video",
            mediaId = 80010L,
            dateAddedSec = VelaRepository.normalizeMediaTimestampSec(nowSec - 10L, nowSec),
            dateModifiedSec = nowSec, // bumped mtime must NOT beat newer mediaId/DATE_ADDED!
        )
        val restoredJan2025 = QuickBeamItem(
            id = "img_10020",
            label = "POCO_X7_Jan2025.jpg",
            subtitle = "400 KB",
            kind = "image",
            mediaId = 10020L,
            dateAddedSec = VelaRepository.normalizeMediaTimestampSec(1_736_400_000L, nowSec),
            dateModifiedSec = nowSec, // restored mtime must NOT beat fresh DATE_ADDED!
        )
        val corruptFuture = QuickBeamItem(
            id = "vid_999999",
            label = "Corrupt_2099.mp4",
            subtitle = "5 MB",
            kind = "video",
            mediaId = 999999L,
            dateAddedSec = VelaRepository.normalizeMediaTimestampSec(4_070_908_800L, nowSec),
            dateModifiedSec = 4_070_908_800L,
        )

        val sorted = VelaRepository.sortQuickBeamMedia(
            listOf(corruptFuture, restoredJan2025, sameSecOlderVideo, freshScreenshot),
        )
        assertEquals(
            listOf("img_90050", "vid_80010", "img_10020", "vid_999999"),
            sorted.map { it.id },
        )

        // 3. Visibility filter excludes trashed, pending, zero-byte, dotfiles, and .thumbnails paths
        assertTrue(VelaRepository.isVisibleQuickBeamMedia("Screenshot_1.png", "Pictures/Screenshots/", 12345L, 0, 0))
        assertFalse(VelaRepository.isVisibleQuickBeamMedia("Screenshot_1.png", "Pictures/Screenshots/", 12345L, isTrashed = 1, isPending = 0))
        assertFalse(VelaRepository.isVisibleQuickBeamMedia("Screenshot_1.png", "Pictures/Screenshots/", 12345L, isTrashed = 0, isPending = 1))
        assertFalse(VelaRepository.isVisibleQuickBeamMedia("empty.jpg", "DCIM/Camera/", 0L, 0, 0))
        assertFalse(VelaRepository.isVisibleQuickBeamMedia(".trashed-123-img.jpg", "Pictures/Screenshots/", 4096L, 0, 0))
        assertFalse(VelaRepository.isVisibleQuickBeamMedia("thumb_1.jpg", "DCIM/.thumbnails/", 4096L, 0, 0))
        assertFalse(VelaRepository.isVisibleQuickBeamMedia("cache.jpg", ".hidden/folder/", 4096L, 0, 0))

        // 4. Online target devices ALWAYS sort strictly before offline devices (even if activeTargetId is offline!)
        val offlineVivo = DeviceRecord(deviceId = "vivo-1", name = "Vivo V2322", kind = "phone", online = false, paired = true)
        val onlinePc = DeviceRecord(deviceId = "pc-1", name = "MyBookHypeAMD", kind = "pc", online = true, paired = true)
        val offlineArch = DeviceRecord(deviceId = "arch-1", name = "Arch-Syid", kind = "pc", online = false, paired = true)
        val onlineAlpha = DeviceRecord(deviceId = "mac-1", name = "AlphaBook", kind = "pc", online = true, paired = true)

        val orderedTargets = VelaRepository.sortQuickTargetDevices(
            devices = listOf(offlineVivo, onlinePc, offlineArch, onlineAlpha),
            activeTargetId = "vivo-1", // offline active target must NEVER jump ahead of online devices!
        )
        assertEquals(
            listOf("mac-1", "pc-1", "vivo-1", "arch-1"),
            orderedTargets.map { it.deviceId },
        )

        // When activeTargetId IS online, it sorts first among online devices
        val orderedWithOnlineActive = VelaRepository.sortQuickTargetDevices(
            devices = listOf(offlineVivo, onlinePc, offlineArch, onlineAlpha),
            activeTargetId = "pc-1",
        )
        assertEquals(
            listOf("pc-1", "mac-1", "arch-1", "vivo-1"),
            orderedWithOnlineActive.map { it.deviceId },
        )
    }

    @Test
    fun mediaStoreSqlSortOrderEveryColumnDescAndMillisSplitMerge() {
        // 1. Explicit SQL sort order MUST mark EVERY column DESC (never "date_added, _id DESC")
        val sqlOrder = VelaRepository.buildMediaStoreSortOrder()
        val parts = sqlOrder.split(",").map { it.trim() }
        assertEquals(2, parts.size)
        assertTrue("First sort column must be date_added DESC, got: $sqlOrder", parts[0].equals("date_added DESC", ignoreCase = true))
        assertTrue("Second sort column must be _id DESC, got: $sqlOrder", parts[1].equals("_id DESC", ignoreCase = true))
        assertTrue("Every column in ORDER BY must explicitly specify DESC", parts.all { it.endsWith(" DESC", ignoreCase = true) })

        // 2. 13-digit ms MotionCam rows merged into 10-digit primary rows land in their exact chronological slot
        val nowSec = 1_796_809_000L
        val newestVid = QuickBeamItem(
            id = "vid_500",
            label = "Screenrecord_fresh.mp4",
            subtitle = "4 MB",
            kind = "video",
            mediaId = 500L,
            dateAddedSec = VelaRepository.normalizeMediaTimestampSec(nowSec - 30L, nowSec),
        )
        val olderVid = QuickBeamItem(
            id = "vid_200",
            label = "Older_clip.mp4",
            subtitle = "8 MB",
            kind = "video",
            mediaId = 200L,
            dateAddedSec = VelaRepository.normalizeMediaTimestampSec(nowSec - 5_000_000L, nowSec),
        )
        // MotionCam video with 13-digit ms timestamp recorded ~4.7M sec ago (between newestVid and olderVid)
        val motionCamRawMs = (nowSec - 4_700_000L) * 1000L + 143L
        val motionCamVid = QuickBeamItem(
            id = "vid_350",
            label = "MotionCam_RAW.mp4",
            subtitle = "180 MB",
            kind = "video",
            bucketName = "MotionCam",
            mediaId = 350L,
            dateAddedSec = VelaRepository.normalizeMediaTimestampSec(motionCamRawMs, nowSec),
        )
        // Corrupt future 13-digit ms timestamp must demote to 0L (bottom)
        val bogusFutureMsVid = QuickBeamItem(
            id = "vid_999",
            label = "Corrupt_future_ms.mp4",
            subtitle = "2 MB",
            kind = "video",
            mediaId = 999L,
            dateAddedSec = VelaRepository.normalizeMediaTimestampSec((nowSec + 86_400L) * 1000L, nowSec),
        )

        val merged = VelaRepository.mergeMillisSplitMedia(
            primarySecItems = listOf(newestVid, olderVid),
            millisNormalizedItems = listOf(motionCamVid, bogusFutureMsVid, newestVid), // duplicate newestVid ignored
            limit = 4,
        )
        assertEquals(
            listOf("vid_500", "vid_350", "vid_200", "vid_999"),
            merged.map { it.id },
        )

        // Limit cap respected cleanly
        val capped = VelaRepository.mergeMillisSplitMedia(
            primarySecItems = listOf(newestVid, olderVid),
            millisNormalizedItems = listOf(motionCamVid, bogusFutureMsVid),
            limit = 2,
        )
        assertEquals(listOf("vid_500", "vid_350"), capped.map { it.id })
    }

    @Test
    fun directShareShortcutPlanningRankingDedupeAndTargetResolution() {
        val selfDev = DeviceRecord(deviceId = "self-phone", name = "Garnet", kind = "phone", online = true, paired = true)
        val unpaired = DeviceRecord(deviceId = "stranger", name = "StrangerPC", kind = "pc", online = true, paired = false)
        val offlinePhone = DeviceRecord(deviceId = "vivo-1", name = "Vivo V2322", kind = "phone", online = false, paired = true)
        val onlinePc = DeviceRecord(deviceId = "pc-1", name = "Workstation", kind = "pc", online = true, paired = true)
        val onlineAlpha = DeviceRecord(deviceId = "mac-1", name = "AlphaBook", kind = "pc", online = true, paired = true)
        val onlineDup = DeviceRecord(deviceId = "pc-1", name = "Workstation", kind = "pc", online = true, paired = true)
        val offlineLinux = DeviceRecord(deviceId = "arch-1", name = "ArchBox", kind = "pc", online = false, paired = true)

        val all = listOf(selfDev, unpaired, offlinePhone, onlinePc, onlineAlpha, onlineDup, offlineLinux)

        // 1. Online paired devices rank first starting at rank 0 (active online device = rank 0), self & unpaired excluded, duplicates removed
        val specs = com.veladrop.app.data.DirectShareShortcutManager.planShortcuts(
            devices = all,
            selfDeviceId = "self-phone",
            activeTargetId = "pc-1",
            maxShortcuts = 8,
        )
        assertEquals(listOf("pc-1", "mac-1", "arch-1", "vivo-1"), specs.map { it.deviceId })
        assertEquals(listOf(0, 1, 2, 3), specs.map { it.rank })
        assertEquals("vela_peer_pc-1", specs[0].shortcutId)
        assertTrue(specs[0].online)
        assertTrue(specs[1].online)
        assertFalse(specs[2].online)
        assertFalse(specs[3].online)

        // 2. Offline activeTargetId NEVER jumps ahead of online devices
        val offlineActiveSpecs = com.veladrop.app.data.DirectShareShortcutManager.planShortcuts(
            devices = all,
            selfDeviceId = "self-phone",
            activeTargetId = "vivo-1",
            maxShortcuts = 8,
        )
        assertEquals(listOf("mac-1", "pc-1", "vivo-1", "arch-1"), offlineActiveSpecs.map { it.deviceId })
        assertEquals(0, offlineActiveSpecs[0].rank)

        // 3. Max shortcut cap enforced cleanly
        val capped = com.veladrop.app.data.DirectShareShortcutManager.planShortcuts(
            devices = all,
            selfDeviceId = "self-phone",
            activeTargetId = "pc-1",
            maxShortcuts = 2,
        )
        assertEquals(2, capped.size)
        assertEquals(listOf("pc-1", "mac-1"), capped.map { it.deviceId })

        // 4. Deterministic signature changes when online state flips, stays identical otherwise
        val sig1 = com.veladrop.app.data.DirectShareShortcutManager.signatureOf(specs)
        val sigSame = com.veladrop.app.data.DirectShareShortcutManager.signatureOf(specs.toList())
        assertEquals(sig1, sigSame)
        val flipped = specs.map { if (it.deviceId == "pc-1") it.copy(online = false) else it }
        assertNotEquals(sig1, com.veladrop.app.data.DirectShareShortcutManager.signatureOf(flipped))

        // 5. Shortcut ID round-trip & direct target resolution (shortcut ID, explicit extra, unknown safety)
        assertEquals("vela_peer_pc-1", com.veladrop.app.data.DirectShareShortcutManager.shortcutIdFor("pc-1"))
        assertEquals("pc-1", com.veladrop.app.data.DirectShareShortcutManager.deviceIdFromShortcutId("vela_peer_pc-1"))
        assertNull(com.veladrop.app.data.DirectShareShortcutManager.deviceIdFromShortcutId("other_id"))
        assertNull(com.veladrop.app.data.DirectShareShortcutManager.deviceIdFromShortcutId(null))

        val peers = listOf(onlinePc, onlineAlpha, offlinePhone)
        assertEquals(
            onlinePc,
            com.veladrop.app.data.DirectShareShortcutManager.resolveDirectTarget("vela_peer_pc-1", null, peers),
        )
        assertEquals(
            offlinePhone,
            com.veladrop.app.data.DirectShareShortcutManager.resolveDirectTarget(null, "vivo-1", peers),
        )
        assertNull(
            com.veladrop.app.data.DirectShareShortcutManager.resolveDirectTarget("vela_peer_unknown", null, peers),
        )
    }

    @Test
    fun processTextExtractionAndOnlineTargetResolution() {
        // 1. Extraction trims whitespace and ignores null / empty / blank strings
        assertNull(ProcessTextBeamActivity.extractProcessText(null))
        assertNull(ProcessTextBeamActivity.extractProcessText(""))
        assertNull(ProcessTextBeamActivity.extractProcessText("   \n\t  "))
        assertEquals("https://example.com", ProcessTextBeamActivity.extractProcessText("  https://example.com \n"))

        // 2. Target resolution prefers online active paired device, ignores self/unpaired/offline
        val selfDev = DeviceRecord(deviceId = "self-1", name = "Garnet", kind = "phone", online = true, paired = true)
        val stranger = DeviceRecord(deviceId = "stranger", name = "StrangerPC", kind = "pc", online = true, paired = false)
        val offlinePc = DeviceRecord(deviceId = "pc-off", name = "OfflinePC", kind = "pc", online = false, paired = true)
        val onlinePc = DeviceRecord(deviceId = "pc-1", name = "Workstation", kind = "pc", online = true, paired = true)
        val onlineOther = DeviceRecord(deviceId = "pc-2", name = "AlphaPC", kind = "pc", online = true, paired = true)
        val alwaysOn = DeviceRecord(deviceId = "srv-1", name = "Vault", kind = "server", online = true, paired = true, alwaysOn = true)

        assertEquals(
            onlinePc,
            ProcessTextBeamActivity.resolveProcessTextTarget(
                allDevices = listOf(selfDev, stranger, offlinePc, onlineOther, onlinePc, alwaysOn),
                selfDeviceId = "self-1",
                activeTargetId = "pc-1",
            ),
        )
        // Offline active target falls back to online paired peer
        assertEquals(
            onlineOther,
            ProcessTextBeamActivity.resolveProcessTextTarget(
                allDevices = listOf(selfDev, stranger, offlinePc, onlineOther, alwaysOn),
                selfDeviceId = "self-1",
                activeTargetId = "pc-off",
            ),
        )
        // Returns null when no paired peer is online
        assertNull(
            ProcessTextBeamActivity.resolveProcessTextTarget(
                allDevices = listOf(selfDev, stranger, offlinePc),
                selfDeviceId = "self-1",
                activeTargetId = "pc-off",
            ),
        )
    }

    @Test
    fun legacyDownloadsApi26To28VsScopedStorageApi29Plus() {
        assertFalse(NetworkUtils.usesScopedMediaStore(26))
        assertFalse(NetworkUtils.usesScopedMediaStore(28))
        assertTrue(NetworkUtils.usesScopedMediaStore(29))
        assertTrue(NetworkUtils.usesScopedMediaStore(35))

        val downloadsRoot = java.io.File("/storage/emulated/0/Download")
        val photoPlan = NetworkUtils.planSmartDestination(
            defaultDropDir = VelaConfig.DEFAULT_DROP_DIR,
            rawName = "shot.jpg",
            mime = "image/jpeg",
            sortByCategory = true,
        )
        val legacyPhotoDir = NetworkUtils.planLegacyDownloadsDir(downloadsRoot, photoPlan, relPath = null)
        assertEquals(
            java.io.File("/storage/emulated/0/Download/Vela/Images").path,
            legacyPhotoDir.path,
        )

        val flatPlan = NetworkUtils.planSmartDestination(
            defaultDropDir = VelaConfig.DEFAULT_DROP_DIR,
            rawName = "archive.zip",
            mime = "application/zip",
            sortByCategory = false,
        )
        val legacyFlatDir = NetworkUtils.planLegacyDownloadsDir(downloadsRoot, flatPlan, relPath = null)
        assertEquals(
            java.io.File("/storage/emulated/0/Download/Vela").path,
            legacyFlatDir.path,
        )

        val nestedRel = NetworkUtils.sanitizeRelativePath("ProjectX/docs/spec.pdf")
        assertTrue(nestedRel != null)
        val nestedPlan = NetworkUtils.planSmartDestination(
            defaultDropDir = VelaConfig.DEFAULT_DROP_DIR,
            rawName = "spec.pdf",
            mime = "application/pdf",
            sortByCategory = true,
            relPath = nestedRel,
        )
        val legacyNestedDir = NetworkUtils.planLegacyDownloadsDir(downloadsRoot, nestedPlan, relPath = nestedRel)
        assertEquals(
            java.io.File("/storage/emulated/0/Download/Vela/ProjectX/docs").path,
            legacyNestedDir.path,
        )
    }

    @Test
    fun cancelNoticePlanningSingleVsBatchAndFlagReset() {
        // 1. Single-file cancel (activeBatchId == activeItemTransferId == tid) produces batchId="", scope="all", transferId=tid
        //    Snapshot taken BEFORE activeCall.cancel() stays valid even if IO finally clears active fields immediately after!
        var activeBatchId: String? = "tx-single-42"
        var activeItemTransferId: String? = "tx-single-42"
        val singleSpec = BeamTransferEngine.planCancelNotice(
            requestedBatchId = null,
            activeBatchId = activeBatchId,
            activeItemTransferId = activeItemTransferId,
        )
        // Simulate IO coroutine finally clearing active fields right after snapshot
        activeBatchId = null
        activeItemTransferId = null
        assertEquals(
            BeamTransferEngine.Companion.CancelNoticeSpec(
                batchId = "",
                scope = "all",
                transferId = "tx-single-42",
                reason = "user_cancelled",
            ),
            singleSpec,
        )

        // Single-file cancel with explicit requestedBatchId == tid also produces single spec (scope="all")
        assertEquals(
            BeamTransferEngine.Companion.CancelNoticeSpec(
                batchId = "",
                scope = "all",
                transferId = "tx-single-99",
                reason = "user_cancelled",
            ),
            BeamTransferEngine.planCancelNotice(
                requestedBatchId = "tx-single-99",
                activeBatchId = "tx-single-99",
                activeItemTransferId = "tx-single-99",
            ),
        )

        // 2. Multi-file batch cancel (activeBatchId != activeItemTransferId) produces batchId=bid, scope="all", transferId=null
        val batchSpec = BeamTransferEngine.planCancelNotice(
            requestedBatchId = "batch-77",
            activeBatchId = "batch-77",
            activeItemTransferId = "batch-77-item-0",
        )
        assertEquals(
            BeamTransferEngine.Companion.CancelNoticeSpec(
                batchId = "batch-77",
                scope = "all",
                transferId = null,
                reason = "user_cancelled",
            ),
            batchSpec,
        )
        assertEquals(
            batchSpec,
            BeamTransferEngine.planCancelNotice(
                requestedBatchId = null,
                activeBatchId = "batch-77",
                activeItemTransferId = null,
            ),
        )

        // Idle / no active ID returns null cleanly
        assertNull(BeamTransferEngine.planCancelNotice(null, null, null))

        // 3. Next transfer after cancel resets cancelRequested & itemSkipRequested cleanly
        val cancelFlag = java.util.concurrent.atomic.AtomicBoolean(true)
        val skipFlag = java.util.concurrent.atomic.AtomicBoolean(true)
        val remoteFlag = java.util.concurrent.atomic.AtomicBoolean(true)
        BeamTransferEngine.resetCancelFlags(cancelFlag, skipFlag, remoteFlag)
        assertFalse(cancelFlag.get())
        assertFalse(skipFlag.get())
        assertFalse(remoteFlag.get())
    }

    @Test
    fun setupCardVisibilityMatrix() {
        assertTrue(VelaConfig.shouldShowSetupCard(hasOverlayPermission = false, hasBatteryExemption = true, setupCardDismissed = false))
        assertTrue(VelaConfig.shouldShowSetupCard(hasOverlayPermission = true, hasBatteryExemption = false, setupCardDismissed = false))
        assertTrue(VelaConfig.shouldShowSetupCard(hasOverlayPermission = false, hasBatteryExemption = false, setupCardDismissed = false))
        assertFalse(VelaConfig.shouldShowSetupCard(hasOverlayPermission = true, hasBatteryExemption = true, setupCardDismissed = false))

        assertFalse(VelaConfig.shouldShowSetupCard(hasOverlayPermission = false, hasBatteryExemption = false, setupCardDismissed = true))
        assertFalse(VelaConfig.shouldShowSetupCard(hasOverlayPermission = false, hasBatteryExemption = true, setupCardDismissed = true))
        assertFalse(VelaConfig.shouldShowSetupCard(hasOverlayPermission = true, hasBatteryExemption = false, setupCardDismissed = true))
        assertFalse(VelaConfig.shouldShowSetupCard(hasOverlayPermission = true, hasBatteryExemption = true, setupCardDismissed = true))
    }

    @Test
    fun cancelStatesPreserveOverlayForPortalSwallow() {
        // 1. Incoming single cancel keeps state in-place as completed=true, ok=false, error="Cancelled" (not null)
        val activeSingle = IncomingBeamState(
            transferId = "tx-single-in-1",
            fromId = "pc-1",
            fromName = "Workstation",
            kind = "file",
            filename = "clip.mp4",
            mime = "video/mp4",
            sizeBytes = 24_000_000L,
            sentBytes = 6_000_000L,
            pct = 25,
            completed = false,
            ok = true,
        )
        val guard = AbortedTransferGuard()
        guard.markAborted(activeSingle.transferId, 5_000L)
        assertTrue(guard.isAborted(activeSingle.transferId, 5_100L))

        val cancelledSingle = VelaRepository.reduceCancelIncomingSingle(
            cur = activeSingle,
            transferId = activeSingle.transferId,
            reason = "Cancelled",
            nowMs = 5_010L,
        )
        assertTrue(cancelledSingle != null)
        assertEquals(activeSingle.transferId, cancelledSingle!!.transferId)
        assertTrue(cancelledSingle.completed)
        assertFalse(cancelledSingle.ok)
        assertEquals("Cancelled", cancelledSingle.error)

        // Mismatched transferId does not clobber another active incoming transfer
        val untouched = VelaRepository.reduceCancelIncomingSingle(
            cur = activeSingle,
            transferId = "tx-other",
            reason = "Cancelled",
            nowMs = 5_020L,
        )
        assertEquals(activeSingle, untouched)

        // 2. Incoming batch cancel with 0 completed files builds cancelled swallow state instead of 0ms poof
        val announce = BatchAnnouncePayload(
            batchId = "b-cancel-0",
            fromId = "pc-1",
            fromName = "Workstation",
            totalFiles = 2,
            totalBytes = 12_000_000L,
            items = listOf(
                BatchAnnounceItem(0, "t-0", "a.jpg", "image/jpeg", "image", 6_000_000L, null),
                BatchAnnounceItem(1, "t-1", "b.jpg", "image/jpeg", "image", 6_000_000L, null),
            ),
        )
        val activeBatch = VelaRepository.reduceBatchAnnounce(announce, ProtocolConstants.VIA_DIRECT_LAN, 6_000L)
        val cancelledBatch = VelaRepository.buildCancelledEmptyBatch(activeBatch, "receiver_cancelled", 6_050L)
        assertTrue(cancelledBatch.cancelled)
        assertTrue(cancelledBatch.finished)
        assertEquals(0, cancelledBatch.completedCount)
        assertTrue(cancelledBatch.items.all { it.status == BatchItemStatus.CANCELLED })

        // 3. Outgoing batch cancel with completedFiles == 0 preserves cancelled OutgoingBatchState instead of nulling
        val activeOut = OutgoingBatchState(
            batchId = "out-batch-1",
            targetDeviceId = "pc-1",
            targetName = "Workstation",
            totalFiles = 3,
            completedFiles = 0,
            currentTransferId = "out-item-0",
            currentFilename = "video.mp4",
            sentBytes = 2_000_000L,
            totalBytes = 40_000_000L,
            pct = 5,
            cancelled = false,
            completed = false,
            ok = true,
        )
        val cancelledOut = BeamTransferEngine.reduceCancelOutgoingBatch(activeOut, "Cancelled", 7_000L)
        assertEquals("out-batch-1", cancelledOut.batchId)
        assertEquals(0, cancelledOut.completedFiles)
        assertTrue(cancelledOut.cancelled)
        assertTrue(cancelledOut.completed)
        assertFalse(cancelledOut.ok)
        assertEquals("Cancelled", cancelledOut.error)
    }

    @Test
    fun resolveFriendlyDeviceNameWaterfall() {
        // 1. Redmi 9 raw codename in Settings.Global.DEVICE_NAME upgraded via ro.product.marketname
        assertEquals(
            "Redmi 9",
            VelaConfig.resolveFriendlyDeviceName(
                globalDeviceName = "M2004J19G",
                marketProps = listOf("Redmi 9", null, null, null, null, null, null),
                bluetoothName = "M2004J19G",
                manufacturer = "Xiaomi",
                model = "M2004J19G",
            ),
        )

        // 2. Custom user DEVICE_NAME always wins over marketing props
        assertEquals(
            "HP Vael",
            VelaConfig.resolveFriendlyDeviceName(
                globalDeviceName = "HP Vael",
                marketProps = listOf("Redmi 9"),
                bluetoothName = "Redmi 9",
                manufacturer = "Xiaomi",
                model = "M2004J19G",
            ),
        )

        // 3. Oppo / Oplus marketing name beats raw CPH2585
        assertEquals(
            "OPPO Reno11 5G",
            VelaConfig.resolveFriendlyDeviceName(
                globalDeviceName = "CPH2585",
                marketProps = listOf("", null, null, "OPPO Reno11 5G", null, null, null),
                bluetoothName = null,
                manufacturer = "OPPO",
                model = "CPH2585",
            ),
        )

        // 4. Vivo marketing name beats raw V2322
        assertEquals(
            "vivo V30",
            VelaConfig.resolveFriendlyDeviceName(
                globalDeviceName = null,
                marketProps = listOf(null, null, null, null, null, "vivo V30", null),
                bluetoothName = "V2322",
                manufacturer = "vivo",
                model = "V2322",
            ),
        )

        // 5. Android 8-11 Bluetooth name fallback when market props absent
        assertEquals(
            "Galaxy S10",
            VelaConfig.resolveFriendlyDeviceName(
                globalDeviceName = "SM-G973F",
                marketProps = emptyList(),
                bluetoothName = "Galaxy S10",
                manufacturer = "samsung",
                model = "SM-G973F",
            ),
        )

        // 6. Final fallback to clean Manufacturer + Model (and Android Phone if model blank)
        assertEquals(
            "Google Pixel 8",
            VelaConfig.resolveFriendlyDeviceName(
                globalDeviceName = null,
                marketProps = emptyList(),
                bluetoothName = null,
                manufacturer = "google",
                model = "Pixel 8",
            ),
        )
        assertEquals(
            "Android Phone",
            VelaConfig.resolveFriendlyDeviceName(
                globalDeviceName = null,
                marketProps = emptyList(),
                bluetoothName = null,
                manufacturer = "",
                model = "",
            ),
        )

        // 7. Redmi 9 codename ("lancelot" / "Xiaomi M2004J19G") upgraded via miui_device_name or getprop marketname
        assertEquals(
            "Redmi 9",
            VelaConfig.resolveFriendlyDeviceName(
                globalDeviceName = "lancelot",
                marketProps = emptyList(),
                bluetoothName = "lancelot",
                manufacturer = "Xiaomi",
                model = "M2004J19G",
                miuiDeviceName = "Redmi 9",
                device = "lancelot",
            ),
        )
        assertEquals(
            "Redmi 9",
            VelaConfig.resolveFriendlyDeviceName(
                globalDeviceName = "Xiaomi lancelot",
                marketProps = listOf("Redmi 9"),
                bluetoothName = "M2004J19G",
                manufacturer = "Xiaomi",
                model = "M2004J19G",
                miuiDeviceName = "Xiaomi M2004J19G",
                device = "lancelot",
            ),
        )

        // 8. Non-custom saved raw model ("Xiaomi CPH2585") auto-upgrades; custom user rename always preserved
        assertEquals(
            "Redmi Note 13 Pro 5G",
            VelaConfig.resolveSavedOrDefaultDeviceName(
                saved = "Xiaomi CPH2585",
                isCustom = false,
                defaultResolved = "Redmi Note 13 Pro 5G",
                manufacturer = "Xiaomi",
                model = "2312DRA50G",
                device = "garnet",
            ),
        )
        assertEquals(
            "Redmi 9",
            VelaConfig.resolveSavedOrDefaultDeviceName(
                saved = "lancelot",
                isCustom = false,
                defaultResolved = "Redmi 9",
                manufacturer = "Xiaomi",
                model = "M2004J19G",
                device = "lancelot",
            ),
        )
        assertEquals(
            "V",
            VelaConfig.resolveSavedOrDefaultDeviceName(
                saved = "V",
                isCustom = true,
                defaultResolved = "Redmi 9",
                manufacturer = "Xiaomi",
                model = "M2004J19G",
                device = "lancelot",
            ),
        )
    }

    @Test
    fun offlineDeviceModelCatalogResolvesModelsAndRespectsPriority() {
        val assetFile = listOf(
            java.io.File("src/main/assets/${DeviceModelCatalog.ASSET_NAME}"),
            java.io.File("app/src/main/assets/${DeviceModelCatalog.ASSET_NAME}"),
        ).firstOrNull { it.isFile }
        assertTrue("Expected real ${DeviceModelCatalog.ASSET_NAME} asset file to exist", assetFile != null)
        assertTrue("Catalog gzip must stay <= 200 KB", assetFile!!.length() <= 200 * 1024L)

        fun lookup(model: String): String? =
            assetFile.inputStream().use { DeviceModelCatalog.lookupModelName(it, model) }

        assertEquals("Redmi 9", lookup("M2004J19C"))
        assertEquals("Redmi 9", lookup("m2004j19c"))
        assertEquals("Redmi 9", lookup("M2004J19G"))
        assertEquals("Redmi Note 13 Pro 5G", lookup("2312DRA50G"))
        assertEquals("POCO X6 5G", lookup("23122PCD1G"))
        assertEquals("Galaxy S24 Ultra", lookup("SM-S928B"))
        assertNull(lookup("ZZZZ-NONEXISTENT-9999"))

        // SELinux-sandboxed Redmi 9 (getprop & miui_device_name empty) resolves cleanly via Layer 2 catalog
        assertEquals(
            "Redmi 9",
            VelaConfig.resolveFriendlyDeviceName(
                globalDeviceName = "M2004J19C",
                marketProps = emptyList(),
                bluetoothName = "M2004J19C",
                manufacturer = "Xiaomi",
                model = "M2004J19C",
                miuiDeviceName = null,
                device = "galahad",
                catalogModelName = lookup("M2004J19C"),
            ),
        )

        // Custom user DEVICE_NAME (Layer 1) always beats Layer 2 catalog
        assertEquals(
            "HP Vael",
            VelaConfig.resolveFriendlyDeviceName(
                globalDeviceName = "HP Vael",
                marketProps = emptyList(),
                bluetoothName = null,
                manufacturer = "Xiaomi",
                model = "M2004J19C",
                miuiDeviceName = null,
                device = "galahad",
                catalogModelName = lookup("M2004J19C"),
            ),
        )

        // Future model absent from catalog falls through to Layer 3 getprop cleanly
        assertEquals(
            "Redmi Note 16 Pro",
            VelaConfig.resolveFriendlyDeviceName(
                globalDeviceName = "2601DRA99G",
                marketProps = listOf("Redmi Note 16 Pro"),
                bluetoothName = null,
                manufacturer = "Xiaomi",
                model = "2601DRA99G",
                miuiDeviceName = null,
                device = "future",
                catalogModelName = lookup("2601DRA99G"),
            ),
        )
    }

    @Test
    fun apkDetectionMimeGuessAndStagedCachePruneWork() {
        assertTrue(NetworkUtils.isApkFile("Vela-2.1.8-android.apk", null))
        assertTrue(NetworkUtils.isApkFile("app-release.APK", "application/octet-stream"))
        assertTrue(NetworkUtils.isApkFile("download", NetworkUtils.APK_MIME))
        assertFalse(NetworkUtils.isApkFile("photo.jpg", "image/jpeg"))
        assertEquals(NetworkUtils.APK_MIME, NetworkUtils.guessMimeFromName("Vela-2.1.8-android.apk"))

        val root = java.nio.file.Files.createTempDirectory("vela-apk-cache-test").toFile()
        try {
            val apkDir = java.io.File(root, CacheHygiene.APK_INSTALL_DIR).apply { mkdirs() }
            val now = 10_000_000L
            val stale = java.io.File(apkDir, "old.apk").apply {
                writeBytes(byteArrayOf(1, 2, 3))
                setLastModified(now - CacheHygiene.APK_INSTALL_MAX_AGE_MS - 1_000L)
            }
            val fresh = java.io.File(apkDir, "fresh.apk").apply {
                writeBytes(byteArrayOf(4, 5, 6))
                setLastModified(now - 5_000L)
            }
            val stats = CacheHygiene.pruneStartupCache(root, nowMs = now)
            assertEquals(1, stats.apkInstallDeleted)
            assertFalse(stale.exists())
            assertTrue(fresh.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}

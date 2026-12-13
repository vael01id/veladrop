package com.veladrop.app

import com.veladrop.app.net.ContinuityWebcamStreamer
import com.veladrop.app.protocol.ProtocolConstants
import com.veladrop.app.protocol.WebcamControlPayload
import com.veladrop.app.protocol.WebcamControlResponse
import com.veladrop.app.protocol.WebcamRequestPayload
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinuityWebcamTest {
    @Test
    fun uprightRotationMatchesCamera2SensorAndDisplayOrientation() {
        // Back camera (sensor 90): portrait (display 0) -> 90, landscape (display 90) -> 0
        assertEquals(90, ContinuityWebcamStreamer.computeUprightRotation(90, 0, isFront = false, manualOffset = 0))
        assertEquals(0, ContinuityWebcamStreamer.computeUprightRotation(90, 90, isFront = false, manualOffset = 0))
        assertEquals(180, ContinuityWebcamStreamer.computeUprightRotation(90, 270, isFront = false, manualOffset = 0))

        // Front camera (sensor 270): portrait (display 0) -> 270, landscape (display 90) -> 0
        assertEquals(270, ContinuityWebcamStreamer.computeUprightRotation(270, 0, isFront = true, manualOffset = 0))
        assertEquals(0, ContinuityWebcamStreamer.computeUprightRotation(270, 90, isFront = true, manualOffset = 0))

        // Manual rotate +90 wraps cleanly mod 360
        assertEquals(0, ContinuityWebcamStreamer.computeUprightRotation(270, 0, isFront = true, manualOffset = 90))
        assertEquals(180, ContinuityWebcamStreamer.computeUprightRotation(90, 0, isFront = false, manualOffset = 90))
    }

    @Test
    fun webcamProtocolPayloadsRoundTripCleanly() {
        val req = WebcamRequestPayload(
            sessionId = "sess-1",
            action = "start",
            fromId = "pc-1",
            fromName = "Vela PC",
            streamPort = 54321,
            sessionToken = "abcdef0123456789",
            width = 1920,
            height = 1080,
            fps = 60,
            bitrateKbps = 8000,
            facing = "back",
            rotation = 0,
        )
        val reqJson = ProtocolConstants.json.encodeToString(req)
        assertEquals(req, ProtocolConstants.json.decodeFromString<WebcamRequestPayload>(reqJson))

        val ctrl = WebcamControlPayload(action = "start", facing = "front", width = 1280, height = 720, fps = 60)
        val ctrlJson = ProtocolConstants.json.encodeToString(ctrl)
        assertEquals(ctrl, ProtocolConstants.json.decodeFromString<WebcamControlPayload>(ctrlJson))

        val resp = ProtocolConstants.json.decodeFromString<WebcamControlResponse>(
            """{"ok":true,"sessionId":"s1","streamPort":55555,"sessionToken":"tok","width":1920,"height":1080,"fps":60,"bitrateKbps":8000,"facing":"back"}""",
        )
        assertTrue(resp.ok)
        assertEquals(55555, resp.streamPort)
        assertEquals("tok", resp.sessionToken)
    }
}

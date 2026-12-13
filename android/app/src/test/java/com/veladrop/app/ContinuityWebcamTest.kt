package com.veladrop.app

import android.view.Surface
import com.veladrop.app.net.ContinuityWebcamStreamer
import com.veladrop.app.protocol.ProtocolConstants
import com.veladrop.app.protocol.WebcamControlPayload
import com.veladrop.app.protocol.WebcamControlResponse
import com.veladrop.app.protocol.WebcamRequestPayload
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinuityWebcamTest {
    @Test
    fun uprightRotationMatchesCamera2SensorAndDisplayOrientation() {
        // Back camera (sensor 90): portrait (display 0) -> 90, landscape left (90) -> 0, landscape right (270) -> 180
        assertEquals(90, ContinuityWebcamStreamer.computeUprightRotation(90, 0, isFront = false, manualOffset = 0))
        assertEquals(0, ContinuityWebcamStreamer.computeUprightRotation(90, 90, isFront = false, manualOffset = 0))
        assertEquals(180, ContinuityWebcamStreamer.computeUprightRotation(90, 270, isFront = false, manualOffset = 0))

        // Front camera (sensor 270): portrait (display 0) -> 270, landscape left (90) -> 0, landscape right (270) -> 180
        assertEquals(270, ContinuityWebcamStreamer.computeUprightRotation(270, 0, isFront = true, manualOffset = 0))
        assertEquals(0, ContinuityWebcamStreamer.computeUprightRotation(270, 90, isFront = true, manualOffset = 0))
        assertEquals(180, ContinuityWebcamStreamer.computeUprightRotation(270, 270, isFront = true, manualOffset = 0))

        // Manual rotate +90 wraps cleanly mod 360
        assertEquals(0, ContinuityWebcamStreamer.computeUprightRotation(270, 0, isFront = true, manualOffset = 90))
        assertEquals(180, ContinuityWebcamStreamer.computeUprightRotation(90, 0, isFront = false, manualOffset = 90))
    }

    @Test
    fun previewTransformPreservesAspectRatioAndMirrorsFrontCamera() {
        // Portrait 9:20 phone (1080x2400) showing 1280x720 back camera (sensor 90)
        val portraitBack = ContinuityWebcamActivity.computePreviewTransformParams(
            viewWidth = 1080,
            viewHeight = 2400,
            previewWidth = 1280,
            previewHeight = 720,
            sensorOrientation = 90,
            displayRotation = Surface.ROTATION_0,
            isFront = false,
        )
        assertNotNull(portraitBack)
        assertEquals(720f, portraitBack!!.naturalWidth, 0.01f)
        assertEquals(1280f, portraitBack.naturalHeight, 0.01f)
        assertEquals(0f, portraitBack.rotationDegrees, 0.01f)
        assertEquals(2400f / 1280f, portraitBack.uniformScale, 0.001f)
        assertFalse(portraitBack.mirrorHorizontal)

        // Landscape left (2400x1080) showing 1280x720 front camera (sensor 270)
        val landscapeFront = ContinuityWebcamActivity.computePreviewTransformParams(
            viewWidth = 2400,
            viewHeight = 1080,
            previewWidth = 1280,
            previewHeight = 720,
            sensorOrientation = 270,
            displayRotation = Surface.ROTATION_90,
            isFront = true,
        )
        assertNotNull(landscapeFront)
        assertEquals(-90f, landscapeFront!!.rotationDegrees, 0.01f)
        assertEquals(2400f / 1280f, landscapeFront.uniformScale, 0.001f)
        assertFalse(landscapeFront.mirrorHorizontal)

        // Gravity orientation hysteresis mapping (CW device degrees -> Surface.ROTATION_*)
        assertEquals(Surface.ROTATION_0, ContinuityWebcamActivity.mapSensorDegreesToSurfaceRotation(0))
        assertEquals(Surface.ROTATION_270, ContinuityWebcamActivity.mapSensorDegreesToSurfaceRotation(90))
        assertEquals(Surface.ROTATION_180, ContinuityWebcamActivity.mapSensorDegreesToSurfaceRotation(180))
        assertEquals(Surface.ROTATION_90, ContinuityWebcamActivity.mapSensorDegreesToSurfaceRotation(270))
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

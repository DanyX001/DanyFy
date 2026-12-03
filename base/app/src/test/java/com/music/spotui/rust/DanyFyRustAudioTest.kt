package com.music.spotui.rust

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class DanyFyRustAudioTest {
    @Test
    fun rustLibraryLoadsAndReportsVersion() {
        assertTrue("libdanyfy_rust.so should be loaded", DanyFyRustAudio.available)
        val ver = DanyFyRustAudio.versionOrNull()
        assertNotNull(ver)
        assertTrue("unexpected version: $ver", ver!!.startsWith("danyfy-rust-audio 1.0.0"))
    }

    @Test
    fun widevinePsshExtractionMatchesMp4Spec() {
        val widevineUuid = byteArrayOf(
            0xed.toByte(), 0xef.toByte(), 0x8b.toByte(), 0xa9.toByte(),
            0x79, 0xd6.toByte(), 0x4a, 0xce.toByte(),
            0xa3.toByte(), 0xc8.toByte(), 0x27, 0xdc.toByte(),
            0xd5.toByte(), 0x1d, 0x21, 0xed.toByte(),
        )
        val payload = byteArrayOf(1, 2, 3, 4)
        val psshSize = 8 + 4 + 16 + 4 + payload.size
        val psshBox = ByteBuffer.allocate(psshSize).apply {
            putInt(psshSize)
            put("pssh".toByteArray(Charsets.ISO_8859_1))
            putInt(0) // version & flags
            put(widevineUuid)
            putInt(payload.size)
            put(payload)
        }.array()

        val moovSize = 8 + psshSize
        val initChunk = ByteBuffer.allocate(16 + moovSize).apply {
            putInt(16)
            put("ftyp".toByteArray(Charsets.ISO_8859_1))
            putLong(0L)
            putInt(moovSize)
            put("moov".toByteArray(Charsets.ISO_8859_1))
            put(psshBox)
        }.array()

        val extracted = DanyFyRustAudio.nativeExtractWidevinePssh(initChunk)
        assertNotNull(extracted)
        assertArrayEquals(psshBox, extracted)
        assertNull(DanyFyRustAudio.nativeExtractWidevinePssh(ByteArray(16)))
    }

    @Test
    fun nativeArtworkPaletteAndBlurExecuteCleanly() {
        val w = 48
        val h = 48
        val pixels = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            when {
                x < w / 2 && y < h / 2 -> 0xFFE63946.toInt()
                x >= w / 2 && y < h / 2 -> 0xFF457B9D.toInt()
                x < w / 2 -> 0xFF2A9D8F.toInt()
                else -> 0xFFF4A261.toInt()
            }
        }
        val colors = DanyFyRustAudio.nativeExtractArtworkColors(pixels, w, h)
        assertNotNull(colors)
        assertEquals(6, colors!!.size)
        assertTrue(colors.slice(0..3).toSet().size >= 3)

        val blurPixels = IntArray(32 * 32) { 0xFF000000.toInt() }
        for (y in 8 until 24) for (x in 8 until 24) blurPixels[y * 32 + x] = 0xFFFFFFFF.toInt()
        assertTrue(DanyFyRustAudio.nativeBlurArgb(blurPixels, 32, 32, 4))
        val edgeR = (blurPixels[16 * 32 + 7] ushr 16) and 0xFF
        val centerR = (blurPixels[16 * 32 + 16] ushr 16) and 0xFF
        assertTrue("expected blurred edge between dark and bright: edge=$edgeR center=$centerR", edgeR in 25 until centerR)
        assertFalse(DanyFyRustAudio.nativeBlurArgb(blurPixels, 32, 32, 0))
    }

    @Test
    fun nativeSoundCheckNormalizesDirectBuffers() {
        val handle = DanyFyRustAudio.nativeSoundCheckCreate()
        assertTrue(handle != 0L)
        try {
            val sr = 48_000
            val frames = 36_000
            DanyFyRustAudio.nativeSoundCheckConfigure(handle, 2, sr, true)
            val inBuf = ByteBuffer.allocateDirect(frames * 8).order(ByteOrder.nativeOrder())
            val outBuf = ByteBuffer.allocateDirect(frames * 8).order(ByteOrder.nativeOrder())
            for (i in 0 until frames) {
                val s = (sin(2.0 * PI * 440.0 * i / sr) * 0.04).toFloat()
                inBuf.putFloat(s)
                inBuf.putFloat(s)
            }
            inBuf.flip()
            assertTrue(
                DanyFyRustAudio.nativeSoundCheckProcessDirect(
                    handle = handle,
                    inBuf = inBuf,
                    inPos = 0,
                    outBuf = outBuf,
                    outPos = 0,
                    frames = frames,
                    active = true,
                ),
            )
            var lateOutPeak = 0f
            for (i in (frames / 2) until frames) {
                lateOutPeak = maxOf(lateOutPeak, abs(outBuf.getFloat(i * 8)))
            }
            assertTrue("expected native SoundCheck gain boost: $lateOutPeak", lateOutPeak > 0.06f)
        } finally {
            DanyFyRustAudio.nativeSoundCheckDestroy(handle)
        }
    }

    @Test
    fun nativeDownscaleAndBlurProcessesLargeBitmapsInSinglePass() {
        val sw = 96
        val sh = 96
        val src = IntArray(sw * sh) { i ->
            val x = i % sw
            val y = i / sw
            if (x < sw / 2 && y < sh / 2) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        }
        val dw = 24
        val dh = 24
        val dst = IntArray(dw * dh)
        assertTrue(DanyFyRustAudio.nativeDownscaleAndBlurArgb(src, sw, sh, dst, dw, dh, 4))
        val cornerR = (dst[2 * dw + 2] ushr 16) and 0xFF
        val midR = (dst[12 * dw + 12] ushr 16) and 0xFF
        val farR = (dst[22 * dw + 22] ushr 16) and 0xFF
        assertTrue("expected gradient from white quadrant to dark: corner=$cornerR mid=$midR far=$farR", cornerR > midR && midR > farR)
        assertEquals(0xFF, (dst[0] ushr 24) and 0xFF)
    }

    @Test
    fun nativeGlassPillEngineSolvesTravelAndSquashZeroAlloc() {
        val handle = DanyFyRustAudio.nativePillCreate(0)
        assertTrue(handle != 0L)
        try {
            val out = FloatArray(9)
            DanyFyRustAudio.nativePillAnimateTo(handle, 2)
            var active = true
            var now = 0.0
            for (step in 0 until 240) {
                now += 1.0 / 120.0
                active = DanyFyRustAudio.nativePillStep(handle, 96f, false, 1.0 / 120.0, now, out)
                if (!active) break
            }
            assertFalse("pill should settle smoothly", active)
            assertEquals(2f, out[0], 0.01f)
            assertEquals(1f, out[8], 0.01f)

            DanyFyRustAudio.nativePillStartDrag(handle, false)
            DanyFyRustAudio.nativePillSetDragStretch(handle, 0.07f, -0.02f)
            DanyFyRustAudio.nativePillDragTo(handle, 1.4f, true)
            DanyFyRustAudio.nativePillStep(handle, 96f, false, 1.0 / 120.0, now + 0.008, out)
            assertEquals(1.4f, out[0], 0.02f)
            assertEquals(0.07f, out[5], 0.001f)

            DanyFyRustAudio.nativePillRelease(handle, 1)
            for (step in 0 until 240) {
                now += 1.0 / 120.0
                if (!DanyFyRustAudio.nativePillStep(handle, 96f, false, 1.0 / 120.0, now, out)) break
            }
            assertEquals(1f, out[0], 0.01f)
            assertEquals(0f, out[5], 0.001f)
        } finally {
            DanyFyRustAudio.nativePillDestroy(handle)
        }
    }

    @Test
    fun nativeStepSpringAdvancesSmoothlyAndClampsSlowFrames() {
        val state = FloatArray(3)
        val stiffness = 560.0
        val damping = 2.0 * 0.94 * kotlin.math.sqrt(stiffness)
        // Normal frame tick
        assertTrue(
            DanyFyRustAudio.nativeStepSpring(
                pos = 1.0,
                vel = 0.0,
                target = 0.0,
                dt = 1.0 / 60.0,
                stiffness = stiffness,
                damping = damping,
                posEps = 0.001,
                velEps = 0.01,
                out = state,
            ),
        )
        assertTrue("normal step should move partway toward 0, got ${state[0]}", state[0] in 0.70f..0.995f)

        // Massive 250ms Frame-0 / shader stall must clamp dt so animation still slides rather than popping straight to 0.
        assertTrue(
            DanyFyRustAudio.nativeStepSpring(
                pos = 1.0,
                vel = 0.0,
                target = 0.0,
                dt = 0.250,
                stiffness = stiffness,
                damping = damping,
                posEps = 0.001,
                velEps = 0.01,
                out = state,
            ),
        )
        assertTrue("clamped slow frame must not pop directly to 0: ${state[0]}", state[0] > 0.65f)

        // Repeated 60Hz ticks settle cleanly to target.
        var pos = 1.0
        var vel = 0.0
        var settled = false
        for (frame in 0 until 90) {
            val running = DanyFyRustAudio.nativeStepSpring(pos, vel, 0.0, 1.0 / 60.0, stiffness, damping, 0.001, 0.01, state)
            pos = state[0].toDouble()
            vel = state[1].toDouble()
            if (!running) {
                settled = true
                break
            }
        }
        assertTrue("spring should settle cleanly within 90 frames: pos=$pos vel=$vel", settled)
        assertEquals(0.0, pos, 0.001)
    }

    @Test
    fun nativeSeasonalEngineStepsWinterSnowAndHalloweenCleanly() {
        val capacity = 48
        val handle = DanyFyRustAudio.nativeSeasonalCreate(capacity, 20261201L)
        assertTrue(handle != 0L)
        val out = FloatArray(capacity * 5)
        try {
            val nWinter = DanyFyRustAudio.nativeSeasonalStep(handle, capacity, 0, 1080f, 2400f, 3f, 0.016f, 1.5f, out)
            assertEquals(capacity, nWinter)
            for (i in 0 until nWinter) {
                val x = out[i * 5]
                val y = out[i * 5 + 1]
                val r = out[i * 5 + 2]
                val a = out[i * 5 + 3]
                val k = out[i * 5 + 4].toInt()
                assertTrue(x.isFinite() && y.isFinite())
                assertTrue(r > 0f)
                assertTrue(a in 0f..1f)
                assertTrue(k == 0 || k == 1)
            }

            val nHalloween = DanyFyRustAudio.nativeSeasonalStep(handle, 32, 1, 1080f, 2400f, 3f, 0.016f, 2.5f, out)
            assertEquals(32, nHalloween)
            val kinds = (0 until nHalloween).map { out[it * 5 + 4].toInt() }.toSet()
            assertTrue("expected Halloween amber/violet/bat kinds in $kinds", kinds.any { it in 2..4 })
        } finally {
            DanyFyRustAudio.nativeSeasonalDestroy(handle)
        }
    }
}

package com.music.spotui.ui.components

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.danyfy.power.EnergySettings
import com.music.spotui.data.preferences.ActiveHolidayState
import com.music.spotui.data.preferences.HolidayEventPref
import com.music.spotui.data.preferences.HolidayKind
import com.music.spotui.data.preferences.HolidaySchedule
import com.music.spotui.rust.DanyFyRustAudio
import com.music.spotui.ui.look.rememberReduceMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val STYLE_SNOW = 0
private const val STYLE_HALLOWEEN = 1
private const val STRIDE = 5
private const val MAX_CAPACITY = 72
private const val KIND_SNOW_ORB = 0
private const val KIND_SNOW_STAR = 1
private const val KIND_HW_AMBER = 2
private const val KIND_HW_VIOLET = 3
private const val KIND_HW_BAT = 4

/**
 * Observes the device's local clock, timezone changes, lifecycle resumes, and Settings overrides so
 * holiday events activate strictly at 00:00 local time without an app restart.
 */
@Composable
fun rememberActiveHoliday(): HolidayKind {
    val mode = HolidayEventPref.mode
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(context, lifecycleOwner, mode) {
        ActiveHolidayState.refresh()
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START || event == Lifecycle.Event.ON_RESUME) {
                ActiveHolidayState.refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                ActiveHolidayState.refresh()
            }
        }
        runCatching { context.registerReceiver(receiver, filter) }

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    LaunchedEffect(mode) {
        ActiveHolidayState.refresh()
        if (mode == com.music.spotui.data.preferences.HolidayMode.AUTO) {
            while (isActive) {
                val waitMs = HolidaySchedule.millisUntilNextBoundary()
                // Chunk long sleeps cleanly so clock drifts / JVM timer limits never skip midnight.
                delay(minOf(waitMs, 3_600_000L))
                ActiveHolidayState.refresh()
            }
        }
    }

    return ActiveHolidayState.current
}

/**
 * Zero-allocation pre-baked bitmap sprite cache shared across frames of [SeasonalParticleOverlay].
 */
private class SeasonalSpriteBank {
    val snowOrb: Bitmap = createRadialOrbBitmap(32, 0xFFFFFFFF.toInt(), 0xCCF2F7FF.toInt(), 0x00FFFFFF)
    val snowStar: Bitmap = createSnowCrystalBitmap(48)
    val hwAmber: Bitmap = createRadialOrbBitmap(32, 0xFFFFBA66.toInt(), 0x99FF6D1A.toInt(), 0x00FF5500)
    val hwViolet: Bitmap = createRadialOrbBitmap(32, 0xFFE2C6FF.toInt(), 0x809D4EDD.toInt(), 0x007B2CBF)
    val hwBat: Bitmap = createBatBitmap(48, 28)

    fun bitmapFor(kind: Int): Bitmap = when (kind) {
        KIND_SNOW_STAR -> snowStar
        KIND_HW_AMBER -> hwAmber
        KIND_HW_VIOLET -> hwViolet
        KIND_HW_BAT -> hwBat
        else -> snowOrb
    }

    fun recycle() {
        snowOrb.recycle()
        snowStar.recycle()
        hwAmber.recycle()
        hwViolet.recycle()
        hwBat.recycle()
    }
}

private fun createRadialOrbBitmap(size: Int, centerColor: Int, midColor: Int, edgeColor: Int): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    val c = size * 0.5f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            c,
            c,
            c,
            intArrayOf(centerColor, midColor, edgeColor),
            floatArrayOf(0f, 0.34f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawCircle(c, c, c, paint)
    return bmp
}

private fun createSnowCrystalBitmap(size: Int): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    val c = size * 0.5f
    val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            c,
            c,
            c,
            intArrayOf(0x88FFFFFF.toInt(), 0x2AEAF4FF, 0x00FFFFFF),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawCircle(c, c, c, glow)
    val arm = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE6FFFFFF.toInt()
        strokeWidth = size * 0.06f
        strokeCap = Paint.Cap.ROUND
    }
    val armR = size * 0.34f
    val branchDist = size * 0.20f
    val branchLen = size * 0.11f
    for (i in 0 until 6) {
        val a = i * (PI / 3.0)
        val dx = cos(a).toFloat()
        val dy = sin(a).toFloat()
        canvas.drawLine(c, c, c + dx * armR, c + dy * armR, arm)
        val bx = c + dx * branchDist
        val by = c + dy * branchDist
        val a1 = a + 0.55
        val a2 = a - 0.55
        canvas.drawLine(bx, by, bx + cos(a1).toFloat() * branchLen, by + sin(a1).toFloat() * branchLen, arm)
        canvas.drawLine(bx, by, bx + cos(a2).toFloat() * branchLen, by + sin(a2).toFloat() * branchLen, arm)
    }
    return bmp
}

private fun createBatBitmap(w: Int, h: Int): Bitmap {
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    val path = Path().apply {
        val cx = w * 0.5f
        val cy = h * 0.52f
        // Sleek stylized bat wings + ears
        moveTo(cx, cy + h * 0.18f)
        cubicTo(cx - w * 0.10f, cy + h * 0.10f, cx - w * 0.26f, cy + h * 0.24f, cx - w * 0.46f, cy - h * 0.08f)
        cubicTo(cx - w * 0.34f, cy - h * 0.34f, cx - w * 0.18f, cy - h * 0.22f, cx - w * 0.10f, cy - h * 0.12f)
        lineTo(cx - w * 0.06f, cy - h * 0.32f)
        lineTo(cx - w * 0.02f, cy - h * 0.16f)
        lineTo(cx + w * 0.02f, cy - h * 0.16f)
        lineTo(cx + w * 0.06f, cy - h * 0.32f)
        lineTo(cx + w * 0.10f, cy - h * 0.12f)
        cubicTo(cx + w * 0.18f, cy - h * 0.22f, cx + w * 0.34f, cy - h * 0.34f, cx + w * 0.46f, cy - h * 0.08f)
        cubicTo(cx + w * 0.26f, cy + h * 0.24f, cx + w * 0.10f, cy + h * 0.10f, cx, cy + h * 0.18f)
        close()
    }
    val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x559B5DE5
        style = Paint.Style.STROKE
        strokeWidth = 2.0f
    }
    val body = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEE181022.toInt()
        style = Paint.Style.FILL
    }
    canvas.drawPath(path, glow)
    canvas.drawPath(path, body)
    return bmp
}

/**
 * Pure Kotlin fallback particle simulator matching [RustSeasonalEngine] when native libraries are
 * unavailable (e.g. IDE Compose previews).
 */
private class KotlinSeasonalFallback(capacity: Int) {
    private val cap = capacity.coerceIn(1, 128)
    private val x = FloatArray(cap)
    private val y = FloatArray(cap)
    private val depth = FloatArray(cap)
    private val speed = FloatArray(cap)
    private val freq = FloatArray(cap)
    private val phase = FloatArray(cap)
    private val ampDp = FloatArray(cap)
    private val alphaBase = FloatArray(cap)
    private val sizeDp = FloatArray(cap)
    private val randU = FloatArray(cap)

    init {
        var s = 0x9E37_79B9_7F4A_7C15UL
        fun nextU01(): Float {
            s += 0x9E37_79B9_7F4A_7C15UL
            var z = s
            z = (z xor (z shr 30)) * 0xBF58_476D_1CE4_E5B9UL
            z = (z xor (z shr 27)) * 0x94D0_49BB_1331_11EBUL
            z = z xor (z shr 31)
            return ((z shr 40).toInt().toFloat()) / ((1 shl 24).toFloat())
        }
        for (i in 0 until cap) {
            val tier = when (i % 5) {
                0, 1 -> 0.24f + nextU01() * 0.24f
                2, 3 -> 0.48f + nextU01() * 0.27f
                else -> 0.75f + nextU01() * 0.25f
            }
            val u = nextU01()
            x[i] = nextU01()
            y[i] = nextU01()
            depth[i] = tier
            speed[i] = 0.82f + nextU01() * 0.36f
            freq[i] = 0.55f + nextU01() * 1.15f
            phase[i] = nextU01() * (2f * PI.toFloat())
            ampDp[i] = 5f + nextU01() * 13f
            alphaBase[i] = 0.16f + tier * 0.30f
            sizeDp[i] = 1.2f + tier * 2.7f + if (u > 0.84f) 1.4f else 0f
            randU[i] = u
        }
    }

    fun step(count: Int, style: Int, wPx: Float, hPx: Float, density: Float, dtSec: Float, t: Float, out: FloatArray): Int {
        if (wPx <= 1f || hPx <= 1f) return 0
        val d = density.coerceIn(0.75f, 6f)
        val wDp = (wPx / d).coerceAtLeast(160f)
        val hDp = (hPx / d).coerceAtLeast(200f)
        val dt = dtSec.coerceIn(0f, 0.032f)
        val n = minOf(count, minOf(cap, out.size / STRIDE))
        val windDp = sin(t * 0.28f) * 13f + sin(t * 0.71f + 1.1f) * 5.5f
        for (i in 0 until n) {
            val z = depth[i]
            val kind: Float
            val px: Float
            val py: Float
            val alpha: Float
            if (style == STYLE_HALLOWEEN) {
                if (z >= 0.72f && randU[i] > 0.76f) {
                    x[i] += ((22f + z * 24f) * speed[i] * dt) / wDp
                    if (x[i] > 1.06f) x[i] -= 1.12f
                    val swirl = sin(t * 1.9f + phase[i]) * 14f * z
                    val by = y[i].coerceIn(0.06f, 0.78f)
                    val fx = when {
                        x[i] < 0.08f -> ((x[i] + 0.05f) / 0.13f).coerceIn(0f, 1f)
                        x[i] > 0.92f -> ((1.05f - x[i]) / 0.13f).coerceIn(0f, 1f)
                        else -> 1f
                    }
                    kind = KIND_HW_BAT.toFloat()
                    px = x[i] * wPx
                    py = by * hPx + swirl * d
                    alpha = 0.42f * fx
                } else {
                    y[i] -= ((12f + z * 26f) * speed[i] * dt) / hDp
                    if (y[i] < -0.04f) y[i] += 1.08f
                    val sway = sin(t * freq[i] + phase[i]) * ampDp[i] * z + windDp * 0.35f * z
                    val rawX = (x[i] + sway / wDp + 0.04f) % 1.08f
                    val xWrap = (if (rawX < 0f) rawX + 1.08f else rawX) - 0.04f
                    val tw = 0.72f + 0.28f * sin(t * 2.1f + phase[i])
                    val tf = ((y[i] + 0.04f) / 0.12f).coerceIn(0f, 1f)
                    val bf = ((1.04f - y[i]) / 0.10f).coerceIn(0f, 1f)
                    kind = if (randU[i] > 0.56f) KIND_HW_VIOLET.toFloat() else KIND_HW_AMBER.toFloat()
                    px = xWrap * wPx
                    py = y[i] * hPx
                    alpha = alphaBase[i] * 0.85f * tw * tf * bf
                }
            } else {
                y[i] += ((24f + z * 54f) * speed[i] * dt) / hDp
                if (y[i] > 1.04f) y[i] -= 1.08f
                x[i] += (windDp * 0.45f * z * dt) / wDp
                if (x[i] > 1.04f) x[i] -= 1.08f else if (x[i] < -0.04f) x[i] += 1.08f
                val sway = sin(t * freq[i] + phase[i]) * ampDp[i] * z
                px = (x[i] * wDp + sway) * d
                py = y[i] * hPx
                val tf = ((y[i] + 0.04f) / 0.09f).coerceIn(0f, 1f)
                val bf = ((1.04f - y[i]) / 0.12f).coerceIn(0f, 1f)
                val shim = 0.88f + 0.12f * sin(t * 1.4f + phase[i])
                kind = if (z >= 0.74f && randU[i] > 0.70f) KIND_SNOW_STAR.toFloat() else KIND_SNOW_ORB.toFloat()
                alpha = alphaBase[i] * shim * tf * bf
            }
            val rDp = when {
                kind >= 3.5f -> 6.0f + z * 3.5f
                kind >= 0.5f && kind < 1.5f -> sizeDp[i] * 1.15f
                else -> sizeDp[i]
            }
            val off = i * STRIDE
            out[off] = px
            out[off + 1] = py
            out[off + 2] = rDp * d
            out[off + 3] = alpha.coerceIn(0f, 1f)
            out[off + 4] = kind
        }
        return n
    }
}

/**
 * Full-screen touch-transparent seasonal overlay (Telegram-style optimized Winter snowfall or
 * Halloween floating embers/bats) backed by native Rust physics and pre-baked bitmap sprites.
 */
@Composable
fun SeasonalParticleOverlay(
    holiday: HolidayKind,
    suppressed: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = rememberReduceMotion()
    if (holiday == HolidayKind.NONE || suppressed || reduceMotion) return

    val energy by EnergySettings.state.collectAsStateWithLifecycle()
    val saver = energy.policy.saverEnabled
    val density = LocalDensity.current.density
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    val style = if (holiday == HolidayKind.HALLOWEEN) STYLE_HALLOWEEN else STYLE_SNOW
    val nativeHandle = remember(style) {
        if (DanyFyRustAudio.available) DanyFyRustAudio.nativeSeasonalCreate(MAX_CAPACITY, 20261201L) else 0L
    }
    val fallbackSim = remember(nativeHandle) { if (nativeHandle == 0L) KotlinSeasonalFallback(MAX_CAPACITY) else null }
    val sprites = remember { SeasonalSpriteBank() }

    DisposableEffect(nativeHandle, sprites) {
        onDispose {
            if (nativeHandle != 0L) DanyFyRustAudio.nativeSeasonalDestroy(nativeHandle)
        }
    }
    DisposableEffect(sprites) {
        onDispose { sprites.recycle() }
    }

    val packedOut = remember { FloatArray(MAX_CAPACITY * STRIDE) }
    val widthPx = remember { mutableFloatStateOf(0f) }
    val heightPx = remember { mutableFloatStateOf(0f) }
    val frameTick = remember { mutableLongStateOf(0L) }
    val drawnCount = remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val reusePaint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    val reuseDst = remember { RectF() }
    val orbSrc = remember(sprites) { Rect(0, 0, sprites.snowOrb.width, sprites.snowOrb.height) }
    val starSrc = remember(sprites) { Rect(0, 0, sprites.snowStar.width, sprites.snowStar.height) }
    val batSrc = remember(sprites) { Rect(0, 0, sprites.hwBat.width, sprites.hwBat.height) }

    LaunchedEffect(holiday, saver, lifecycle, nativeHandle) {
        var lastNs = 0L
        var elapsedSec = 0f
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            lastNs = 0L
            while (isActive) {
                val nowNs = withInfiniteAnimationFrameNanos { it }
                val dt = if (lastNs == 0L) 0.016f else ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.032f)
                lastNs = nowNs
                elapsedSec += dt
                val w = widthPx.floatValue
                val h = heightPx.floatValue
                if (w > 1f && h > 1f) {
                    val areaScale = ((w / density) * (h / density) / (390f * 844f)).coerceIn(0.65f, 1.3f)
                    val baseTarget = if (saver) 24f else 54f
                    val activeCount = (baseTarget * areaScale).toInt().coerceIn(20, MAX_CAPACITY)
                    drawnCount.intValue = if (nativeHandle != 0L) {
                        DanyFyRustAudio.nativeSeasonalStep(
                            nativeHandle,
                            activeCount,
                            style,
                            w,
                            h,
                            density,
                            dt,
                            elapsedSec,
                            packedOut,
                        )
                    } else {
                        fallbackSim?.step(activeCount, style, w, h, density, dt, elapsedSec, packedOut) ?: 0
                    }
                    frameTick.longValue = nowNs
                }
                if (saver) delay(36L)
            }
        }
    }

    Box(
        modifier
            .fillMaxSize()
            .drawBehind {
                widthPx.floatValue = size.width
                heightPx.floatValue = size.height
                // Reading frameTick only in drawBehind prevents any Compose recomposition per frame.
                @Suppress("UNUSED_VARIABLE")
                val tick = frameTick.longValue
                val count = drawnCount.intValue
                if (count <= 0) return@drawBehind
                drawIntoCanvas { canvas ->
                    val nc = canvas.nativeCanvas
                    for (i in 0 until count) {
                        val off = i * STRIDE
                        val alphaInt = (packedOut[off + 3] * 255f).toInt().coerceIn(0, 255)
                        if (alphaInt <= 1) continue
                        val x = packedOut[off]
                        val y = packedOut[off + 1]
                        val r = packedOut[off + 2]
                        val kind = packedOut[off + 4].toInt()
                        val bmp = sprites.bitmapFor(kind)
                        val src = when (kind) {
                            KIND_SNOW_STAR -> starSrc
                            KIND_HW_BAT -> batSrc
                            else -> orbSrc
                        }
                        if (kind == KIND_HW_BAT) {
                            val halfW = r * 1.45f
                            val halfH = r * 0.85f
                            reuseDst.set(x - halfW, y - halfH, x + halfW, y + halfH)
                        } else {
                            reuseDst.set(x - r, y - r, x + r, y + r)
                        }
                        reusePaint.alpha = alphaInt
                        nc.drawBitmap(bmp, src, reuseDst, reusePaint)
                    }
                }
            },
    )
}

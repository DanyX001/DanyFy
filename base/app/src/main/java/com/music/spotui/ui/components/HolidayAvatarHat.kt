package com.music.spotui.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import com.music.spotui.data.preferences.ActiveHolidayState
import com.music.spotui.data.preferences.HolidayKind

/**
 * Wraps the user's own clipped circular avatar in an unclipped [Box] and overlays festive
 * holiday headwear (Santa cap during Dec 1 – Jan 7 Winter holidays; Witch hat during Oct 24 – Nov 1
 * Halloween) without clipping or altering layout alignment.
 */
@Composable
fun HolidayPersonalAvatar(
    modifier: Modifier = Modifier,
    holiday: HolidayKind = ActiveHolidayState.current,
    enabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = if (enabled && holiday != HolidayKind.NONE) modifier.holidayAvatarHat(holiday) else modifier,
        content = content,
    )
}

/**
 * Zero-allocation cached vector hat drawn atop an unclipped avatar container so the brim and tip sit
 * cleanly over the upper rim of any circular avatar size (from 34 dp header discs to 112 dp profile photos).
 */
fun Modifier.holidayAvatarHat(holiday: HolidayKind): Modifier {
    if (holiday == HolidayKind.NONE) return this
    return this.drawWithCache {
        val w = size.width
        val h = size.height
        val bandColor = Color(0xFFFF7A18)
        val buckleColor = Color(0xFFFFD15C)
        val witchBody = Color(0xFF261C34)
        val witchBrim = Color(0xFF1D1528)
        val witchRim = Color(0xFF4B3766)
        val santaRed = Color(0xFFE12D39)
        val santaShadow = Color(0xFFB51B29)
        val santaTrim = Color(0xFFF8FAFC)
        val santaTrimShadow = Color(0xFFDCE4EE)

        val primaryPath = Path()
        val secondaryPath = Path()
        val accentPath = Path()

        if (holiday == HolidayKind.HALLOWEEN) {
            // Pointed Witch Hat with curved brim, bent crown tip, pumpkin band, and gold buckle.
            primaryPath.apply {
                moveTo(w * 0.14f, h * 0.08f)
                cubicTo(w * 0.28f, -h * 0.18f, w * 0.42f, -h * 0.34f, w * 0.24f, -h * 0.43f)
                cubicTo(w * 0.38f, -h * 0.41f, w * 0.64f, -h * 0.23f, w * 0.78f, h * 0.09f)
                close()
            }
            secondaryPath.apply {
                moveTo(-w * 0.04f, h * 0.10f)
                cubicTo(w * 0.22f, h * 0.03f, w * 0.74f, h * 0.05f, w * 0.96f, h * 0.14f)
                cubicTo(w * 0.68f, h * 0.20f, w * 0.20f, h * 0.18f, -w * 0.04f, h * 0.10f)
                close()
            }
            accentPath.apply {
                moveTo(w * 0.19f, h * 0.02f)
                lineTo(w * 0.74f, h * 0.03f)
                lineTo(w * 0.77f, h * 0.09f)
                lineTo(w * 0.16f, h * 0.08f)
                close()
            }
        } else {
            // Festive tilted crimson Santa cap with drooping tip, fluffy trim cuff, and pom-pom.
            primaryPath.apply {
                moveTo(w * 0.12f, h * 0.08f)
                cubicTo(w * 0.24f, -h * 0.24f, w * 0.56f, -h * 0.38f, w * 0.74f, -h * 0.22f)
                cubicTo(w * 0.82f, -h * 0.14f, w * 0.85f, h * 0.02f, w * 0.82f, h * 0.10f)
                cubicTo(w * 0.56f, h * 0.05f, w * 0.30f, h * 0.05f, w * 0.12f, h * 0.08f)
                close()
            }
            // Drooping tail behind/beside crown leading toward pom-pom on upper-left.
            secondaryPath.apply {
                moveTo(w * 0.44f, -h * 0.26f)
                cubicTo(w * 0.26f, -h * 0.28f, w * 0.10f, -h * 0.20f, w * 0.04f, -h * 0.08f)
                cubicTo(w * 0.14f, -h * 0.06f, w * 0.24f, -h * 0.12f, w * 0.34f, -h * 0.14f)
                close()
            }
            // Soft rounded white fur cuff over brow.
            accentPath.apply {
                moveTo(w * 0.07f, h * 0.10f)
                cubicTo(w * 0.07f, h * 0.02f, w * 0.87f, h * 0.02f, w * 0.87f, h * 0.10f)
                cubicTo(w * 0.87f, h * 0.19f, w * 0.07f, h * 0.19f, w * 0.07f, h * 0.10f)
                close()
            }
        }

        val rimStroke = Stroke(width = (w * 0.028f).coerceAtLeast(1.1f), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val buckleStroke = Stroke(width = (w * 0.032f).coerceAtLeast(1.2f), join = StrokeJoin.Round)

        onDrawWithContent {
            drawContent()
            val pivot = Offset(w * 0.48f, h * 0.08f)
            rotate(degrees = -10f, pivot = pivot) {
                if (holiday == HolidayKind.HALLOWEEN) {
                    drawPath(primaryPath, color = witchBody)
                    drawPath(accentPath, color = bandColor)
                    drawPath(secondaryPath, color = witchBrim)
                    drawPath(secondaryPath, color = witchRim, style = rimStroke)
                    drawRect(
                        color = buckleColor,
                        topLeft = Offset(w * 0.40f, h * 0.015f),
                        size = androidx.compose.ui.geometry.Size(w * 0.13f, h * 0.08f),
                        style = buckleStroke,
                    )
                } else {
                    drawPath(secondaryPath, color = santaShadow)
                    drawPath(primaryPath, color = santaRed)
                    drawPath(accentPath, color = santaTrimShadow)
                    drawCircle(
                        color = santaTrim,
                        radius = w * 0.105f,
                        center = Offset(w * 0.02f, -h * 0.06f),
                    )
                    drawPath(
                        accentPath,
                        color = santaTrim,
                        style = Stroke(width = (w * 0.04f).coerceAtLeast(1.2f), cap = StrokeCap.Round),
                    )
                    drawPath(accentPath, color = santaTrim)
                }
            }
        }
    }
}

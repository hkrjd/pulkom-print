package com.otgprint.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal object Brand {
    val Navy = Color(0xFF0E1A2B)
    val Blue = Color(0xFF2A62F0)
    val Sky = Color(0xFF8FB4FF)
}

/** The logo: a P built from bars, like lines of printed text, with one short line under it. */
@Composable
internal fun LogoMark(modifier: Modifier = Modifier) {
    // The navy tile would vanish on a dark screen, so there it turns blue.
    val tile = if (isSystemInDarkTheme()) Brand.Blue else Brand.Navy
    val line = if (isSystemInDarkTheme()) Color.White else Brand.Sky
    Canvas(modifier.clearAndSetSemantics {}) {
        val u = size.minDimension / 64f
        fun bar(color: Color, x: Float, y: Float, w: Float, h: Float) =
            drawRoundRect(color, Offset(x * u, y * u), Size(w * u, h * u), CornerRadius(4f * u))
        drawRoundRect(tile, size = Size(64 * u, 64 * u), cornerRadius = CornerRadius(16 * u))
        bar(Color.White, 17f, 13f, 8f, 38f)
        bar(Color.White, 29f, 13f, 19f, 8f)
        bar(Color.White, 40f, 13f, 8f, 22f)
        bar(Color.White, 29f, 27f, 19f, 8f)
        bar(line.copy(alpha = if (line == Color.White) 0.7f else 1f), 29f, 43f, 12f, 8f)
    }
}

/** Shown for two and a half seconds each time the app starts: the logo and name fly in from different sides. */
@Composable
internal fun SplashScreen(onDone: () -> Unit) {
    val mark = remember { Animatable(0f) }
    val left = remember { Animatable(0f) }
    val right = remember { Animatable(0f) }
    val tag = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        val glide = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)
        launch { mark.animateTo(1f, tween(1000, easing = CubicBezierEasing(0.2f, 0.9f, 0.3f, 1.25f))) }
        launch { left.animateTo(1f, tween(830, delayMillis = 420, easing = glide)) }
        launch { right.animateTo(1f, tween(830, delayMillis = 580, easing = glide)) }
        launch { tag.animateTo(1f, tween(750, delayMillis = 1250)) }
        delay(2500)
        onDone()
    }
    Box(Modifier.fillMaxSize().systemBarsPadding(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(24.dp)) {
            LogoMark(
                Modifier.size(116.dp).graphicsLayer {
                    val p = mark.value
                    alpha = p.coerceIn(0f, 1f)
                    translationX = (1 - p) * -190.dp.toPx()
                    translationY = (1 - p) * -260.dp.toPx()
                    rotationZ = (1 - p) * -40f
                    scaleX = 0.5f + 0.5f * p
                    scaleY = scaleX
                }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "PulKom", fontSize = 34.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.graphicsLayer { alpha = left.value; translationX = (1 - left.value) * -220.dp.toPx() },
                )
                Text(
                    "Print", fontSize = 34.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.graphicsLayer { alpha = right.value; translationX = (1 - right.value) * 220.dp.toPx() },
                )
            }
            Text(
                "Mobile Printing Made Simple", style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.graphicsLayer { alpha = tag.value; translationY = (1 - tag.value) * 60.dp.toPx() },
            )
        }
    }
}

private class GuidePage(val title: String, val text: String)

private val guidePages = listOf(
    GuidePage("Plug in and print", "Join your phone to the printer with an OTG cable. No Wi-Fi, no computer, no setup."),
    GuidePage("Print what you have", "PDF files, photos from your gallery, or anything you share from another app."),
    GuidePage("Copies, scans and ID photos", "Photograph a paper to copy it, scan on the printer's glass, and print passport photos at their true size."),
    GuidePage("You stay in charge", "See every page before it prints. Choose paper, copies and both sides. Printing carries on while you use other apps."),
)

/** Shown the first time the app is opened: four pages to swipe through, with Skip and Next. */
@Composable
internal fun GuideScreen(onDone: () -> Unit) {
    val pager = rememberPagerState { guidePages.size }
    val scope = rememberCoroutineScope()
    val last = pager.currentPage == guidePages.lastIndex
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDone, modifier = Modifier.heightIn(min = 48.dp)) { Text("Skip", fontSize = 16.sp) }
        }
        HorizontalPager(pager, Modifier.weight(1f)) { index ->
            val page = guidePages[index]
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(24.dp))
                Box(
                    Modifier.size(280.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) { Illustration(index, Modifier.size(240.dp, 200.dp)) }
                Spacer(Modifier.height(40.dp))
                Column(Modifier.widthIn(max = 480.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(page.title, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)
                    Text(page.text, fontSize = 17.sp, lineHeight = 26.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 12.dp, bottom = 28.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.clearAndSetSemantics {}) {
                repeat(guidePages.size) { i ->
                    val here = i == pager.currentPage
                    Box(
                        Modifier.size(if (here) 24.dp else 8.dp, 8.dp).clip(CircleShape)
                            .background(if (here) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
                    )
                }
            }
            Button(
                onClick = { if (last) onDone() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
                modifier = Modifier.height(54.dp).widthIn(min = 132.dp),
            ) { Text(if (last) "Get started" else "Next", fontSize = 17.sp) }
        }
    }
}

private enum class Ink { LINE, CUT, DOT, BLUE, KNOB, DASH, TICK }

private class Stroke2(val ink: Ink, val path: String)

private fun box(x: Int, y: Int, w: Int, h: Int, r: Int) =
    "M${x + r} $y h${w - 2 * r} a$r $r 0 0 1 $r $r v${h - 2 * r} a$r $r 0 0 1 -$r $r h-${w - 2 * r} a$r $r 0 0 1 -$r -$r v-${h - 2 * r} a$r $r 0 0 1 $r -$r z"

private fun ring(cx: Float, cy: Float, r: Float) = "M${cx - r} $cy a$r $r 0 1 0 ${2 * r} 0 a$r $r 0 1 0 -${2 * r} 0 z"

/** The guide's pictures, drawn on a 240 x 200 grid. */
private val pictures: List<List<Stroke2>> = listOf(
    // A phone, a cable, a printer.
    listOf(
        Stroke2(Ink.LINE, box(28, 36, 56, 104, 10) + "M48 124 H64 M56 140 C56 186 186 190 186 150" + box(140, 92, 76, 46, 8) + "M154 92 V64 H202 V92"),
        Stroke2(Ink.CUT, "M154 122 H202 V158 H154 Z"),
        Stroke2(Ink.LINE, "M164 136 H192 M164 146 H184"),
        Stroke2(Ink.DOT, ring(205f, 104f, 3.5f)),
    ),
    // A document, a photo, and the dots of a share.
    listOf(
        Stroke2(Ink.LINE, "M40 30 H92 L112 50 V132 H40 Z M92 30 V50 H112 M54 72 H98 M54 88 H98 M54 104 H84 M70 168 H170"),
        Stroke2(Ink.CUT, box(124, 78, 84, 68, 8)),
        Stroke2(Ink.LINE, "M132 136 L156 108 L172 124 L184 114 L200 136"),
        Stroke2(Ink.DOT, ring(190f, 96f, 6f)),
        Stroke2(Ink.BLUE, ring(70f, 168f, 7f) + ring(120f, 168f, 7f) + ring(170f, 168f, 7f)),
    ),
    // An ID card inside scan corners.
    listOf(
        Stroke2(Ink.LINE, "M30 60 V40 H50 M190 40 H210 V60 M210 140 V160 H190 M50 160 H30 V140" + box(54, 64, 132, 76, 8) + ring(86f, 94f, 12f) + "M68 126 C70 112 102 112 104 126 M122 88 H168 M122 104 H168 M122 120 H150"),
        Stroke2(Ink.DASH, "M30 100 H210"),
    ),
    // A page with a tick, and three sliders.
    listOf(
        Stroke2(Ink.LINE, box(36, 30, 86, 118, 6) + "M52 56 H106 M52 72 H106 M52 88 H90 M144 58 H212 M144 100 H212 M144 142 H212"),
        Stroke2(Ink.KNOB, ring(166f, 58f, 9f) + ring(194f, 100f, 9f) + ring(158f, 142f, 9f)),
        Stroke2(Ink.BLUE, ring(106f, 140f, 20f)),
        Stroke2(Ink.TICK, "M96 140 L103 147 L116 133"),
    ),
)

@Composable
private fun Illustration(index: Int, modifier: Modifier) {
    val line = MaterialTheme.colorScheme.primary
    val ground = MaterialTheme.colorScheme.surfaceVariant
    val bright = MaterialTheme.colorScheme.onSurface
    val paths = remember(index) { pictures[index].map { it.ink to PathParser().parsePathString(it.path).toPath() } }
    Canvas(modifier.clearAndSetSemantics {}) {
        scale(size.width / 240f, size.height / 200f, pivot = Offset.Zero) {
            val pen = Stroke(3.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            for ((ink, path) in paths) when (ink) {
                Ink.LINE -> drawPath(path, line, style = pen)
                Ink.CUT -> { drawPath(path, ground, style = Fill); drawPath(path, line, style = pen) }
                Ink.DOT -> drawPath(path, bright, style = Fill)
                Ink.BLUE -> drawPath(path, Brand.Blue, style = Fill)
                Ink.KNOB -> { drawPath(path, Brand.Blue, style = Fill); drawPath(path, bright, style = Stroke(3f)) }
                Ink.DASH -> drawPath(path, bright, style = Stroke(2.5f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f, 9f))))
                Ink.TICK -> drawPath(path, Color.White, style = Stroke(4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

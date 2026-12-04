package com.maximerollin.aqualog.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maximerollin.aqualog.home.SceneSprite
import com.maximerollin.aqualog.home.TankScene
import com.maximerollin.aqualog.resources.Res
import com.maximerollin.aqualog.resources.family_catfish
import com.maximerollin.aqualog.resources.family_labyrinth
import com.maximerollin.aqualog.resources.family_livebearer
import com.maximerollin.aqualog.resources.family_tetra
import com.maximerollin.aqualog.resources.home_status_all_in_range
import com.maximerollin.aqualog.resources.paywall_widget_preview_description
import com.maximerollin.aqualog.resources.paywall_widget_sample_name
import com.maximerollin.aqualog.resources.paywall_widget_sample_next
import com.maximerollin.aqualog.resources.paywall_widget_sample_task_1
import com.maximerollin.aqualog.resources.paywall_widget_sample_task_2
import com.maximerollin.aqualog.shared.Aquarium
import com.maximerollin.aqualog.shared.VolumeUnit
import com.maximerollin.aqualog.shared.encyclopedia.MotionFamily
import com.maximerollin.aqualog.shared.encyclopedia.SwimZone
import com.maximerollin.aqualog.ui.theme.frauncesFamily
import org.jetbrains.compose.resources.stringResource

/**
 * What the Pro widgets look like: the top of a phone with « Mon bac » and « Mon bac en détail » on its home screen,
 * the tank swimming as it does on the real widgets. The phone is drawn at [PhoneSize] times [scale] and shows its top
 * [visibleHeight], fading out at the bottom into whatever lies behind. Read out as one image; still under reduced motion.
 */
@Composable
fun WidgetShowcase(modifier: Modifier = Modifier, visibleHeight: Dp = PhoneSize.height, scale: Float = 1f) {
    val description = stringResource(Res.string.paywall_widget_preview_description)
    Box(
        modifier.fillMaxWidth().height(visibleHeight).testTag("widget-showcase")
            .clearAndSetSemantics { contentDescription = description; role = Role.Image }
            .clipToBounds()
            // The bottom fades out on any background: the water of a header as well as the paper.
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                drawRect(
                    Brush.verticalGradient(0f to Color.Black, .7f to Color.Black, 1f to Color.Transparent),
                    blendMode = BlendMode.DstIn,
                )
            },
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            Modifier.wrapContentHeight(Alignment.Top, unbounded = true).requiredSize(PhoneSize)
                .graphicsLayer { scaleX = scale; scaleY = scale; transformOrigin = TransformOrigin(.5f, 0f) }
                .clip(RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp))
                .background(Bezel)
                .padding(start = 7.dp, end = 7.dp, top = 7.dp),
        ) {
            Column(
                Modifier.fillMaxSize().clip(RoundedCornerShape(topStart = 29.dp, topEnd = 29.dp))
                    .background(Wallpaper).padding(horizontal = 12.dp),
            ) {
                StatusBar()
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SmallWidget(Modifier.weight(1f).aspectRatio(1f))
                    AppIcons(Modifier.weight(1f).aspectRatio(1f))
                }
                MediumWidget(Modifier.fillMaxWidth().padding(top = 12.dp).height(92.dp))
            }
        }
    }
}

/** The phone's drawn size, before any scale: wide enough for the widgets' text, cut below the medium widget. */
val PhoneSize = DpSize(236.dp, 268.dp)

@Composable
private fun StatusBar() {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp, start = 6.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        // The clock as a bar: a sketch of a status bar, no time to translate.
        Box(Modifier.size(width = 22.dp, height = 6.dp).background(Color.White.copy(alpha = .85f), CircleShape))
        Spacer(Modifier.weight(1f))
        repeat(3) { Box(Modifier.padding(start = 3.dp).size(6.dp).background(Color.White.copy(alpha = .85f), CircleShape)) }
    }
}

/** « Mon bac »: the scene fills the card, name and next step on a scrim at the top. */
@Composable
private fun SmallWidget(modifier: Modifier) {
    Box(modifier.clip(WidgetShape)) {
        MiniatureScene(Modifier.fillMaxSize())
        Column(
            Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Scrim, Scrim.copy(alpha = .5f), Color.Transparent)))
                .padding(start = 8.dp, end = 8.dp, top = 7.dp, bottom = 14.dp),
        ) {
            Text(
                stringResource(Res.string.paywall_widget_sample_name),
                color = Color.White, fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.Bold,
                fontFamily = frauncesFamily(), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(5.dp).background(SceneMeasured, CircleShape))
                Text(
                    stringResource(Res.string.paywall_widget_sample_next),
                    color = Color.White, fontSize = 8.sp, lineHeight = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
    }
}

/** Four app icons beside the small widget, as on a home screen. */
@Composable
private fun AppIcons(modifier: Modifier) {
    Column(modifier.padding(6.dp), verticalArrangement = Arrangement.SpaceEvenly) {
        repeat(2) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                repeat(2) { Box(Modifier.size(30.dp).background(Color.White.copy(alpha = .55f), CircleShape)) }
            }
        }
    }
}

/** « Mon bac en détail »: the scene on the left, the name, status and today's Tâches on the right. */
@Composable
private fun MediumWidget(modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.clip(WidgetShape).background(colors.surface)) {
        MiniatureScene(Modifier.weight(.42f).fillMaxHeight())
        Column(Modifier.weight(.58f).padding(horizontal = 8.dp, vertical = 7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(Res.string.paywall_widget_sample_name),
                    color = colors.onSurface, fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.Bold,
                    fontFamily = frauncesFamily(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                Box(Modifier.size(5.dp).background(colors.primary, CircleShape))
            }
            Text(
                stringResource(Res.string.home_status_all_in_range),
                color = colors.onSurface, fontSize = 8.sp, lineHeight = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Task(stringResource(Res.string.paywall_widget_sample_task_1))
            Task(stringResource(Res.string.paywall_widget_sample_task_2))
        }
    }
}

/**
 * The home's scene drawn at its own 140 dp height, then shrunk to fit, with the widgets' shorter plants: drawn at the
 * widget's size, its 140 dp plants and fish would fill it.
 */
@Composable
private fun MiniatureScene(modifier: Modifier) {
    BoxWithConstraints(modifier.clipToBounds()) {
        val scale = maxHeight / SceneHeight
        TankScene(
            SampleAquarium,
            SampleSprites,
            Modifier.requiredSize(maxWidth / scale, SceneHeight).graphicsLayer { scaleX = scale; scaleY = scale },
            plantScale = WIDGET_PLANT_SCALE,
        )
    }
}

private val SceneHeight = 140.dp

// The widgets' plants stand about half as tall as the home's.
private const val WIDGET_PLANT_SCALE = .5f

@Composable
private fun Task(title: String) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).border(1.2.dp, colors.primary, RoundedCornerShape(2.dp)))
        Text(
            title, color = colors.onSurface, fontSize = 8.sp, lineHeight = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 5.dp),
        )
    }
}

private val WidgetShape = RoundedCornerShape(12.dp)
private val Bezel = Color(0xFF1B201F)
private val Wallpaper = Brush.verticalGradient(listOf(Color(0xFF8FA9D6), Color(0xFFB9A6D8), Color(0xFFE2B9CF)))
private val Scrim = Color(0xD90B3A35)
// The widgets' dot over the scene: the dark theme's primary.
private val SceneMeasured = Color(0xFF9BD8C8)

private val SampleAquarium = Aquarium("widget-showcase", "", 120.0, VolumeUnit.LITERS, 0L)

// A tank like the widget previews': a school of neons, Endler guppies, a gourami and an Ancistrus.
private val SampleSprites = listOf(
    SceneSprite(Res.drawable.family_tetra, Color(0xFF1E88E5), MotionFamily.SCHOOL, SwimZone.MIDDLE, 1 shl 4),
    SceneSprite(Res.drawable.family_tetra, Color(0xFF1E88E5), MotionFamily.SCHOOL, SwimZone.MIDDLE, 1 shl 4 or 1),
    SceneSprite(Res.drawable.family_tetra, Color(0xFF1E88E5), MotionFamily.SCHOOL, SwimZone.MIDDLE, 1 shl 4 or 2),
    SceneSprite(Res.drawable.family_livebearer, Color(0xFFFFA000), MotionFamily.GLIDE, SwimZone.MIDDLE, 2 shl 4),
    SceneSprite(Res.drawable.family_livebearer, Color(0xFFFFA000), MotionFamily.GLIDE, SwimZone.MIDDLE, 2 shl 4 or 1),
    SceneSprite(Res.drawable.family_labyrinth, Color(0xFFC0792B), MotionFamily.SLOW, SwimZone.SURFACE, 3 shl 4),
    SceneSprite(Res.drawable.family_catfish, Color(0xFF5D5348), MotionFamily.BOTTOM, SwimZone.BOTTOM, 4 shl 4),
)

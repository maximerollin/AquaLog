package com.maximerollin.aqualog.widget

import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.RemoteViews
import kotlin.math.roundToInt
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.appwidget.AndroidRemoteViews
import com.maximerollin.aqualog.R
import com.maximerollin.aqualog.home.familyMotion
import com.maximerollin.aqualog.shared.encyclopedia.DrawingFamily
import com.maximerollin.aqualog.shared.encyclopedia.MotionFamily
import com.maximerollin.aqualog.shared.encyclopedia.PresentGroup

/**
 * A lane of the live scene (res/layout/widget_live_scene.xml): one height and one way of swimming, looped by a view
 * animation. [slots] fish swim in it, one after the other.
 */
enum class SceneLane(val slots: Int) { SLOW(1), SCHOOL(3), GLIDE(2), BOTTOM(1), CRAWL(1) }

/** Where each way of swimming goes, then where it goes when that lane is taken. */
private fun preferredLanes(motion: MotionFamily): List<SceneLane> = when (motion) {
    MotionFamily.SCHOOL -> listOf(SceneLane.SCHOOL, SceneLane.GLIDE, SceneLane.SLOW)
    MotionFamily.GLIDE -> listOf(SceneLane.GLIDE, SceneLane.SCHOOL, SceneLane.SLOW)
    MotionFamily.SLOW -> listOf(SceneLane.SLOW, SceneLane.GLIDE, SceneLane.SCHOOL)
    MotionFamily.BOTTOM -> listOf(SceneLane.BOTTOM, SceneLane.CRAWL)
    MotionFamily.CRAWL -> listOf(SceneLane.CRAWL, SceneLane.BOTTOM)
}

/** One group in its lane, drawn [fish] times. */
data class LaneFill(val group: PresentGroup, val fish: Int)

/**
 * Which group swims in which lane, biggest group first: each takes the first free lane of its way of swimming and
 * shows as many fish as it has, up to the lane's slots. A group with no free lane is left out of the scene.
 */
fun sceneLanes(groups: List<PresentGroup>): Map<SceneLane, LaneFill> = buildMap {
    groups.filter { it.family != DrawingFamily.PLANT && it.count > 0 }.sortedByDescending { it.count }.forEach { group ->
        val motion = group.species?.motion ?: familyMotion(group.family).first
        val lane = preferredLanes(motion).firstOrNull { it !in this } ?: return@forEach
        put(lane, LaneFill(group, minOf(group.count, lane.slots)))
    }
}

/**
 * The live scene with [groups] swimming in it; a widget cannot run code, so all the motion is in the layout.
 * The fish swim below [topInset], where text drawn over the scene ends; the water still fills the whole scene.
 */
fun liveScene(context: Context, groups: List<PresentGroup>, topInset: Dp = 0.dp): RemoteViews {
    val views = RemoteViews(context.packageName, R.layout.widget_live_scene)
    val top = (LANES_TOP_PADDING + topInset).value * context.resources.displayMetrics.density
    views.setViewPadding(R.id.widget_scene_lanes, 0, top.roundToInt(), 0, 0)
    sceneLanes(groups).forEach { (lane, fill) ->
        val drawing = familyDrawable(fill.group.family)
        val tint = (fill.group.species?.color ?: CUSTOM_TINT).toInt()
        val outline = outlineFor(tint)
        repeat(fill.fish) { slot ->
            val (frame, halo, body) = slotIds(lane, slot)
            views.setViewVisibility(frame, View.VISIBLE)
            views.setImageViewResource(halo, drawing)
            views.setInt(halo, "setColorFilter", outline)
            views.setImageViewResource(body, drawing)
            views.setInt(body, "setColorFilter", tint)
        }
    }
    return views
}

@Composable
fun LiveScene(groups: List<PresentGroup>, modifier: GlanceModifier = GlanceModifier, topInset: Dp = 0.dp) {
    AndroidRemoteViews(liveScene(LocalContext.current, groups, topInset), modifier)
}

// The layout's own padding above the surface lane.
private val LANES_TOP_PADDING = 2.dp

/** The ids of a fish slot: its frame (shown or gone), its black outline and its tinted body. */
private fun slotIds(lane: SceneLane, slot: Int): Triple<Int, Int, Int> = when (lane) {
    SceneLane.SLOW -> Triple(R.id.widget_fish_slow_0, R.id.widget_fish_slow_0_halo, R.id.widget_fish_slow_0_body)
    SceneLane.SCHOOL -> when (slot) {
        0 -> Triple(R.id.widget_fish_school_0, R.id.widget_fish_school_0_halo, R.id.widget_fish_school_0_body)
        1 -> Triple(R.id.widget_fish_school_1, R.id.widget_fish_school_1_halo, R.id.widget_fish_school_1_body)
        else -> Triple(R.id.widget_fish_school_2, R.id.widget_fish_school_2_halo, R.id.widget_fish_school_2_body)
    }
    SceneLane.GLIDE -> if (slot == 0) {
        Triple(R.id.widget_fish_glide_0, R.id.widget_fish_glide_0_halo, R.id.widget_fish_glide_0_body)
    } else {
        Triple(R.id.widget_fish_glide_1, R.id.widget_fish_glide_1_halo, R.id.widget_fish_glide_1_body)
    }
    SceneLane.BOTTOM -> Triple(R.id.widget_fish_bottom_0, R.id.widget_fish_bottom_0_halo, R.id.widget_fish_bottom_0_body)
    SceneLane.CRAWL -> Triple(R.id.widget_fish_crawl_0, R.id.widget_fish_crawl_0_halo, R.id.widget_fish_crawl_0_body)
}

// A custom group has no species colour: near-white sand, 3.4:1 on the lightest water.
private const val CUSTOM_TINT = 0xFFF7F3E8

/**
 * The outline under a silhouette of [tint]: black keeps a light or bright fish readable on water and sand alike; a dark
 * fish (a black neon, a dark catfish) would vanish in the dark water, so it gets a light outline instead.
 */
internal fun outlineFor(tint: Int): Int = if (Color.luminance(tint) < DARK_FISH_LUMINANCE) LIGHT_OUTLINE else DARK_OUTLINE

private const val DARK_FISH_LUMINANCE = 0.12f
private const val DARK_OUTLINE = 0xFF000000.toInt()
private const val LIGHT_OUTLINE = 0xFFF7F3E8.toInt()

// Plants never swim (sceneLanes drops them): the PLANT arm only keeps the mapping total.
internal fun familyDrawable(family: DrawingFamily) = when (family) {
    DrawingFamily.TETRA -> R.drawable.widget_family_tetra
    DrawingFamily.LIVEBEARER -> R.drawable.widget_family_livebearer
    DrawingFamily.CICHLID -> R.drawable.widget_family_cichlid
    DrawingFamily.LABYRINTH -> R.drawable.widget_family_labyrinth
    DrawingFamily.CYPRINID -> R.drawable.widget_family_cyprinid
    DrawingFamily.CATFISH -> R.drawable.widget_family_catfish
    DrawingFamily.SHRIMP -> R.drawable.widget_family_shrimp
    DrawingFamily.SNAIL -> R.drawable.widget_family_snail
    DrawingFamily.PLANT -> R.drawable.widget_family_snail
}

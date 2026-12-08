package com.maximerollin.aqualog.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import com.maximerollin.aqualog.encyclopedia.loadEncyclopedia
import com.maximerollin.aqualog.resources.Res
import com.maximerollin.aqualog.resources.allDrawableResources
import com.maximerollin.aqualog.resources.family_catfish
import com.maximerollin.aqualog.resources.family_cichlid
import com.maximerollin.aqualog.resources.family_cyprinid
import com.maximerollin.aqualog.resources.family_labyrinth
import com.maximerollin.aqualog.resources.family_livebearer
import com.maximerollin.aqualog.resources.family_plant
import com.maximerollin.aqualog.resources.family_shrimp
import com.maximerollin.aqualog.resources.family_snail
import com.maximerollin.aqualog.resources.family_tetra
import com.maximerollin.aqualog.shared.Inhabitant
import com.maximerollin.aqualog.shared.encyclopedia.DrawingFamily
import com.maximerollin.aqualog.shared.encyclopedia.MotionFamily
import com.maximerollin.aqualog.shared.encyclopedia.Species
import com.maximerollin.aqualog.shared.encyclopedia.SwimZone
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import org.jetbrains.compose.resources.DrawableResource

/** One animal drawn in the scene. [tint] recolours a family silhouette; a dedicated drawing has none. */
data class SceneSprite(val drawing: DrawableResource, val tint: Color?, val motion: MotionFamily, val zone: SwimZone, val seed: Int)

/** A group's drawing: its species' own, else its family silhouette tinted with the species colour (or a default one). */
fun inhabitantDrawing(inhabitant: Inhabitant, species: Species?): Pair<DrawableResource, Color?> =
    if (species != null) speciesDrawing(species)
    else familyDrawing(inhabitant.family) to Color(if (inhabitant.family == DrawingFamily.PLANT) 0xFF4F9D5D else 0xFFF2A65A)

/** A species' own drawing, else its family silhouette tinted with its colour. */
fun speciesDrawing(species: Species): Pair<DrawableResource, Color?> =
    species.drawing?.let { Res.allDrawableResources[it] }?.let { it to null }
        ?: (familyDrawing(species.family) to Color(species.color))

private fun familyDrawing(family: DrawingFamily): DrawableResource = when (family) {
    DrawingFamily.TETRA -> Res.drawable.family_tetra
    DrawingFamily.LIVEBEARER -> Res.drawable.family_livebearer
    DrawingFamily.CICHLID -> Res.drawable.family_cichlid
    DrawingFamily.LABYRINTH -> Res.drawable.family_labyrinth
    DrawingFamily.CYPRINID -> Res.drawable.family_cyprinid
    DrawingFamily.CATFISH -> Res.drawable.family_catfish
    DrawingFamily.SHRIMP -> Res.drawable.family_shrimp
    DrawingFamily.SNAIL -> Res.drawable.family_snail
    DrawingFamily.PLANT -> Res.drawable.family_plant
}

/** How a group outside the encyclopedia (custom, or unreadable file) moves: its family's usual way. */
fun familyMotion(family: DrawingFamily): Pair<MotionFamily, SwimZone> = when (family) {
    DrawingFamily.TETRA, DrawingFamily.CYPRINID -> MotionFamily.SCHOOL to SwimZone.MIDDLE
    DrawingFamily.LIVEBEARER, DrawingFamily.CICHLID -> MotionFamily.GLIDE to SwimZone.MIDDLE
    DrawingFamily.LABYRINTH -> MotionFamily.SLOW to SwimZone.SURFACE
    DrawingFamily.CATFISH -> MotionFamily.BOTTOM to SwimZone.BOTTOM
    DrawingFamily.SHRIMP, DrawingFamily.SNAIL, DrawingFamily.PLANT -> MotionFamily.CRAWL to SwimZone.BOTTOM
}

/**
 * One sprite per animal, up to [max]: past it they are shared in proportion to the counts with at least one per group
 * (the biggest groups when there are more than [max]). Plants are decor, not swimmers: they add none.
 */
fun sceneSprites(present: List<Inhabitant>, species: Map<String, Species>, max: Int = SCENE_SPRITES): List<SceneSprite> {
    val groups = present.filter { it.family != DrawingFamily.PLANT && it.count > 0 }.sortedByDescending { it.count }.take(max)
    val shown = IntArray(groups.size) { 1 }
    repeat(max - groups.size) {
        // Each spare sprite goes to the group with the most animals per sprite already shown.
        val next = groups.indices.filter { shown[it] < groups[it].count }.maxByOrNull { groups[it].count.toFloat() / shown[it] }
        if (next != null) shown[next]++
    }
    return groups.flatMapIndexed { index, group ->
        val known = group.speciesId?.let(species::get)
        val (drawing, tint) = inhabitantDrawing(group, known)
        val (motion, zone) = known?.let { it.motion to it.zone } ?: familyMotion(group.family)
        List(shown[index]) { n -> SceneSprite(drawing, tint, motion, zone, spriteSeed(group.id.hashCode(), n)) }
    }
}

/** The home scene draws one sprite per animal up to this many: 40 small fish still read as a tank, not a swarm. */
const val SCENE_SPRITES = 40

/** A school's members share their seed's high bits and differ by their rank in its low 4 bits: at most 16 a school. */
private const val SCHOOL_SIZE = 16

/**
 * The [n]th sprite of a group: its group's key (from the group id, so it keeps its place when other groups change) times 16
 * plus its rank. A group of more than 16 swims as several schools, each after the first with a key derived from the group's.
 */
private fun spriteSeed(groupHash: Int, n: Int): Int {
    val key = groupHash xor (n / SCHOOL_SIZE) * -0x61c88647
    return (key and 0xFFFFF) shl 4 or n % SCHOOL_SIZE
}

/** The sprites are drawn smaller as the scene fills, so a big community does not hide the water: full size up to 12. */
fun crowdScale(sprites: Int): Float = if (sprites <= 12) 1f else sqrt(12f / sprites).coerceAtLeast(.65f)

/** Plants are decor, not swimmers: each plant group adds one plant to the scene's decor, up to 3. */
fun decorPlants(present: List<Inhabitant>): Int = present.count { it.family == DrawingFamily.PLANT }.coerceAtMost(3)

/**
 * Top-left corner of a sprite at [elapsedMillis], inside a [width] × [height] area (the scene minus the sprite's size,
 * so it is never clipped). Pure: elapsed 0 is the still frame reduced motion shows.
 */
fun spritePosition(motion: MotionFamily, zone: SwimZone, seed: Int, elapsedMillis: Long, width: Float, height: Float): Offset {
    // 0..1 and back, eased at both ends where the sprite turns round; the phase comes from the key.
    fun swim(periodMillis: Int, key: Int, salt: Int) =
        (1 - cos(2 * PI.toFloat() * cycleProgress(elapsedMillis + (noise(key, salt) * periodMillis).toLong(), periodMillis))) / 2
    fun bob(periodMillis: Int) = sin(2 * PI.toFloat() * cycleProgress(elapsedMillis + (noise(seed, 9) * periodMillis).toLong(), periodMillis))
    // Called for every sprite on every frame: plain floats and an Offset, nothing allocated.
    val top = when (zone) {
        SwimZone.SURFACE -> .05f
        SwimZone.MIDDLE -> .3f
        SwimZone.BOTTOM -> .8f
    }
    val bottom = when (zone) {
        SwimZone.SURFACE -> .3f
        SwimZone.MIDDLE -> .65f
        SwimZone.BOTTOM -> 1f
    }
    val inZone = top + (bottom - top) * noise(seed, 4)
    val at = when (motion) {
        MotionFamily.SCHOOL -> {
            val school = seed shr 4
            val centre = .15f + .7f * swim(26_000 + (noise(school, 1) * 8_000).toInt(), school, 2)
            Offset(centre + (noise(seed, 3) - .5f) * .2f, (inZone + .03f * bob(3_000)).coerceIn(top, bottom))
        }
        MotionFamily.BOTTOM -> Offset(.05f + .9f * swim(36_000 + (noise(seed, 1) * 12_000).toInt(), seed, 2), .8f + .2f * noise(seed, 4))
        MotionFamily.GLIDE -> Offset(.05f + .9f * swim(44_000 + (noise(seed, 1) * 12_000).toInt(), seed, 2), (inZone + .03f * bob(8_000)).coerceIn(top, bottom))
        MotionFamily.CRAWL -> {
            // Most crawl on the sand; one in four on the front glass.
            val onGlass = noise(seed, 6) < .25f
            Offset(.7f * noise(seed, 1) + .3f * swim(80_000, seed, 2), if (onGlass) .45f + .3f * noise(seed, 4) else .82f + .18f * noise(seed, 4))
        }
        MotionFamily.SLOW -> Offset(.1f + .7f * noise(seed, 1) + .1f * swim(40_000, seed, 2), (inZone + .02f * bob(7_000)).coerceIn(top, bottom))
    }
    return Offset(at.x.coerceIn(0f, 1f) * width, at.y.coerceIn(0f, 1f) * height)
}

/** A stable pseudo-random 0..1 for a seed and a salt (an integer hash, so it never changes between runs). */
private fun noise(seed: Int, salt: Int): Float {
    var h = seed * -0x61c88647 + salt * -0x7a143595
    h = (h xor (h ushr 16)) * 0x7feb352d
    h = (h xor (h ushr 15)) * -0x7b935975
    h = h xor (h ushr 16)
    return (h ushr 8) / 16_777_216f
}

/** Every animal of the present groups, the ones the scene could draw a sprite for: plants are decor. */
fun sceneAnimals(present: List<Inhabitant>): Int = present.filter { it.family != DrawingFamily.PLANT }.sumOf { it.count.coerceAtLeast(0) }

/**
 * What an Aquarium's mini-scene draws: its sprites and its decor plants. [animals] counts every animal it stands for,
 * more than the sprites past the scene's cap.
 */
data class MiniScene(val sprites: List<SceneSprite>, val plants: Int, val animals: Int = sprites.size) {
    /** Animals the scene has no sprite for, so the hero can say so. */
    val unshown: Int get() = (animals - sprites.size).coerceAtLeast(0)

    companion object {
        val Empty = MiniScene(emptyList(), 0)
    }
}

/** The mini-scene of every Aquarium with inhabitants, at most [max] sprites each; none while the encyclopedia is [encyclopedia] null (loading). */
fun miniScenes(byAquarium: Map<String, List<Inhabitant>>, encyclopedia: List<Species>?, max: Int): Map<String, MiniScene> {
    if (encyclopedia == null) return emptyMap()
    val species = encyclopedia.associateBy { it.id }
    return byAquarium.mapValues { (_, groups) -> MiniScene(sceneSprites(groups, species, max), decorPlants(groups), sceneAnimals(groups)) }
}

/** The encyclopedia: null while loading (so a scene does not flash silhouettes), empty when the file is unreadable. */
@Composable
fun rememberEncyclopedia(): State<List<Species>?> = produceState<List<Species>?>(null) {
    value = try { loadEncyclopedia() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
}

/** The list thumbnails' mini-scenes (40 dp: at most 3 sprites, as the small widget), by Aquarium id. */
@Composable
fun rememberThumbnailScenes(byAquarium: Map<String, List<Inhabitant>>): Map<String, MiniScene> {
    val encyclopedia by rememberEncyclopedia()
    return remember(byAquarium, encyclopedia) { miniScenes(byAquarium, encyclopedia, max = THUMBNAIL_SPRITES) }
}

/** A 40-44 dp thumbnail draws at most this many sprites (the small widget's cap). */
internal const val THUMBNAIL_SPRITES = 3

package com.maximerollin.aqualog.widget

import com.maximerollin.aqualog.shared.encyclopedia.DrawingFamily
import com.maximerollin.aqualog.shared.encyclopedia.PresentGroup
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SceneLanesTest {
    private fun group(family: DrawingFamily, count: Int) = PresentGroup(null, family, count)

    @Test
    fun noInhabitants_emptyScene() = assertTrue(sceneLanes(emptyList()).isEmpty())

    @Test
    fun eachGroupSwimsInItsOwnWay() {
        val lanes = sceneLanes(
            listOf(
                group(DrawingFamily.TETRA, 10),
                group(DrawingFamily.LIVEBEARER, 4),
                group(DrawingFamily.LABYRINTH, 2),
                group(DrawingFamily.CATFISH, 3),
                group(DrawingFamily.SNAIL, 1),
            ),
        )
        assertEquals(DrawingFamily.TETRA, lanes.getValue(SceneLane.SCHOOL).group.family)
        assertEquals(DrawingFamily.LIVEBEARER, lanes.getValue(SceneLane.GLIDE).group.family)
        assertEquals(DrawingFamily.LABYRINTH, lanes.getValue(SceneLane.SLOW).group.family)
        assertEquals(DrawingFamily.CATFISH, lanes.getValue(SceneLane.BOTTOM).group.family)
        assertEquals(DrawingFamily.SNAIL, lanes.getValue(SceneLane.CRAWL).group.family)
    }

    @Test
    fun aGroupShowsAsManyFishAsItHas_upToItsLaneSlots() {
        val lanes = sceneLanes(listOf(group(DrawingFamily.TETRA, 10), group(DrawingFamily.LIVEBEARER, 1)))
        assertEquals(3, lanes.getValue(SceneLane.SCHOOL).fish)
        assertEquals(1, lanes.getValue(SceneLane.GLIDE).fish)
    }

    @Test
    fun aSecondSchool_takesTheNextFreeLane_theBiggestSwimsFirst() {
        val lanes = sceneLanes(listOf(group(DrawingFamily.CYPRINID, 3), group(DrawingFamily.TETRA, 12)))
        assertEquals(DrawingFamily.TETRA, lanes.getValue(SceneLane.SCHOOL).group.family)
        assertEquals(DrawingFamily.CYPRINID, lanes.getValue(SceneLane.GLIDE).group.family)
        assertEquals(2, lanes.getValue(SceneLane.GLIDE).fish)
    }

    @Test
    fun aGroupWithNoFreeLane_isLeftOut() {
        // Shrimp and snails crawl; the bottom lane takes the second, nothing is left for the third.
        val lanes = sceneLanes(
            listOf(group(DrawingFamily.SHRIMP, 5), group(DrawingFamily.SNAIL, 3), group(DrawingFamily.SHRIMP, 1)),
        )
        assertEquals(setOf(SceneLane.CRAWL, SceneLane.BOTTOM), lanes.keys)
        assertEquals(listOf(5, 3), listOf(lanes.getValue(SceneLane.CRAWL).group.count, lanes.getValue(SceneLane.BOTTOM).group.count))
    }

    @Test
    fun plantsAndEmptyGroups_neverSwim() =
        assertTrue(sceneLanes(listOf(group(DrawingFamily.PLANT, 20), group(DrawingFamily.TETRA, 0))).isEmpty())
}

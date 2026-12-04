package com.maximerollin.aqualog.widget

import kotlin.test.Test
import kotlin.test.assertEquals

class VisibleTaskRowsTest {
    @Test
    fun tooShort_fitsNoRow() = assertEquals(0, visibleTaskRows(100f, taskCount = 3))

    // With the scene on the left, the header is one 28 dp line: the smallest 4×2 already lists a Tâche.
    @Test
    fun smallestWidget_fitsOneRow() = assertEquals(1, visibleTaskRows(110f, taskCount = 3))

    @Test
    fun smallestMediumWidget_fitsOneRow() = assertEquals(1, visibleTaskRows(130f, taskCount = 3))

    @Test
    fun tallWidget_fitsThree() = assertEquals(3, visibleTaskRows(250f, taskCount = 5))

    @Test
    fun fewerTasksThanSpace_showsTheTasks() = assertEquals(1, visibleTaskRows(250f, taskCount = 1))

    @Test
    fun noTasks_showsNoRow() = assertEquals(0, visibleTaskRows(250f, taskCount = 0))

    @Test
    fun midHeight_fitsAsManyAsRoomAllows() = assertEquals(2, visibleTaskRows(180f, taskCount = 3))

    // A 4×2 on the Pixel 9a launcher: two 104 dp rows and a 16 dp gap.
    @Test
    fun pixelLauncherDefault4x2_fitsThreeRows() = assertEquals(3, visibleTaskRows(224f, taskCount = 3))
}

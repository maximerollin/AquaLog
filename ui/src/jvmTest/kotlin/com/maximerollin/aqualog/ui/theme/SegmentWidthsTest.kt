package com.maximerollin.aqualog.ui.theme

import kotlin.test.Test
import kotlin.test.assertEquals

class SegmentWidthsTest {
    @Test
    fun labelsThatFitTheirShare_shareTheTrackEqually() = assertEquals(listOf(91, 91, 91, 90), segmentWidths(listOf(60, 80, 70, 50), 363))

    @Test
    fun oneLongLabel_takesItsWidth_andTheRestIsShared() =
        // « Litres » | « Gallons américains » in a 264 dp dialog: no scroll, no label cut.
        assertEquals(listOf(90, 174), segmentWidths(listOf(72, 156), 264))

    @Test
    fun labelsOutgrowingTheTrack_keepTheirWidth_andTheRowScrolls() = assertEquals(listOf(150, 160), segmentWidths(listOf(150, 160), 264))

    @Test
    fun noLabel_noSegment() = assertEquals(emptyList(), segmentWidths(emptyList(), 264))
}

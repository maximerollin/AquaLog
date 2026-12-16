package com.maximerollin.aqualog.home

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.maximerollin.aqualog.shared.Aquarium

/** The Aquarium's still mini-scene, with its [inhabitants]. */
@Composable
fun AquariumThumbnail(
    aquarium: Aquarium,
    size: Dp,
    modifier: Modifier = Modifier,
    inhabitants: List<SceneSprite> = emptyList(),
    decorPlants: Int = 0,
) {
    TankScene(aquarium, inhabitants, modifier.size(size).clip(RoundedCornerShape(12.dp)), decorPlants, animate = false)
}

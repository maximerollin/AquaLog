package com.maximerollin.aqualog.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ColorFilter
import androidx.glance.ImageProvider
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.semantics.testTag
import androidx.glance.unit.ColorProvider
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.maximerollin.aqualog.R
import com.maximerollin.aqualog.WidgetTarget
import com.maximerollin.aqualog.shared.encyclopedia.DrawingFamily
import com.maximerollin.aqualog.shared.encyclopedia.PresentGroup
import com.maximerollin.aqualog.shared.encyclopedia.SwimZone

class SmallTankWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val initial = tankWidgetContent(context, getAppWidgetState<Preferences>(context, id)[PINNED_AQUARIUM_ID])
        provideContent {
            val content = liveWidgetContent(initial) { tankWidgetContent(context, it[PINNED_AQUARIUM_ID]) }
            WidgetTheme { SmallTankContent(content) }
        }
    }
}

class SmallTankWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = SmallTankWidget()
}

@Composable
fun SmallTankContent(content: WidgetContent) {
    when (content) {
        WidgetContent.NoAquarium -> NoAquariumInvitation()
        WidgetContent.NeedsPro -> NeedsProInvitation()
        is WidgetContent.Tank -> SmallTank(content.text, content.groups)
        // shortcut: the small widget never loads every Aquarium; this falls back to the first one.
        is WidgetContent.Tanks -> content.rows.firstOrNull()?.let { SmallTank(it, content.firstGroups) } ?: NoAquariumInvitation()
    }
}

@Composable
private fun SmallTank(text: WidgetTankText, groups: List<PresentGroup>) {
    Box(
        widgetSurface(openAppAction(text.aquariumId, WidgetTarget.HOME))
            .semantics { contentDescription = text.contentDescription },
    ) {
        // The fish swim below the name and next step, not behind them.
        LiveScene(groups, GlanceModifier.fillMaxSize(), topInset = TEXT_HEIGHT)
        Column(
            GlanceModifier.fillMaxWidth().background(ImageProvider(R.drawable.widget_scene_scrim_top))
                .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 20.dp),
        ) {
            Text(
                text.name,
                style = TextStyle(color = SceneText, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 16.sp),
                maxLines = 1,
            )
            Row(GlanceModifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusDot(text, onScene = true)
                Text(
                    text.next,
                    style = TextStyle(color = SceneText, fontSize = 13.sp),
                    maxLines = 2,
                    modifier = GlanceModifier.padding(start = 6.dp),
                )
            }
        }
    }
}

// The name (16 sp) and up to two lines of next step (13 sp) with their padding, over the top of the scene.
private val TEXT_HEIGHT = 64.dp

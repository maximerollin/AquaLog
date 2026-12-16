package com.maximerollin.aqualog.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import com.maximerollin.aqualog.shared.encyclopedia.PresentGroup
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.maximerollin.aqualog.WidgetTarget

class TanksWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val initial = tanksWidgetContent(context)
        provideContent {
            val content = liveWidgetContent(initial) { tanksWidgetContent(context) }
            WidgetTheme { TanksContent(content) }
        }
    }
}

class TanksWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TanksWidget()
}

@Composable
fun TanksContent(content: WidgetContent) {
    when (content) {
        WidgetContent.NoAquarium -> NoAquariumInvitation()
        WidgetContent.NeedsPro -> NeedsProInvitation()
        // shortcut: « Mes bacs » never loads a single Aquarium; this falls back to the NoAquarium invitation.
        is WidgetContent.Tank -> NoAquariumInvitation()
        is WidgetContent.Tanks -> TankList(content.rows, content.firstGroups)
    }
}

/** The first Aquarium's live scene as a band on top, then one row per Aquarium. */
@Composable
private fun TankList(rows: List<WidgetTankText>, firstGroups: List<PresentGroup>) {
    Column(GlanceModifier.fillMaxSize().appWidgetBackground().cornerRadius(16.dp).background(GlanceTheme.colors.surface)) {
        // Decorative: only the rows open an Aquarium, each with its name read out.
        LiveScene(firstGroups, GlanceModifier.fillMaxWidth().height(SCENE_BAND_HEIGHT_DP.dp))
        LazyColumn(GlanceModifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 4.dp)) {
            items(rows, itemId = { it.aquariumId.hashCode().toLong() }) { TankRow(it) }
        }
    }
}

// Leaves one 48 dp row under the band in the smallest widget (110 dp).
private const val SCENE_BAND_HEIGHT_DP = 56

@Composable
private fun TankRow(text: WidgetTankText) {
    Row(
        GlanceModifier.fillMaxWidth().height(48.dp)
            .clickable(openAppAction(text.aquariumId, WidgetTarget.HOME))
            .semantics { contentDescription = text.contentDescription },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(text)
        Column(GlanceModifier.defaultWeight().padding(start = 12.dp)) {
            Text(text.name, style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 15.sp), maxLines = 1)
            Text(text.next, style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 13.sp), maxLines = 1)
        }
    }
}

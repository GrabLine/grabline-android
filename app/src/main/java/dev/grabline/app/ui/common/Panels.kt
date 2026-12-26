package dev.grabline.app.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.grabline.app.R
import dev.grabline.app.ui.theme.GrabLineColors

/** The title of a tab. Pages you go back from use [BackTopBar], at the same size. */
@Composable
fun PageTitle(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
        Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    }
}

/** The quiet name above a group, the same everywhere (the desktop app's SectionLabel). */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.semantics { heading() },
    )
}

/** A bordered group on the page's background, like the desktop app's cards. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) { Column(content = content) }
}

/** A state in words with its coloured dot. The word carries the meaning; the colour only helps to find it. */
@Composable
fun StateText(text: String, color: Color, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Top) {
        // In the middle of the text's first line, so it stays beside it when a long reason wraps.
        val line = with(LocalDensity.current) { MaterialTheme.typography.labelMedium.lineHeight.toDp() }
        Box(Modifier.height(line), contentAlignment = Alignment.Center) { Box(Modifier.size(8.dp).background(color, CircleShape)) }
        Text(text, style = MaterialTheme.typography.labelMedium, color = color)
    }
}

/** The logo as the launcher shows it. */
@Composable
fun BrandMark(modifier: Modifier = Modifier) {
    Box(modifier.size(28.dp).clip(MaterialTheme.shapes.small).background(GrabLineColors.Blue), contentAlignment = Alignment.Center) {
        // The launcher picture keeps a third of its size as a margin.
        Image(painterResource(R.drawable.ic_launcher_foreground), contentDescription = null, modifier = Modifier.requiredSize(42.dp))
    }
}

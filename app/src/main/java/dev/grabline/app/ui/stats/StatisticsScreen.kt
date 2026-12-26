package dev.grabline.app.ui.stats

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.grabline.app.GrabLineApp
import dev.grabline.app.R
import dev.grabline.app.engine.PhoneJob
import dev.grabline.app.ui.common.Panel
import dev.grabline.app.ui.common.SectionTitle
import dev.grabline.app.ui.downloads.FileKind
import dev.grabline.app.ui.downloads.kindIcon
import dev.grabline.app.ui.downloads.sizeText
import dev.grabline.app.ui.settings.BackRow
import dev.grabline.app.ui.theme.MonoNumbers
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.flowOf

/** What this phone has downloaded: the desktop dashboard's totals, sized for a phone. */
@Composable
fun StatisticsScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val jobs by remember { (context.applicationContext as? GrabLineApp)?.container?.phone?.jobs ?: flowOf(emptyList<PhoneJob>()) }
        .collectAsState(initial = null)
    val list = jobs ?: return
    val stats = remember(list) { phoneStats(list, Instant.now(), ZoneId.systemDefault()) }
    StatisticsContent(stats, onBack, modifier)
}

@Composable
fun StatisticsContent(stats: PhoneStats, onBack: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        BackRow(stringResource(R.string.stats_title), onBack)
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(if (stats.all.files == 0) R.string.stats_none else R.string.stats_note),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (stats.all.files == 0) return@Column
            Panel(Modifier.padding(top = 8.dp)) {
                HeadLine()
                TallyLine(stringResource(R.string.stats_today), stats.today)
                TallyLine(stringResource(R.string.stats_week), stats.week)
                TallyLine(stringResource(R.string.stats_month), stats.month)
                TallyLine(stringResource(R.string.stats_all), stats.all)
            }
            SectionTitle(stringResource(R.string.stats_kinds), Modifier.padding(top = 12.dp))
            Panel {
                HeadLine()
                stats.kinds.forEach { (kind, tally) -> TallyLine(stringResource(kindName(kind)), tally, kindIcon(kind)) }
            }
        }
    }
}

/** Names the two number columns. Screen readers hear them on every line instead. */
@Composable
private fun HeadLine() {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp).clearAndSetSemantics { },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("", modifier = Modifier.weight(1f))
        Text(stringResource(R.string.stats_files), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            stringResource(R.string.stats_downloaded), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End, modifier = Modifier.weight(WIDE),
        )
    }
}

@Composable
private fun TallyLine(label: String, tally: Tally, icon: ImageVector? = null) {
    val files = NumberFormat.getIntegerInstance().format(tally.files)
    val size = sizeText(LocalContext.current, tally.bytes)
    val spoken = "$label, ${stringResource(R.string.stats_files)} $files, ${stringResource(R.string.stats_downloaded)} $size"
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp)
            .clearAndSetSemantics { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(files, style = MonoNumbers, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(size, style = MonoNumbers, textAlign = TextAlign.End, modifier = Modifier.weight(WIDE))
    }
}

@StringRes
private fun kindName(kind: FileKind): Int = when (kind) {
    FileKind.Video -> R.string.files_video
    FileKind.Audio -> R.string.files_audio
    FileKind.Image -> R.string.files_images
    FileKind.Document -> R.string.files_documents
    FileKind.Archive -> R.string.files_archives
    FileKind.Program -> R.string.files_programs
    FileKind.Torrent -> R.string.files_torrents
}

private const val WIDE = 0.6f

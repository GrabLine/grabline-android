package dev.grabline.app.ui.common

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.grabline.app.R
import dev.grabline.app.ui.theme.Button

/** The three ways to download, in the empty Downloads list and in Settings. */
@Composable
fun HowToDownload(modifier: Modifier = Modifier, onBrowse: (() -> Unit)? = null) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Text(
            stringResource(R.string.howto_heading),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        Way(R.drawable.ic_tab_browser, R.string.howto_browse_title, R.string.howto_browse_text)
        Way(R.drawable.ic_paste, R.string.howto_paste_title, R.string.howto_paste_text)
        Way(R.drawable.ic_share, R.string.howto_share_title, R.string.howto_share_text)
        if (onBrowse != null) {
            Button(onClick = onBrowse, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.howto_open_browser)) }
        }
    }
}

@Composable
private fun Way(@DrawableRes icon: Int, @StringRes title: Int, @StringRes text: Int) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

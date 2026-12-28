package io.github.jqssun.airplay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jqssun.airplay.R
import io.github.jqssun.airplay.ui.theme.LocalBuzinDark

internal enum class AppDestination(val labelRes: Int, val icon: ImageVector) {
    OVERVIEW(R.string.tab_overview, Icons.Default.Cast),
    LOGS(R.string.tab_logs, Icons.AutoMirrored.Filled.Article),
    TOOLS(R.string.tab_tools, Icons.Default.Build),
    SETTINGS(R.string.tab_settings, Icons.Default.Settings)
}

@Composable
internal fun TvSidebar(destinations: List<AppDestination>, selected: AppDestination, onSelect: (AppDestination) -> Unit) {
    val primary = MaterialTheme.colorScheme.primary
    val colors = MaterialTheme.colorScheme
    val sidebar = if (LocalBuzinDark.current) colors.surfaceContainerLowest else colors.surfaceContainerHigh
    Column(Modifier.width(172.dp).fillMaxHeight().background(sidebar)
        .padding(end = 12.dp, top = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        destinations.forEach { t ->
            val active = selected == t
            val shape = RoundedCornerShape(12.dp)
            Surface(onClick = { onSelect(t) }, shape = shape,
                color = if (active) colors.primaryContainer else Color.Transparent,
                contentColor = if (active) primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)
                    .semantics { role = Role.Tab; this.selected = active }
                    .dpadFocus(shape, selected = active)) {
                Row(Modifier.padding(start = 6.dp, end = 9.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Box(Modifier.width(3.dp).height(22.dp).background(if (active) primary else Color.Transparent, RoundedCornerShape(2.dp)))
                    Icon(t.icon, null, Modifier.size(21.dp))
                    Text(stringResource(t.labelRes), modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

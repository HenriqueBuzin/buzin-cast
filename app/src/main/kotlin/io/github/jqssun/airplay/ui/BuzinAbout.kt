package io.github.jqssun.airplay.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import java.util.Calendar
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.jqssun.airplay.BuildConfig
import io.github.jqssun.airplay.R
import io.github.jqssun.airplay.ui.theme.LocalBuzinDark

@Composable
internal fun BuzinAbout(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val tv = isTv()
    val closeFocus = remember { FocusRequester() }
    var licenses by remember { mutableStateOf(false) }
    val currentYear = remember { Calendar.getInstance().get(Calendar.YEAR) }
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    val muted = colors.onSurfaceVariant
    val dark = LocalBuzinDark.current
    val maxHeight = LocalConfiguration.current.screenHeightDp.dp * 0.92f
    val noBrowser = stringResource(R.string.buzin_no_browser)
    val openLink: (String) -> Unit = { url ->
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, noBrowser, Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(licenses) { if (tv) closeFocus.requestFocusUntilLanded() }

    if (licenses) {
        AlertDialog(
            onDismissRequest = { licenses = false },
            title = { Text(stringResource(R.string.buzin_licenses)) },
            text = {
                Text(stringResource(R.string.buzin_credits), Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = {
                TextButton(onClick = { licenses = false }, modifier = Modifier.focusRequester(closeFocus).dpadFocus()) {
                    Text(stringResource(R.string.buzin_back_about))
                }
            },
        )
        return
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.widthIn(max = 620.dp).fillMaxWidth(0.94f).heightIn(max = maxHeight),
            shape = RoundedCornerShape(24.dp),
            color = colors.surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val cardShape = RoundedCornerShape(16.dp)
                    Row(Modifier.fillMaxWidth()
                        .background(Brush.linearGradient(listOf(colors.primaryContainer, colors.surfaceVariant)), cardShape)
                        .border(1.dp, accent.copy(alpha = 0.30f), cardShape).padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(58.dp).background(accent.copy(alpha = 0.09f), RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                            Image(painterResource(R.drawable.buzin_mark), null, Modifier.size(42.dp))
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(R.string.app_name), fontSize = 24.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold)
                            Text(stringResource(R.string.buzin_about_tagline), fontSize = 12.sp, lineHeight = 17.sp, color = muted)
                            Text(stringResource(R.string.buzin_version, BuildConfig.VERSION_NAME),
                                modifier = Modifier.background(accent.copy(alpha = 0.10f), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 7.dp, vertical = 3.dp), fontSize = 11.sp, lineHeight = 15.sp,
                                color = colors.onPrimaryContainer, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Row(Modifier.fillMaxWidth().background(colors.surfaceVariant, cardShape)
                        .border(1.dp, colors.outlineVariant, cardShape).padding(horizontal = 15.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.buzin_maintained_by), Modifier.weight(1f),
                            fontSize = 13.sp, lineHeight = 18.sp, color = muted)
                        // Use the exact registered lockup from the corporate kit,
                        // including the ® adjacent to the top right of the wordmark.
                        Image(painterResource(if (dark) R.drawable.buzin_solutions_logo_registered else R.drawable.buzin_solutions_logo_light_registered),
                            contentDescription = "Buzin Solutions®",
                            modifier = Modifier.size(if (tv) 156.dp else 120.dp, if (tv) 54.dp else 40.dp),
                            contentScale = ContentScale.Fit)
                    }
                    Column(Modifier.fillMaxWidth().background(colors.surfaceVariant, cardShape)
                        .border(1.dp, colors.outlineVariant, cardShape).padding(4.dp)) {
                        AboutLink(Icons.Default.Language, stringResource(R.string.buzin_website), "buzin.solutions", external = true) {
                            openLink("https://buzin.solutions")
                        }
                        HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = colors.outlineVariant)
                        AboutLink(Icons.Default.Code, stringResource(R.string.buzin_source), "GitHub · HenriqueBuzin/buzin-cast", external = true) {
                            openLink("https://github.com/HenriqueBuzin/buzin-cast")
                        }
                        HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = colors.outlineVariant)
                        AboutLink(Icons.Default.Gavel, stringResource(R.string.buzin_licenses), stringResource(R.string.buzin_licenses_detail), external = false) {
                            licenses = true
                        }
                    }
                    Text("© $currentYear Buzin Solutions LTDA", Modifier.fillMaxWidth(), fontSize = 10.sp,
                        lineHeight = 14.sp, color = muted, textAlign = TextAlign.Center)
                }
                Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth().focusRequester(closeFocus).dpadFocus(RoundedCornerShape(12.dp)), shape = RoundedCornerShape(12.dp)) {
                    Text(stringResource(R.string.buzin_close))
                }
            }
        }
    }
}

@Composable
private fun AboutLink(icon: ImageVector, title: String, detail: String, external: Boolean, onClick: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val shape = RoundedCornerShape(10.dp)
    Row(Modifier.fillMaxWidth().padding(2.dp).clip(shape).dpadFocus(shape).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(32.dp).background(accent.copy(alpha = 0.09f), RoundedCornerShape(9.dp)), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(18.dp), tint = accent)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
            Text(detail, fontSize = 11.sp, lineHeight = 16.sp, color = muted)
        }
        Icon(if (external) Icons.Default.OpenInNew else Icons.Default.ChevronRight, null, Modifier.size(16.dp), tint = muted)
    }
}

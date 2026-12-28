package io.github.jqssun.airplay.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jqssun.airplay.R
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.ui.graphics.graphicsLayer

@Composable
fun BuzinWelcome(serverName: String, running: Boolean, onToggle: (() -> Unit)? = null) {
    var about by remember { mutableStateOf(false) }
    val tv = isTv()
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    val muted = colors.onSurfaceVariant
    val panelShape = RoundedCornerShape(20.dp)
    val toggleFocus = remember { FocusRequester() }
    val entrance = remember { Animatable(0f) }
    LaunchedEffect(Unit) { entrance.animateTo(1f, tween(550, easing = FastOutSlowInEasing)) }
    LaunchedEffect(running, onToggle != null) { if (tv && onToggle != null) toggleFocus.requestFocusUntilLanded() }
    val identity: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.buzin_hero), fontSize = if (tv) 34.sp else 29.sp,
                    lineHeight = if (tv) 39.sp else 34.sp, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface)
                Text(stringResource(R.string.buzin_hero_detail), color = muted, fontSize = 13.sp, lineHeight = 20.sp)
            }
            Column(Modifier.fillMaxWidth()
                .background(Brush.linearGradient(listOf(colors.primaryContainer, colors.surface)), panelShape)
                .border(1.dp, accent.copy(alpha = 0.45f), panelShape).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.buzin_receiver_label), fontSize = 11.sp, lineHeight = 15.sp,
                    letterSpacing = 0.6.sp, color = accent, fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(42.dp).background(accent.copy(alpha = 0.13f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center) {
                        Icon(if (running) Icons.Default.CastConnected else Icons.Default.Cast, null,
                            tint = accent, modifier = Modifier.size(24.dp))
                    }
                    Text(serverName, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f))
                }
                HorizontalDivider(color = accent.copy(alpha = 0.23f))
                Text(stringResource(R.string.buzin_rename_hint), color = muted, fontSize = 11.sp, lineHeight = 16.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onToggle != null) {
                    if (running) OutlinedButton(onClick = onToggle, shape = RoundedCornerShape(12.dp), modifier = Modifier.focusRequester(toggleFocus).dpadFocus(RoundedCornerShape(12.dp))) { Text(stringResource(R.string.btn_stop)) }
                    else Button(onClick = onToggle, shape = RoundedCornerShape(12.dp), modifier = Modifier.focusRequester(toggleFocus).dpadFocus(RoundedCornerShape(12.dp))) { Text(stringResource(R.string.btn_start)) }
                }
                TextButton(onClick = { about = true }, modifier = Modifier.dpadFocus()) {
                    Icon(Icons.Default.Info, null, Modifier.size(17.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.buzin_about))
                }
            }
        }
    }
    val instructions: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().background(colors.surface, panelShape)
            .border(1.dp, colors.outlineVariant, panelShape).padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(stringResource(R.string.buzin_connect_heading), fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
            listOf(R.string.buzin_step_wifi, R.string.buzin_step_mirror, R.string.buzin_step_choose)
                .forEachIndexed { index, text ->
                    if (index > 0) HorizontalDivider(color = colors.outlineVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(36.dp).background(accent.copy(alpha = 0.12f), RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
                            Text("0${index + 1}", color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(stringResource(text), fontSize = 13.sp, lineHeight = 20.sp, color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f))
                    }
                }
        }
    }
    Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(lerp(colors.background, colors.primaryContainer, 0.20f), colors.background)))) {
        BuzinSignal(Modifier.matchParentSize(), active = running)
        Column(Modifier.fillMaxSize().graphicsLayer {
            alpha = entrance.value
            translationY = (1f - entrance.value) * 16.dp.toPx()
        }.verticalScroll(rememberScrollState()).padding(if (tv) 28.dp else 22.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)) {
            WelcomeHeader(running)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (tv && maxWidth >= 680.dp) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(26.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1.1f)) { identity() }
                        Box(Modifier.weight(1f)) { instructions() }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) { identity(); instructions() }
                }
            }
        }
    }
    if (about) BuzinAbout(onDismiss = { about = false })
}

/** Keep the receiver status and app identity readable on compact or localized layouts. */
@Composable
private fun WelcomeHeader(running: Boolean) {
    val status = if (running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    val brand: @Composable (Modifier) -> Unit = { modifier ->
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.buzin_mark), null, Modifier.size(36.dp))
            Text(stringResource(R.string.app_name), fontSize = 19.sp, fontWeight = FontWeight.Bold)
        }
    }
    val indicator: @Composable (Modifier) -> Unit = { modifier ->
        Row(modifier.heightIn(min = 36.dp).background(status.copy(alpha = 0.08f), CircleShape)
            .border(1.dp, status.copy(alpha = 0.28f), CircleShape).padding(horizontal = 16.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            Box(Modifier.size(7.dp).background(status, CircleShape))
            Text(stringResource(if (running) R.string.buzin_ready else R.string.stopped_label), color = status,
                fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 400.dp) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                brand(Modifier.fillMaxWidth())
                indicator(Modifier.align(Alignment.End))
            }
        } else {
            val statusMaxWidth = maxWidth * 0.48f
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                brand(Modifier.weight(1f))
                indicator(Modifier.widthIn(max = statusMaxWidth))
            }
        }
    }
}

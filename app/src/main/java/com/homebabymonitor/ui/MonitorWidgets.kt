package com.homebabymonitor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.homebabymonitor.MonitorState

@Composable
private fun GlassPanel(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.08f
    val shape = RoundedCornerShape(26.dp)
    val edge = Brush.verticalGradient(listOf(
        Color.White.copy(alpha = if (dark) 0.20f else 0.95f),
        scheme.outlineVariant.copy(alpha = if (dark) 0.35f else 0.55f)
    ))
    val decoration = modifier.clip(shape)
        .background(Brush.verticalGradient(glassPanelStops(scheme)))
        .border(1.dp, edge, shape)
    Box(if (onClick == null) decoration else decoration.clickable(onClick = onClick)) {
        content()
    }
}

@Composable
internal fun Panel(content: @Composable ColumnScope.() -> Unit) {
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
internal fun ExpandablePanel(
    title: String,
    icon: ImageVector,
    initiallyExpanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    Panel {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .clickable(onClickLabel = if (expanded) "Свернуть" else "Развернуть") { expanded = !expanded }
            .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = teal)
            Spacer(Modifier.width(12.dp))
            Text(title, Modifier.weight(1f), color = foreground, fontWeight = FontWeight.Medium)
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, tint = muted)
        }
        if (expanded) content()
    }
}

@Composable
internal fun StatusHeader(title: String, state: MonitorState) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(title, color = foreground, fontSize = 27.sp, fontWeight = FontWeight.SemiBold)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(8.dp).background(
                if (state.connected) teal else if (state.error.isNotBlank()) coral else muted,
                CircleShape
            ))
            Text(state.status, color = muted, fontSize = 13.sp)
        }
    }
}

@Composable
internal fun ActionCard(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    GlassPanel(Modifier.fillMaxWidth(), onClick = onClick) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = CircleShape) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(13.dp).size(26.dp))
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, color = foreground, fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
                Text(subtitle, color = muted, fontSize = 13.sp)
            }
            Icon(Icons.Default.ChevronRight, null, tint = muted)
        }
    }
}

@Composable
internal fun Detail(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = muted, fontSize = 13.sp)
        Spacer(Modifier.width(10.dp))
        Text(value, Modifier.weight(1f), color = foreground, fontWeight = FontWeight.Medium,
            fontSize = 13.sp, textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}

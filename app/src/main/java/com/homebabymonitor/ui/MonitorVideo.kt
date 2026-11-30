package com.homebabymonitor.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.accessibility.AccessibilityManager
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.homebabymonitor.MonitorBus
import com.homebabymonitor.MonitorState
import com.homebabymonitor.core.fullscreenControlsVisible
import kotlinx.coroutines.delay
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
internal fun VideoPane(
    state: MonitorState,
    cameraPreview: Boolean,
    modifier: Modifier,
    crop: Boolean = false,
    onExpand: (() -> Unit)? = null
) {
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { context ->
                SurfaceViewRenderer(context).apply {
                    init(MonitorBus.eglBase.eglBaseContext, null)
                    setEnableHardwareScaler(true)
                    setMirror(false)
                    setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                    tag = false
                    MonitorBus.attachRenderer(this, cameraPreview)
                }
            },
            update = { renderer ->
                renderer.visibility = if (cameraPreview || state.connected) View.VISIBLE else View.INVISIBLE
                if (renderer.tag != crop) {
                    renderer.setScalingType(
                        if (crop) RendererCommon.ScalingType.SCALE_ASPECT_FILL
                        else RendererCommon.ScalingType.SCALE_ASPECT_FIT
                    )
                    renderer.tag = crop
                }
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = { renderer ->
                MonitorBus.detachRenderer(renderer, cameraPreview)
                renderer.release()
            }
        )
        if ((!cameraPreview && !state.connected) ||
            (cameraPreview && state.actualVideo.isEmpty())) {
            Column(
                modifier = if (cameraPreview) Modifier else Modifier.matchParentSize().background(Color.Black),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (!cameraPreview) {
                    Icon(Icons.Default.WifiOff, null, tint = Color(0xFFABB9C6), modifier = Modifier.size(30.dp))
                    Spacer(Modifier.height(7.dp))
                }
                Text(if (cameraPreview) "Запускаем предпросмотр…" else if (state.status == "Видео задерживается")
                    "Видео задерживается" else "Нет видеосигнала",
                    color = Color.White, fontSize = 13.sp)
            }
        }
        if (onExpand != null) {
            IconButton(
                onClick = onExpand,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
                    .background(videoGlassFill, RoundedCornerShape(50))
                    .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(50))
            ) {
                Icon(Icons.Default.Fullscreen, "Развернуть видео на весь экран", tint = Color.White)
            }
        }
    }
}

@Composable
internal fun FullscreenMonitor(state: MonitorState, onClose: () -> Unit) {
    val context = LocalContext.current
    val activity = context.findActivity()
    var crop by rememberSaveable { mutableStateOf(false) }
    var requestedControls by remember { mutableStateOf(true) }
    val accessibility = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var touchExploration by remember(accessibility) { mutableStateOf(accessibility?.isTouchExplorationEnabled == true) }
    DisposableEffect(accessibility) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { touchExploration = it }
        accessibility?.addTouchExplorationStateChangeListener(listener)
        onDispose { accessibility?.removeTouchExplorationStateChangeListener(listener) }
    }
    LaunchedEffect(requestedControls, state.connected, touchExploration, crop) {
        if (requestedControls && state.connected && !touchExploration) {
            delay(3500)
            requestedControls = false
        }
    }
    val controlsVisible = fullscreenControlsVisible(requestedControls, state.connected, touchExploration)
    DisposableEffect(activity) {
        val window = activity?.window
        val controller = window?.let { WindowInsetsControllerCompat(it, it.decorView) }
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        VideoPane(state, cameraPreview = false, modifier = Modifier.fillMaxSize(), crop = crop)
        Box(Modifier.matchParentSize().clickable(
            enabled = state.connected && !touchExploration,
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClickLabel = if (controlsVisible) "Скрыть управление" else "Показать управление"
        ) { requestedControls = !controlsVisible })
        if (controlsVisible) Row(Modifier.align(Alignment.TopEnd).padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButton(onClick = { crop = !crop; requestedControls = true },
                modifier = Modifier.background(videoGlassFill, RoundedCornerShape(50))
                    .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(50))) {
                Icon(Icons.Default.AspectRatio, if (crop) "Без обрезки" else "Заполнить экран", tint = Color.White)
            }
            IconButton(onClick = onClose,
                modifier = Modifier.background(videoGlassFill, RoundedCornerShape(50))
                    .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(50))) {
                Icon(Icons.Default.CloseFullscreen, "Выйти из полноэкранного режима", tint = Color.White)
            }
        }
    }
}

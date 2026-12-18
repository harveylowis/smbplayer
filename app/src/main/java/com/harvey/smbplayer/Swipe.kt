package com.harvey.smbplayer

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Geser baris ke kiri sampai tombol merah "Hapus" muncul; ketuk tombolnya untuk menghapus. */
@Composable
fun SwipeRevealRow(onDelete: () -> Unit, content: @Composable () -> Unit) {
    val maxPx = with(LocalDensity.current) { 96.dp.toPx() }
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    Box(Modifier.fillMaxWidth()) {
        Box(
            Modifier.matchParentSize().background(Color(0xFFD32F2F)),
            contentAlignment = Alignment.CenterEnd
        ) {
            TextButton(
                onClick = {
                    scope.launch { offset.animateTo(0f) }
                    onDelete()
                },
                modifier = Modifier.width(96.dp).fillMaxHeight()
            ) { Text("Hapus", color = Color.White) }
        }
        Box(
            Modifier
                .offset { IntOffset(offset.value.roundToInt(), 0) }
                .background(MaterialTheme.colorScheme.background)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            scope.launch { offset.animateTo(if (offset.value < -maxPx / 2) -maxPx else 0f) }
                        },
                        onDragCancel = {
                            scope.launch { offset.animateTo(if (offset.value < -maxPx / 2) -maxPx else 0f) }
                        },
                        onHorizontalDrag = { change, dx ->
                            change.consume()
                            scope.launch { offset.snapTo((offset.value + dx).coerceIn(-maxPx, 0f)) }
                        }
                    )
                }
        ) { content() }
    }
}

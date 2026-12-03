package com.example.campusschedule.importing

import com.example.campusschedule.importing.ocr.OriginalPhoto
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity

@Composable
internal fun OriginalPhotoDialog(photo: OriginalPhoto, onClose: () -> Unit) {
    val bitmap = photo.bitmap
    var scale by remember(bitmap) { mutableFloatStateOf(1f) }
    var offset by remember(bitmap) { mutableStateOf(Offset.Zero) }
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("原图 · " + photo.width + " × " + photo.height) },
        text = {
            val ratio = (bitmap.width.toFloat() / bitmap.height).coerceIn(0.58f, 1.8f)
            BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(ratio).clipToBounds()) {
                val halfWidth = with(LocalDensity.current) { maxWidth.toPx() / 2 }
                val halfHeight = with(LocalDensity.current) { maxHeight.toPx() / 2 }
                val gestures = rememberTransformableState { zoom, pan, _ ->
                    val next = (scale * zoom).coerceIn(1f, 6f)
                    val maxX = (next - 1) * halfWidth
                    val maxY = (next - 1) * halfHeight
                    offset = Offset((offset.x + pan.x).coerceIn(-maxX, maxX), (offset.y + pan.y).coerceIn(-maxY, maxY))
                    scale = next
                }
                Box(Modifier.matchParentSize().transformable(gestures), contentAlignment = Alignment.Center) {
                    Image(
                        bitmap = image, contentDescription = "选择的原始课表图片，可双指缩放",
                        modifier = Modifier.matchParentSize().graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        },
                        contentScale = ContentScale.Fit,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭原图") } },
    )
}

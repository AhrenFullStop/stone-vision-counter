package com.ahrenfullstop.stonevisioncounter.ui

import android.content.Context
import android.graphics.Bitmap
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahrenfullstop.stonevisioncounter.data.CountHistoryStore
import com.ahrenfullstop.stonevisioncounter.vision.ImageConversion
import com.ahrenfullstop.stonevisioncounter.vision.StoneCounter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.opencv.core.Mat
import java.io.File
import kotlin.math.min
import kotlin.math.sqrt

private data class StonePoint(val x: Float, val y: Float, val manual: Boolean)

@Composable
fun ResultScreen(
    photoFile: File,
    onRetake: () -> Unit,
    onSaved: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var bgrMat by remember { mutableStateOf<Mat?>(null) }
    var stoneRadius by remember { mutableStateOf(0f) }
    var points by remember { mutableStateOf(listOf<StonePoint>()) }
    var sensitivity by remember { mutableIntStateOf(StoneCounter.DEFAULT_SENSITIVITY) }
    var isAnalyzing by remember { mutableStateOf(true) }
    var label by remember { mutableStateOf("") }
    var isSaving by remember { mutableStateOf(false) }

    // Decode once, then re-run the algorithm whenever sensitivity changes.
    LaunchedEffect(photoFile) {
        val (bmp, mat) = withContext(Dispatchers.Default) {
            val upright = ImageConversion.loadUprightBitmap(photoFile)
            upright to ImageConversion.bitmapToBgrMat(upright)
        }
        bitmap = bmp
        bgrMat = mat
    }

    LaunchedEffect(bgrMat, sensitivity) {
        val mat = bgrMat ?: return@LaunchedEffect
        isAnalyzing = true
        val result = withContext(Dispatchers.Default) {
            StoneCounter.count(mat, sensitivity)
        }
        points = result.centroids.map { StonePoint(it.x, it.y, manual = false) }
        stoneRadius = result.stoneRadius
        isAnalyzing = false
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f)) {
            val bmp = bitmap
            if (bmp != null) {
                PhotoWithOverlay(
                    bitmap = bmp,
                    points = points,
                    stoneRadius = stoneRadius,
                    onTap = { ix, iy ->
                        points = applyTap(points, ix, iy, stoneRadius)
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    },
                )
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }

            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 24.dp),
                shape = MaterialTheme.shapes.large,
                color = Color.Black.copy(alpha = 0.6f),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                ) {
                    if (isAnalyzing) {
                        CircularProgressIndicator(
                            modifier = Modifier.padding(end = 12.dp).size(20.dp),
                            color = Color.White,
                            strokeWidth = 2.dp,
                        )
                    }
                    Text(
                        text = "${points.size}",
                        color = Color.White,
                        fontSize = 40.sp,
                    )
                    Text(
                        text = " stones",
                        color = Color.White,
                        fontSize = 18.sp,
                        modifier = Modifier.padding(start = 4.dp, top = 14.dp),
                    )
                }
            }
        }

        Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 8.dp) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Sensitivity", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Slider(
                    value = sensitivity.toFloat(),
                    onValueChange = { sensitivity = it.toInt() },
                    valueRange = 0f..100f,
                )
                Text(
                    "Tap a missed stone to add it, tap a marker to remove it.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Batch label (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )

                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(onClick = onRetake, modifier = Modifier.weight(1f)) {
                        Text("Retake")
                    }
                    Button(
                        onClick = {
                            val bmp = bitmap ?: return@Button
                            isSaving = true
                            scope.launch {
                                saveToHistory(context, bmp, points, label)
                                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                                isSaving = false
                                onSaved()
                            }
                        },
                        enabled = !isSaving && bitmap != null,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (isSaving) "Saving..." else "Save count")
                    }
                }
            }
        }
    }
}

@Composable
private fun PhotoWithOverlay(
    bitmap: Bitmap,
    points: List<StonePoint>,
    stoneRadius: Float,
    onTap: (Float, Float) -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        val density = LocalDensity.current
        val boxW = with(density) { maxWidth.toPx() }
        val boxH = with(density) { maxHeight.toPx() }
        val imgW = bitmap.width.toFloat()
        val imgH = bitmap.height.toFloat()
        val scale = min(boxW / imgW, boxH / imgH)
        val dispW = imgW * scale
        val dispH = imgH * scale
        val offsetX = (boxW - dispW) / 2f
        val offsetY = (boxH - dispH) / 2f
        val dotRadiusPx = maxOf(6f, stoneRadius * scale * 0.5f)

        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )

        androidx.compose.foundation.Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(points, scale, offsetX, offsetY) {
                    detectTapGestures { tap ->
                        val ix = (tap.x - offsetX) / scale
                        val iy = (tap.y - offsetY) / scale
                        if (ix in 0f..imgW && iy in 0f..imgH) onTap(ix, iy)
                    }
                },
        ) {
            for (p in points) {
                val cx = offsetX + p.x * scale
                val cy = offsetY + p.y * scale
                val color = if (p.manual) Color(0xFF42A5F5) else Color(0xFF4CD964)
                drawCircle(color = color, radius = dotRadiusPx, center = Offset(cx, cy), style =
                    androidx.compose.ui.graphics.drawscope.Stroke(width = 3f))
                drawCircle(color = color, radius = 3f, center = Offset(cx, cy))
            }
        }
    }
}

/** Tap near an existing marker removes it; otherwise adds a manual marker. */
private fun applyTap(
    points: List<StonePoint>,
    x: Float,
    y: Float,
    stoneRadius: Float,
): List<StonePoint> {
    val hitRadius = maxOf(20f, stoneRadius * 0.6f)
    val hitIndex = points.indexOfFirst {
        val d = sqrt((it.x - x) * (it.x - x) + (it.y - y) * (it.y - y))
        d <= hitRadius
    }
    return if (hitIndex >= 0) {
        points.toMutableList().also { it.removeAt(hitIndex) }
    } else {
        points + StonePoint(x, y, manual = true)
    }
}

private suspend fun saveToHistory(
    context: Context,
    bitmap: Bitmap,
    points: List<StonePoint>,
    label: String,
) {
    withContext(Dispatchers.IO) {
        val thumb = Bitmap.createScaledBitmap(
            bitmap,
            600,
            (600.0 * bitmap.height / bitmap.width).toInt().coerceAtLeast(1),
            true,
        )
        CountHistoryStore(context).add(points.size, label, thumb)
    }
}

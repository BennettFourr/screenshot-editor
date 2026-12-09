package io.github.screenshoteditor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.CropSquare
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.FitScreen
import androidx.compose.material.icons.filled.Highlight
import androidx.compose.material.icons.filled.NorthEast
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Swatches = listOf(
    0xFF000000, 0xFFFFFFFF, 0xFFE53935, 0xFFFB8C00, 0xFFFDD835,
    0xFF43A047, 0xFF1E88E5, 0xFF8E24AA, 0xFFD81B60, 0xFF757575,
).map { it.toInt() }

private val EraserIcon: ImageVector by lazy {
    ImageVector.Builder("Eraser", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(14f, 3f); lineTo(21f, 10f); lineTo(15f, 16f); lineTo(8f, 9f); close()
        }
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f) {
            moveTo(8f, 9f); lineTo(3.5f, 13.5f); lineTo(10f, 20f); lineTo(15f, 16f)
            moveTo(10f, 20f); lineTo(20f, 20f)
        }
    }.build()
}

private fun Tool.icon(): ImageVector = when (this) {
    Tool.Crop -> Icons.Filled.Crop
    Tool.Pen -> Icons.Filled.Draw
    Tool.Highlighter -> Icons.Filled.Highlight
    Tool.Eraser -> EraserIcon
    Tool.Text -> Icons.Filled.TextFields
    Tool.Box -> Icons.Filled.CropSquare
    Tool.Arrow -> Icons.Filled.NorthEast
    Tool.Redact -> Icons.Filled.BlurOn
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    state: EditorState,
    onPick: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onCopy: () -> Unit,
    onClose: () -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }
    var confirmDiscard by remember { mutableStateOf(false) }
    val doc = state.doc

    LaunchedEffect(state.message) {
        state.message?.let { snackbar.showSnackbar(it); state.message = null }
    }

    val close = { if (state.dirty) confirmDiscard = true else onClose() }
    BackHandler(enabled = doc != null && (state.tool == Tool.Crop || state.dirty)) {
        if (state.tool == Tool.Crop) state.selectTool(Tool.Pen) else confirmDiscard = true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = close) { Icon(Icons.Filled.Close, "Close") } },
                actions = {
                    if (doc != null) {
                        IconButton(onClick = state::undo, enabled = state.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "Undo") }
                        IconButton(onClick = state::redo, enabled = state.canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "Redo") }
                    }
                    IconButton(onClick = onPick) { Icon(Icons.Filled.PhotoLibrary, "Open image") }
                    if (doc != null) {
                        IconButton(onClick = onCopy) { Icon(Icons.Filled.ContentCopy, "Copy") }
                        IconButton(onClick = onShare) { Icon(Icons.Filled.Share, "Share") }
                        FilledTonalButton(onClick = onSave, modifier = Modifier.padding(end = 8.dp)) { Text("Save") }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            )
        },
        bottomBar = {
            if (doc != null) {
                Column(Modifier.background(MaterialTheme.colorScheme.surfaceContainer).navigationBarsPadding()) {
                    Options(state)
                    ToolRow(state)
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(
            Modifier.padding(padding).fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            if (doc != null) {
                ImageCanvas(state)
                if (state.isZoomed) {
                    SmallFloatingActionButton(
                        onClick = state::resetView,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                    ) { Icon(Icons.Filled.FitScreen, "Fit to screen") }
                }
            } else if (!state.loading) {
                EmptyState(onPick)
            }
            if (state.loading) CircularProgressIndicator()
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard edits?") },
            text = { Text("Your changes haven't been saved, shared or copied.") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; onClose() }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") } },
        )
    }

    val editing = state.editingText
    if (state.textAt != null || editing != null) TextDialog(state, editing)
}

@Composable
private fun EmptyState(onPick: () -> Unit) {
    Column(
        Modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(Icons.Filled.Draw, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
        Text("Screenshot Editor", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Share a screenshot to Screenshot Editor, choose it from “Edit” or “Open with”, or pick an image here.",
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onPick) { Text("Choose image") }
    }
}

@Composable
private fun ImageCanvas(state: EditorState) {
    val doc = state.doc ?: return
    val image = remember(doc.bitmap) { doc.bitmap.asImageBitmap() }
    Canvas(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { state.viewSize = Size(it.width.toFloat(), it.height.toFloat()) }
            .pointerInput(state) {
                val touch = 22.dp.toPx()
                awaitEachGesture {
                    val first = awaitFirstDown(requireUnconsumed = false)
                    val slop = viewConfiguration.touchSlop
                    val editing = state.down(first.position, touch)
                    var transforming = false
                    var moved = false
                    while (true) {
                        val ev = awaitPointerEvent()
                        val pressed = ev.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size >= 2 && !transforming) {
                            transforming = true
                            if (editing) state.cancel()
                        }
                        val pos = pressed[0].position
                        if (!moved && (pos - first.position).getDistance() > slop) moved = true
                        when {
                            transforming -> state.transform(ev.calculateCentroid(), ev.calculatePan(), ev.calculateZoom())
                            editing -> state.move(pos, touch)
                            moved -> state.transform(pos, ev.calculatePan(), 1f)
                        }
                        ev.changes.forEach { it.consume() }
                    }
                    if (!transforming) {
                        if (editing) state.up(moved)
                        else if (!moved && state.tool == Tool.Text) state.tapText(first.position)
                    }
                }
            },
    ) {
        val s = state.scale
        val o = state.origin
        val w = doc.bitmap.width.toFloat()
        val h = doc.bitmap.height.toFloat()
        withTransform({
            translate(o.x, o.y)
            scale(s, s, pivot = Offset.Zero)
        }) {
            drawImage(
                image,
                dstSize = IntSize(doc.bitmap.width, doc.bitmap.height),
                filterQuality = if (s >= 3f) FilterQuality.None else FilterQuality.Medium,
            )
            clipRect(0f, 0f, w, h) {
                drawIntoCanvas { c ->
                    val nc = c.nativeCanvas
                    doc.marks.forEach { Render.draw(nc, it) }
                    state.live?.let { Render.draw(nc, it) }
                }
            }
        }

        state.redactPreview?.let { r ->
            val a = state.toScreen(Offset(minOf(r.left, r.right), minOf(r.top, r.bottom)))
            val b = state.toScreen(Offset(maxOf(r.left, r.right), maxOf(r.top, r.bottom)))
            drawRect(Color.Black.copy(alpha = 0.6f), a, Size(b.x - a.x, b.y - a.y))
            drawRect(Color.White, a, Size(b.x - a.x, b.y - a.y), style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))))
        }
        state.eraserAt?.let {
            drawCircle(Color.White, 22.dp.toPx(), state.toScreen(it), style = Stroke(3.dp.toPx()))
            drawCircle(Color.Black, 22.dp.toPx(), state.toScreen(it), style = Stroke(1.dp.toPx()))
        }
        state.crop?.let { drawCropOverlay(state.toScreen(it.topLeft), state.toScreen(it.bottomRight)) }
    }
}

private fun DrawScope.drawCropOverlay(tl: Offset, br: Offset) {
    val dim = Color.Black.copy(alpha = 0.55f)
    drawRect(dim, Offset.Zero, Size(size.width, tl.y))
    drawRect(dim, Offset(0f, br.y), Size(size.width, size.height - br.y))
    drawRect(dim, Offset(0f, tl.y), Size(tl.x, br.y - tl.y))
    drawRect(dim, Offset(br.x, tl.y), Size(size.width - br.x, br.y - tl.y))
    val w = br.x - tl.x
    val h = br.y - tl.y
    val thin = Color.White.copy(alpha = 0.5f)
    for (i in 1..2) {
        drawLine(thin, Offset(tl.x + w * i / 3f, tl.y), Offset(tl.x + w * i / 3f, br.y), 1.dp.toPx())
        drawLine(thin, Offset(tl.x, tl.y + h * i / 3f), Offset(br.x, tl.y + h * i / 3f), 1.dp.toPx())
    }
    drawRect(Color.White, tl, Size(w, h), style = Stroke(1.5.dp.toPx()))
    val len = minOf(20.dp.toPx(), w / 2f, h / 2f)
    val sw = 4.dp.toPx()
    for ((x, dx) in listOf(tl.x to 1f, br.x to -1f)) for ((y, dy) in listOf(tl.y to 1f, br.y to -1f)) {
        // Dark edge first so the handles stay visible on white screenshots.
        for ((c, wdt) in listOf(Color.Black.copy(alpha = 0.6f) to sw + 2.dp.toPx(), Color.White to sw)) {
            drawLine(c, Offset(x, y), Offset(x + dx * len, y), wdt, StrokeCap.Square)
            drawLine(c, Offset(x, y), Offset(x, y + dy * len), wdt, StrokeCap.Square)
        }
    }
}

@Composable
private fun ToolRow(state: EditorState) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)) {
        Tool.entries.forEach { t ->
            val selected = state.tool == t
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                    .clickable { state.selectTool(t) }
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    t.icon(), null, Modifier.size(22.dp),
                    tint = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(t.label, fontSize = 11.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun Options(state: EditorState) {
    Column(Modifier.fillMaxWidth().heightIn(min = 104.dp).padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.Center) {
        when (state.tool) {
            Tool.Crop -> {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.cropRatios.forEach { r ->
                        FilterChip(selected = state.cropRatio == r.value, onClick = { state.setRatio(r.value) }, label = { Text(r.label) })
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { state.selectTool(Tool.Pen) }) { Text("Cancel") }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = state::applyCrop) { Text("Crop") }
                }
            }
            Tool.Eraser -> Hint("Drag over a drawing, arrow, box or text to remove it. Two fingers to zoom.")
            Tool.Redact -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = state.redactStyle == RedactStyle.Box, onClick = { state.redactStyle = RedactStyle.Box }, label = { Text("Black box") })
                    FilterChip(selected = state.redactStyle == RedactStyle.Pixelate, onClick = { state.redactStyle = RedactStyle.Pixelate }, label = { Text("Pixelate") })
                }
                Hint("Drag over anything private. The pixels underneath are replaced for good in what you save or share. Black box is the safest.")
            }
            else -> {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Swatches.forEach { c ->
                        val selected = state.color == c
                        Box(
                            Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(Color(c))
                                .border(
                                    if (selected) 3.dp else 1.dp,
                                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                    CircleShape,
                                )
                                .clickable { state.setColor(c) },
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                        val d = (4f + state.size * 0.75f).dp
                        Box(Modifier.size(d).clip(CircleShape).background(Color(state.color)).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape))
                    }
                    Slider(value = state.size, onValueChange = { state.size = it }, valueRange = 1f..40f, modifier = Modifier.weight(1f))
                }
                if (state.tool == Tool.Text) Hint("Tap to add text. Tap text to change it, drag it to move it.")
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
}

@Composable
private fun TextDialog(state: EditorState, editing: TextMark?) {
    var text by remember(editing) { mutableStateOf(editing?.text ?: "") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = state::cancelText,
        title = { Text(if (editing != null) "Edit text" else "Add text") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                minLines = 1,
                maxLines = 6,
            )
        },
        confirmButton = { TextButton(onClick = { state.finishText(text) }) { Text("Done") } },
        dismissButton = {
            Row {
                if (editing != null) TextButton(onClick = { state.finishText("") }) { Text("Delete") }
                TextButton(onClick = state::cancelText) { Text("Cancel") }
            }
        },
    )
}

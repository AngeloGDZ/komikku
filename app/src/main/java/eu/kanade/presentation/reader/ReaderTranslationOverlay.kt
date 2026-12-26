package eu.kanade.presentation.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.ui.reader.translation.DrawnLabel
import eu.kanade.tachiyomi.ui.reader.translation.PageLabel
import eu.kanade.tachiyomi.ui.reader.translation.PageTranslator
import eu.kanade.tachiyomi.ui.reader.translation.ReaderTranslationController
import eu.kanade.tachiyomi.ui.reader.translation.ReaderTranslationState
import eu.kanade.tachiyomi.ui.reader.translation.TextBox
import eu.kanade.tachiyomi.ui.reader.translation.TranslationEngine
import eu.kanade.tachiyomi.ui.reader.translation.TranslationLayout
import eu.kanade.tachiyomi.ui.reader.translation.TranslationNotice
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Slider
import tachiyomi.presentation.core.i18n.stringResource
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Shows the translations beside their bubbles while the reader is used as always, and a button for its options. It must
 * not take any touch outside of the button and the panel, so taps on labels go through the [controller].
 */
@Composable
fun ReaderTranslationOverlay(
    controller: ReaderTranslationController,
    state: ReaderTranslationState,
    sourceLanguage: String?,
    targetLanguage: String,
    isSourceAutomatic: Boolean,
    showPanel: Boolean,
    opacity: Int,
    onChangeOpacity: (Int) -> Unit,
    onSelectSource: (String) -> Unit,
    onSelectTarget: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = controller::dismiss)
    var isOpen by remember { mutableStateOf(false) }
    val notice = controller.notice
    var seenNotice by remember { mutableStateOf<TranslationNotice?>(null) }
    // Must stay invisible until the page has been captured
    if (state == ReaderTranslationState.Capturing) return

    Box(modifier = modifier.fillMaxSize()) {
        TranslationLabels(controller = controller, opacity = opacity / 100f)
        if (!showPanel) return@Box

        val needsAttention = state is ReaderTranslationState.Message || state == ReaderTranslationState.ModelsNeeded ||
            controller.selected != null || (notice != null && notice != seenNotice)
        DisposableEffect(Unit) {
            onDispose { controller.panel = null }
        }
        val measured = Modifier.onGloballyPositioned {
            val bounds = it.boundsInRoot()
            controller.panel =
                TextBox(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt())
        }
        if (!isOpen && !needsAttention) {
            Surface(
                onClick = { isOpen = true },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .safeDrawingPadding()
                    .padding(8.dp)
                    .size(40.dp)
                    .then(measured),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.8f),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    val (done, total) = controller.progress
                    if (state == ReaderTranslationState.Idle) {
                        Icon(
                            imageVector = Icons.Outlined.Translate,
                            contentDescription = stringResource(KMR.strings.reader_translate),
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        CircularProgressIndicator(modifier = Modifier.size(38.dp), strokeWidth = 2.dp)
                        if (total > 0) {
                            Text(text = "$done/$total", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                }
            }
            return@Box
        }

        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .safeDrawingPadding()
                .padding(8.dp)
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .then(measured),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 3.dp,
            shadowElevation = 3.dp,
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                StatusContent(
                    state = state,
                    notice = notice,
                    engine = controller.engine,
                    selected = controller.selected,
                    onDownload = { controller.retry(allowDownload = true) },
                    onRetry = { controller.retry() },
                )
                val (done, total) = controller.progress
                if (total > 0) {
                    Text(
                        text = stringResource(KMR.strings.reader_translate_progress, done, total),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(KMR.strings.reader_translate_opacity),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Slider(
                        value = opacity,
                        onValueChange = onChangeOpacity,
                        valueRange = MIN_OPACITY..100,
                        steps = 0,
                        modifier = Modifier.weight(1f),
                    )
                    Text(text = "$opacity%", style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LanguageMenu(
                        selected = sourceLanguage,
                        languages = PageTranslator.sourceLanguages,
                        showAutomatic = true,
                        isAutomatic = isSourceAutomatic,
                        onSelect = onSelectSource,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    LanguageMenu(
                        selected = targetLanguage,
                        languages = PageTranslator.targetLanguages,
                        showAutomatic = false,
                        isAutomatic = false,
                        onSelect = onSelectTarget,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            isOpen = false
                            seenNotice = notice
                            controller.closePanel()
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ExpandMore,
                            contentDescription = stringResource(KMR.strings.reader_translate_hide_panel),
                        )
                    }
                    IconButton(onClick = controller::dismiss) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(KMR.strings.reader_translate_stop),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusContent(
    state: ReaderTranslationState,
    notice: TranslationNotice?,
    engine: TranslationEngine?,
    selected: PageLabel?,
    onDownload: () -> Unit,
    onRetry: () -> Unit,
) {
    val textModifier = Modifier.padding(top = 8.dp)
    when (state) {
        ReaderTranslationState.Working,
        ReaderTranslationState.Translating,
        ReaderTranslationState.Waiting,
        ReaderTranslationState.Downloading,
        -> Row(
            modifier = textModifier,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(
                text = stringResource(
                    when (state) {
                        ReaderTranslationState.Downloading -> KMR.strings.reader_translate_downloading
                        ReaderTranslationState.Translating -> KMR.strings.reader_translate_translating
                        ReaderTranslationState.Waiting -> KMR.strings.reader_translate_waiting
                        else -> KMR.strings.reader_translate_working
                    },
                ),
            )
        }
        ReaderTranslationState.ModelsNeeded -> Column(
            modifier = textModifier,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            notice?.let { Notice(it, onRetry) }
            Text(text = stringResource(KMR.strings.reader_translate_models_needed))
            Button(onClick = onDownload) {
                Text(text = stringResource(MR.strings.action_download))
            }
        }
        is ReaderTranslationState.Message -> Column(modifier = textModifier) {
            Text(text = stringResource(state.text))
            state.detail?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 4,
                )
            }
        }
        ReaderTranslationState.Idle -> if (selected != null) {
            Column(modifier = textModifier) {
                Text(
                    text = selected.original,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(text = selected.translated, style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            Column(modifier = textModifier) {
                notice?.let { Notice(it, onRetry) }
                engine?.let {
                    Text(
                        text = stringResource(KMR.strings.reader_translate_by, stringResource(it.titleRes)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        ReaderTranslationState.Capturing -> Unit
    }
}

@Composable
private fun Notice(notice: TranslationNotice, onRetry: () -> Unit) {
    Text(
        text = stringResource(notice.text, stringResource(notice.engine.titleRes)),
        style = MaterialTheme.typography.bodyMedium,
    )
    notice.detail?.let {
        Text(
            text = it,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
        )
    }
    TextButton(onClick = onRetry) {
        Text(text = stringResource(MR.strings.action_retry))
    }
}

@Composable
private fun LanguageMenu(
    selected: String?,
    languages: List<String>,
    showAutomatic: Boolean,
    isAutomatic: Boolean,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val automatic = stringResource(KMR.strings.reader_translate_automatic)
    val names = remember(languages) {
        languages.map { it to displayName(it) }.sortedBy { it.second.lowercase() }
    }
    Box(modifier = modifier) {
        TextButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = when {
                    selected == null -> stringResource(KMR.strings.reader_translate_language)
                    isAutomatic -> "${displayName(selected)} ($automatic)"
                    else -> displayName(selected)
                },
                maxLines = 2,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (showAutomatic) {
                DropdownMenuItem(
                    text = { Text(text = automatic) },
                    onClick = {
                        expanded = false
                        onSelect("")
                    },
                )
            }
            names.forEach { (code, name) ->
                DropdownMenuItem(
                    text = { Text(text = name) },
                    onClick = {
                        expanded = false
                        onSelect(code)
                    },
                )
            }
        }
    }
}

private fun displayName(language: String): String =
    Locale.forLanguageTag(language).displayLanguage.replaceFirstChar { it.titlecase() }

/** Below this the text can't be read over the art. */
private const val MIN_OPACITY = 20

/** A label with its place for where its page was at [page]. */
private class PlacedLabel(
    val label: PageLabel,
    val pageKey: Any,
    val page: TextBox,
    val box: TextBox,
    val text: TextLayoutResult,
)

@Composable
private fun TranslationLabels(controller: ReaderTranslationController, opacity: Float) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer(cacheSize = 0)
        val textColor = MaterialTheme.colorScheme.onSurface
        val labelColor = MaterialTheme.colorScheme.surface
        val lineColor = MaterialTheme.colorScheme.primary
        val style = MaterialTheme.typography.bodySmall.copy(color = textColor)
        val padding = with(density) { 6.dp.roundToPx() }

        // The places are only chosen when the pages stop, so that the labels don't jump around while they move
        val settled = controller.settledFrames
        val visible = settled.flatMap { frame -> controller.labelsOf(frame).map { frame to it } }
        val placed = remember(visible, width, height, style, density) {
            val screen = TextBox(0, 0, width, height)
            val minimum = with(density) { 130.dp.roundToPx() }
            val maximum = (width * 0.45f).toInt()
            val shown = visible.map { (frame, label) -> Triple(frame, label, label.source.on(frame.box)) }
                .filter { (_, _, source) -> source.overlapArea(screen) > 0 }
            val texts = shown.map { (_, label, source) ->
                val limit = source.width.coerceAtLeast(minimum).coerceAtMost(maximum)
                measurer.measure(
                    text = label.translated,
                    style = style,
                    constraints = Constraints(maxWidth = (limit - padding * 2).coerceAtLeast(1)),
                )
            }
            val boxes = TranslationLayout.place(
                sources = shown.map { it.third },
                sizes = texts.map { it.size.width + padding * 2 to it.size.height + padding * 2 },
                width = width,
                height = height,
                gap = padding,
            )
            shown.mapIndexed { index, (frame, label, _) ->
                PlacedLabel(label, frame.key, frame.box, boxes[index], texts[index])
            }
        }
        val description = remember(placed) { placed.joinToString("\n") { it.label.translated } }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .semantics { contentDescription = description },
        ) {
            val stroke = 1.5.dp.toPx()
            val corner = CornerRadius(6.dp.toPx())
            val pages = controller.frames.associate { it.key to it.box }
            val dragged = controller.dragged
            val drawn = placed.mapNotNull { item ->
                val page = pages[item.pageKey] ?: return@mapNotNull null
                val source = item.label.source.on(page)
                val moved = item.label.movedTo
                val box = if (moved != null) {
                    val center = Offset(page.left + moved.first * page.width, page.top + moved.second * page.height)
                    item.box.movedBy(center - item.box.center)
                } else {
                    item.box.movedBy(source.center - item.label.source.on(item.page).center)
                }
                val isDragged = dragged?.pageKey == item.pageKey && dragged.label == item.label
                val shown = if (isDragged) box.movedBy(Offset(dragged.x.toFloat(), dragged.y.toFloat())) else box
                Triple(item, source, shown)
            }
            controller.drawnLabels = drawn.map { (item, _, box) -> DrawnLabel(box, item.pageKey, item.label) }
            controller.lastDrawnDrag = dragged?.let { it.x to it.y } ?: (0 to 0)

            // Every line goes first so that none crosses over a label
            drawn.forEach { (_, source, box) ->
                drawRoundRect(lineColor, source.topLeft, source.size, corner, Stroke(stroke), alpha = opacity)
                drawLine(lineColor, source.center, box.center, stroke, alpha = opacity * 0.5f)
            }
            drawn.forEach { (item, _, box) ->
                drawRoundRect(labelColor, box.topLeft, box.size, corner, alpha = opacity)
                drawRoundRect(lineColor, box.topLeft, box.size, corner, Stroke(stroke), alpha = opacity)
                drawText(item.text, topLeft = box.topLeft + Offset(padding.toFloat(), padding.toFloat()))
            }
        }
    }
}

private fun TextBox.movedBy(offset: Offset): TextBox {
    val x = offset.x.roundToInt()
    val y = offset.y.roundToInt()
    return TextBox(left + x, top + y, right + x, bottom + y)
}

private val TextBox.topLeft get() = Offset(left.toFloat(), top.toFloat())
private val TextBox.size get() = Size(width.toFloat(), height.toFloat())
private val TextBox.center get() = Offset((left + right) / 2f, (top + bottom) / 2f)

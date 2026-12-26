package eu.kanade.presentation.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.outlined.AutoAwesome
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import eu.kanade.tachiyomi.ui.reader.translation.BubbleSpace
import eu.kanade.tachiyomi.ui.reader.translation.DrawnLabel
import eu.kanade.tachiyomi.ui.reader.translation.PageBox
import eu.kanade.tachiyomi.ui.reader.translation.PageLabel
import eu.kanade.tachiyomi.ui.reader.translation.PageTranslator
import eu.kanade.tachiyomi.ui.reader.translation.ReaderTranslationController
import eu.kanade.tachiyomi.ui.reader.translation.ReaderTranslationState
import eu.kanade.tachiyomi.ui.reader.translation.ShapedText
import eu.kanade.tachiyomi.ui.reader.translation.TextBox
import eu.kanade.tachiyomi.ui.reader.translation.TranslationBackground
import eu.kanade.tachiyomi.ui.reader.translation.TranslationEngine
import eu.kanade.tachiyomi.ui.reader.translation.TranslationNotice
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Slider
import tachiyomi.presentation.core.i18n.stringResource
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.DurationUnit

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
    background: TranslationBackground,
    onChangeBackground: (TranslationBackground) -> Unit,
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
        TranslationLabels(controller = controller, opacity = opacity / 100f, background = background)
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
                controller.timing?.let {
                    Text(
                        text = stringResource(
                            KMR.strings.reader_translate_timing,
                            seconds(it.reading),
                            seconds(it.translating),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                    TranslationBackground.entries.forEach {
                        BackgroundButton(
                            background = it,
                            isSelected = it == background,
                            onClick = { onChangeBackground(it) },
                        )
                    }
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
private fun BackgroundButton(background: TranslationBackground, isSelected: Boolean, onClick: () -> Unit) {
    val name = stringResource(background.titleRes)
    Surface(
        selected = isSelected,
        onClick = onClick,
        modifier = Modifier
            .size(28.dp)
            .semantics { contentDescription = name },
        shape = CircleShape,
        color = when (background) {
            TranslationBackground.PAGE -> MaterialTheme.colorScheme.surfaceVariant
            TranslationBackground.WHITE -> Color.White
            TranslationBackground.BLACK -> Color.Black
        },
        border = BorderStroke(
            width = if (isSelected) 3.dp else 1.dp,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        ),
    ) {
        if (background == TranslationBackground.PAGE) {
            Icon(imageVector = Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.padding(6.dp))
        }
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

private fun seconds(duration: Duration): String =
    String.format(Locale.getDefault(), "%.1f", duration.toDouble(DurationUnit.SECONDS))

private fun displayName(language: String): String =
    Locale.forLanguageTag(language).displayLanguage.replaceFirstChar { it.titlecase() }

/** Below this the text can't be read over the art. */
private const val MIN_OPACITY = 20

/** A piece of the text of a label, with its [center] from the one of the label's source. */
private class FittedText(val layout: TextLayoutResult, val center: Offset)

/**
 * A label for one width of its page.
 *
 * @param box where it is from the center of its source
 * @param size of the text, in pixels
 * @param isInBubble whether what is around it is as plain as a label, so only the original text has to be covered
 */
private class FittedLabel(val box: TextBox, val texts: List<FittedText>, val size: Float, val isInBubble: Boolean)

/** A label with its [box], and the [center] that its texts refer to, for where its page was at [page]. */
private class PlacedLabel(
    val label: PageLabel,
    val pageKey: Any,
    val page: TextBox,
    val box: TextBox,
    val center: Offset,
    val fit: FittedLabel,
)

/** Writes the text in all of the free [space] of the bubble, or returns null if it would be too small to read. */
private fun TextMeasurer.fitInBubble(
    text: String,
    source: TextBox,
    space: BubbleSpace,
    style: TextStyle,
    density: Density,
): FittedLabel? = with(density) {
    fun measure(text: String, size: Float) = measure(
        text = text,
        style = style.copy(fontSize = size.toSp()),
        softWrap = false,
        maxLines = 1,
    )

    fun widthOf(text: String) = measure(text, MEASURED_TEXT).size.width / MEASURED_TEXT * WIDTH_MARGIN

    val smallest = READABLE_TEXT.sp.toPx().roundToInt()
    val shaped = ShapedText.fit(
        text = text,
        space = space,
        source = source,
        sizes = smallest..biggestText(space, density).roundToInt().coerceAtLeast(smallest),
        spaceWidth = widthOf("a a") - widthOf("aa"),
        widthOf = ::widthOf,
    ) ?: return null
    val texts = shaped.lines.map { line ->
        FittedText(
            layout = measure(line.text, shaped.size),
            center = Offset(line.centerX, line.top + shaped.lineHeight / 2) - source.center,
        )
    }
    val padding = 3.dp.roundToPx()
    val halfWidth = maxOf(source.width / 2f, texts.maxOf { it.layout.size.width } / 2f).roundToInt() + padding
    val halfHeight = maxOf(source.height / 2f, texts.size * shaped.lineHeight / 2f).roundToInt() + padding
    FittedLabel(TextBox(-halfWidth, -halfHeight, halfWidth, halfHeight), texts, shaped.size, isInBubble = true)
}

/** The original one is a good measure, as capitals fill its lines. Otherwise short texts would become huge. */
private fun biggestText(space: BubbleSpace?, density: Density): Float = with(density) {
    val original = space?.lineHeight ?: 0
    if (original > 0) original * MAX_ENLARGEMENT else MAX_TEXT.sp.toPx()
}

private fun TextMeasurer.fit(text: String, source: TextBox, space: BubbleSpace?, style: TextStyle, density: Density): FittedLabel {
    val over = fitOver(text, source, space, style, density)
    val inBubble = space?.let { fitInBubble(text, source, it, style, density) } ?: return over
    val isOverBigger = over.box.height <= source.height * 1.1f && over.size > inBubble.size * 1.05f
    return if (isOverBigger) over else inBubble
}

/**
 * Finds the biggest text that fits over the [source], and makes the label bigger than it only when the text would be too
 * small to read.
 */
private fun TextMeasurer.fitOver(
    text: String,
    source: TextBox,
    space: BubbleSpace?,
    style: TextStyle,
    density: Density,
): FittedLabel {
    val padding = with(density) { 3.dp.roundToPx() }

    fun measure(size: Int, width: Int) = measure(
        text = text,
        style = style.copy(fontSize = size.sp),
        constraints = Constraints.fixedWidth(width.coerceAtLeast(1)),
    )

    fun TextLayoutResult.fits(width: Int, height: Int) =
        // Words aren't broken unless there is no other way
        size.height <= height && multiParagraph.minIntrinsicWidth <= width

    fun label(width: Int, height: Int, text: TextLayoutResult, size: Int) = FittedLabel(
        box = TextBox(-width / 2, -height / 2, width - width / 2, height - height / 2),
        texts = listOf(FittedText(text, Offset.Zero)),
        size = with(density) { size.sp.toPx() },
        isInBubble = false,
    )

    val biggest = with(density) { biggestText(space, density).toSp().value.toInt() }.coerceIn(READABLE_TEXT, MAX_TEXT)
    val minimumWidth = with(density) { MIN_LABEL_WIDTH.roundToPx() }
    val covering = maxOf(source.width + padding * 2, minimumWidth)
    for (growth in LABEL_GROWTH) {
        val width = (covering * growth).roundToInt()
        val height = ((source.height + padding * 2) * growth).roundToInt()
        var best = measure(READABLE_TEXT, width - padding * 2)
        if (!best.fits(width - padding * 2, height - padding * 2)) continue
        var low = READABLE_TEXT
        var high = biggest
        while (low < high) {
            val middle = (low + high + 1) / 2
            val candidate = measure(middle, width - padding * 2)
            if (candidate.fits(width - padding * 2, height - padding * 2)) {
                low = middle
                best = candidate
            } else {
                high = middle - 1
            }
        }
        return label(width, height, best, low)
    }
    val width = (covering * LABEL_GROWTH.last()).roundToInt()
    val smallest = measure(MIN_TEXT, width - padding * 2)
    return label(width, maxOf(source.height, smallest.size.height) + padding * 2, smallest, MIN_TEXT)
}

@Composable
private fun TranslationLabels(
    controller: ReaderTranslationController,
    opacity: Float,
    background: TranslationBackground,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val screen = TextBox(0, 0, constraints.maxWidth, constraints.maxHeight)
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer(cacheSize = 0)
        val lineColor = MaterialTheme.colorScheme.primary
        val style = MaterialTheme.typography.bodySmall.copy(
            lineHeight = 1.15.em,
            letterSpacing = 0.sp,
            textAlign = TextAlign.Center,
        )

        // Pages stop many times at the same size
        val fitted = remember(style, density) { mutableMapOf<Any, FittedLabel>() }
        val settled = controller.settledFrames
        val visible = settled.flatMap { frame -> controller.labelsOf(frame).map { frame to it } }
        val placed = remember(visible, screen, fitted) {
            if (fitted.size > MAX_FITTED) fitted.clear()
            visible.mapNotNull { (frame, label) ->
                val page = frame.box
                val source = label.source.on(page)
                if (source.overlapArea(screen) == 0L && label.movedTo == null) return@mapNotNull null
                val fit = fitted.getOrPut(Triple(label.translated, label.source, page.width)) {
                    measurer.fit(label.translated, source, label.space?.on(page), style, density)
                }
                val moved = label.movedTo
                val center = if (moved != null) {
                    Offset(page.left + moved.first * page.width, page.top + moved.second * page.height)
                } else {
                    source.center
                }
                val box = fit.box
                var left = (center.x + box.left).roundToInt()
                var top = (center.y + box.top).roundToInt()
                if (moved == null && !fit.isInBubble) {
                    // What it grows must not go out of the page
                    left = left.coerceIn(page.left, maxOf(page.left, page.right - box.width))
                    top = top.coerceIn(page.top, maxOf(page.top, page.bottom - box.height))
                }
                PlacedLabel(
                    label = label,
                    pageKey = frame.key,
                    page = page,
                    box = TextBox(left, top, left + box.width, top + box.height),
                    center = Offset((left - box.left).toFloat(), (top - box.top).toFloat()),
                    fit = fit,
                )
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
                val isDragged = dragged?.pageKey == item.pageKey && dragged.label == item.label
                val offset = if (isDragged) dragged.x to dragged.y else 0 to 0
                // It moves and grows with the page until it stops and the text is fitted again
                val box = PageBox.of(item.box, item.page).on(page)
                    .let { TextBox(it.left + offset.first, it.top + offset.second, it.right + offset.first, it.bottom + offset.second) }
                Triple(item, box, isDragged)
            }
            controller.drawnLabels = drawn.map { (item, box, _) -> DrawnLabel(box, item.pageKey, item.label) }
            controller.lastDrawnDrag = dragged?.let { it.x to it.y } ?: (0 to 0)

            // The ones that aren't over their text need to tell which one it is
            drawn.filter { (item, _, isDragged) -> isDragged || item.label.movedTo != null }.forEach { (item, box, _) ->
                val source = item.label.source.on(pages.getValue(item.pageKey))
                drawRoundRect(lineColor, source.topLeft, source.size, corner, Stroke(stroke), alpha = opacity)
                drawLine(lineColor, source.center, box.center, stroke, alpha = opacity * 0.5f)
            }
            // All of the backgrounds go first, to not cover the text of another label
            val (above, still) = drawn.partition { (item, _, isDragged) -> isDragged || item.label.movedTo != null }
            still.forEach { (item, box, _) ->
                val area = if (background == TranslationBackground.PAGE && item.fit.isInBubble) {
                    item.label.source.on(pages.getValue(item.pageKey)).grown(2.dp.roundToPx())
                } else {
                    box
                }
                drawRoundRect(background.colorFor(item.label), area.topLeft, area.size, corner, alpha = opacity)
            }
            still.forEach { (item, box, _) -> drawLabelText(item, box, background) }
            above.forEach { (item, box, isDragged) ->
                drawRoundRect(background.colorFor(item.label), box.topLeft, box.size, corner, alpha = opacity)
                if (isDragged) drawRoundRect(lineColor, box.topLeft, box.size, corner, Stroke(stroke))
                drawLabelText(item, box, background)
            }
        }
    }
}

private fun TranslationBackground.colorFor(label: PageLabel): Color = when (this) {
    TranslationBackground.PAGE -> label.space?.let { Color(it.color) } ?: Color.White
    TranslationBackground.WHITE -> Color.White
    TranslationBackground.BLACK -> Color.Black
}

/** Draws the text of the label that is now at [box], which may have another size than when it was fitted. */
private fun DrawScope.drawLabelText(item: PlacedLabel, box: TextBox, background: TranslationBackground) {
    val color = if (background.colorFor(item.label).luminance() > MIN_LIGHT) Color.Black else Color.White
    val scale = box.width.toFloat() / item.box.width
    withTransform({
        translate(box.left.toFloat(), box.top.toFloat())
        scale(scale, scale, pivot = Offset.Zero)
    }) {
        item.fit.texts.forEach { text ->
            val center = item.center + text.center - item.box.topLeft
            val size = text.layout.size
            drawText(text.layout, color = color, topLeft = Offset(center.x - size.width / 2f, center.y - size.height / 2f))
        }
    }
}

/** How light a background is when black and white can be read the same over it. */
private const val MIN_LIGHT = 0.18f

/** Enough to not depend on how the widths are rounded. */
private const val MEASURED_TEXT = 100f
private const val WIDTH_MARGIN = 1.03f
private const val MAX_ENLARGEMENT = 1.3f
private const val MAX_TEXT = 22
private const val READABLE_TEXT = 10
private const val MIN_TEXT = 9
private const val MAX_FITTED = 400
private val MIN_LABEL_WIDTH = 44.dp
private val LABEL_GROWTH = listOf(1f, 1.2f, 1.45f, 1.7f)

private val TextBox.topLeft get() = Offset(left.toFloat(), top.toFloat())
private val TextBox.size get() = Size(width.toFloat(), height.toFloat())
private val TextBox.center get() = Offset((left + right) / 2f, (top + bottom) / 2f)

private fun TextBox.grown(by: Int) = TextBox(left - by, top - by, right + by, bottom + by)

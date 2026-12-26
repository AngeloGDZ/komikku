package eu.kanade.presentation.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Close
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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.ui.reader.translation.PageTranslator
import eu.kanade.tachiyomi.ui.reader.translation.ReaderTranslationState
import eu.kanade.tachiyomi.ui.reader.translation.TextBox
import eu.kanade.tachiyomi.ui.reader.translation.TranslatedRegion
import eu.kanade.tachiyomi.ui.reader.translation.TranslationLayout
import eu.kanade.tachiyomi.ui.reader.translation.TranslationNotice
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import java.util.Locale

/** Shows the translations beside their bubbles. A tap on one shows its original text, a tap elsewhere closes it all. */
@Composable
fun ReaderTranslationOverlay(
    state: ReaderTranslationState,
    sourceLanguage: String?,
    targetLanguage: String,
    isSourceAutomatic: Boolean,
    onSelectSource: (String) -> Unit,
    onSelectTarget: (String) -> Unit,
    onDownload: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onDismiss)
    // Must stay invisible until the page has been captured
    if (state == ReaderTranslationState.Capturing) return

    var selected by remember(state) { mutableStateOf<TranslatedRegion?>(null) }

    Box(modifier = modifier.fillMaxSize()) {
        if (state is ReaderTranslationState.Translated) {
            TranslationLabels(
                state = state,
                onSelect = { selected = it },
                onDismiss = onDismiss,
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(onDismiss) { detectTapGestures { onDismiss() } },
            )
        }

        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .safeDrawingPadding()
                .padding(8.dp)
                .widthIn(max = 480.dp)
                .fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 3.dp,
            shadowElevation = 3.dp,
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                StatusContent(state = state, selected = selected, onDownload = onDownload, onRetry = onRetry)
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
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(MR.strings.action_close),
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
    selected: TranslatedRegion?,
    onDownload: () -> Unit,
    onRetry: () -> Unit,
) {
    val textModifier = Modifier.padding(top = 8.dp)
    when (state) {
        ReaderTranslationState.Working,
        ReaderTranslationState.Translating,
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
                        else -> KMR.strings.reader_translate_working
                    },
                ),
            )
        }
        is ReaderTranslationState.ModelsNeeded -> Column(
            modifier = textModifier,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            state.notice?.let { Notice(it, onRetry) }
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
        is ReaderTranslationState.Translated -> if (selected != null) {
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
                state.notice?.let { Notice(it, onRetry) }
                Text(
                    text = stringResource(KMR.strings.reader_translate_by, stringResource(state.engine.titleRes)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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

@Composable
private fun TranslationLabels(
    state: ReaderTranslationState.Translated,
    onSelect: (TranslatedRegion) -> Unit,
    onDismiss: () -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        // The capture no longer matches the page once the window has another size
        val matches = width == state.width && height == state.height
        LaunchedEffect(matches) {
            if (!matches) onDismiss()
        }
        if (!matches) return@BoxWithConstraints

        val density = LocalDensity.current
        val measurer = rememberTextMeasurer(cacheSize = 0)
        val textColor = MaterialTheme.colorScheme.onSurface
        val labelColor = MaterialTheme.colorScheme.surface
        val lineColor = MaterialTheme.colorScheme.primary
        val style = MaterialTheme.typography.bodySmall.copy(color = textColor)
        val padding = with(density) { 6.dp.roundToPx() }

        val texts = remember(state, style, density) {
            val minimum = with(density) { 130.dp.roundToPx() }
            val maximum = (width * 0.45f).toInt()
            state.regions.map { region ->
                val limit = region.source.width.coerceAtLeast(minimum).coerceAtMost(maximum)
                measurer.measure(
                    text = region.translated,
                    style = style,
                    constraints = Constraints(maxWidth = (limit - padding * 2).coerceAtLeast(1)),
                )
            }
        }
        val labels = remember(texts) {
            TranslationLayout.place(
                sources = state.regions.map { it.source },
                sizes = texts.map { it.size.width + padding * 2 to it.size.height + padding * 2 },
                width = width,
                height = height,
                gap = padding,
            )
        }
        val description = remember(state) { state.regions.joinToString("\n") { it.translated } }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .semantics { contentDescription = description }
                .pointerInput(labels, onSelect, onDismiss) {
                    detectTapGestures { tap ->
                        val index = labels.indexOfLast { it.contains(tap) }
                        if (index >= 0) onSelect(state.regions[index]) else onDismiss()
                    }
                },
        ) {
            val stroke = 1.5.dp.toPx()
            val corner = CornerRadius(6.dp.toPx())
            // Every line goes first so that none crosses over a label
            state.regions.forEachIndexed { index, region ->
                drawRoundRect(lineColor, region.source.topLeft, region.source.size, corner, Stroke(stroke))
                drawLine(lineColor, region.source.center, labels[index].center, stroke, alpha = 0.5f)
            }
            labels.forEachIndexed { index, label ->
                drawRoundRect(labelColor, label.topLeft, label.size, corner)
                drawRoundRect(lineColor, label.topLeft, label.size, corner, Stroke(stroke))
                drawText(texts[index], topLeft = label.topLeft + Offset(padding.toFloat(), padding.toFloat()))
            }
        }
    }
}

private val TextBox.topLeft get() = Offset(left.toFloat(), top.toFloat())
private val TextBox.size get() = Size(width.toFloat(), height.toFloat())
private val TextBox.center get() = Offset((left + right) / 2f, (top + bottom) / 2f)

private fun TextBox.contains(offset: Offset) =
    offset.x >= left && offset.x <= right && offset.y >= top && offset.y <= bottom

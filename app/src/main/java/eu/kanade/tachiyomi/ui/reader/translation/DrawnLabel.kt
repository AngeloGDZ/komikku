package eu.kanade.tachiyomi.ui.reader.translation

/**
 * A label where it is on the screen, with the page it belongs to.
 *
 * @param source where the original text is
 * @param isShown false until the user touches the original text
 */
data class DrawnLabel(
    val box: TextBox,
    val source: TextBox,
    val pageKey: Any,
    val label: PageLabel,
    val isShown: Boolean,
)

/** The label to show or hide with a touch there. The [margin] makes short texts easier to touch. */
fun List<DrawnLabel>.touchedAt(x: Int, y: Int, margin: Int): DrawnLabel? =
    // The shown ones are over the rest, and the last is the one on top
    lastOrNull { it.isShown && it.box.squaredDistanceTo(x, y) == 0L }
        ?: filter { it.source.squaredDistanceTo(x, y) <= margin.toLong() * margin }
            .minByOrNull { it.source.squaredDistanceTo(x, y) }

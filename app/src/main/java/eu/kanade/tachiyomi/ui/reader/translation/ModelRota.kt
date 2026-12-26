package eu.kanade.tachiyomi.ui.reader.translation

import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.TimeSource

/** Which of the [models], from the most to the least wanted, can be asked now. Several pages may use it at once. */
class ModelRota(private val models: List<String>, private val time: TimeSource.WithComparableMarks = TimeSource.Monotonic) {

    private class Rest(val end: ComparableTimeMark, val isLimit: Boolean)

    private val rests = mutableMapOf<String, Rest>()

    /** @param isLimit whether it just had too many requests, so it will surely work after that */
    @Synchronized
    fun rest(model: String, duration: Duration, isLimit: Boolean) {
        rests[model] = Rest(time.markNow() + duration, isLimit)
    }

    /** The ones that aren't resting, or all if there are none. */
    @Synchronized
    fun ready(): List<String> = models.filterNot(::isResting).ifEmpty { models.sortedBy { rests.getValue(it).end } }

    /** How long until one can be asked, or null if there is no need to wait. */
    @Synchronized
    fun wait(): Duration? {
        if (!models.all(::isResting)) return null
        return rests.values.filter { it.isLimit }.minOfOrNull { it.end - time.markNow() }
    }

    private fun isResting(model: String) = rests[model]?.end?.hasNotPassedNow() == true
}

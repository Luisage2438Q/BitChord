package com.music.bitchord.playback.smart

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.concurrent.Volatile

/**
 * In-memory per-pair transition variant counter for Automix 2.5.
 *
 * Keeps BPM / Camelot key caches untouched while letting:
 * 1. An upgrade bump ([TRANSITION_REVISION]) reset all previously selected
 *    transitions so every pair is re-planned with the full Automix 2.5 toolset.
 * 2. The "Reiniciar mezcla" button in the Automix overview popup rotate the
 *    current pair onto a different transition style on demand.
 */
object MixVariantStore {
    /** Bumped whenever new Automix tools should force all transition choices to reset (keys stay intact). */
    const val TRANSITION_REVISION = 2

    @Volatile
    private var variants: Map<String, Int> = emptyMap()

    @Volatile
    private var activePairKey: String? = null

    private val _generation = MutableStateFlow(0)
    /** Incremented on every reset or manual re-roll so listeners immediately replan. */
    val generation: StateFlow<Int> = _generation.asStateFlow()

    private fun key(outId: String, inId: String): String = "$outId:$inId"

    /** Remembers which pair is currently previewed / upcoming for manual re-roll. */
    fun setActivePair(outId: String, inId: String) {
        activePairKey = key(outId, inId)
    }

    /** Current variant offset for ([outId], [inId]); 0 means default pick. */
    fun variantFor(outId: String, inId: String): Int =
        variants[key(outId, inId)] ?: 0

    /** Advances the variant for ([outId], [inId]) and returns the new value. */
    fun reroll(outId: String, inId: String): Int {
        val k = key(outId, inId)
        val next = (variants[k] ?: 0) + 1
        variants = variants + (k to next)
        _generation.value += 1
        return next
    }

    /** Advances the variant for the currently active/upcoming pair, if any. */
    fun rerollActivePair(): Int? {
        val k = activePairKey ?: return null
        val next = (variants[k] ?: 0) + 1
        variants = variants + (k to next)
        _generation.value += 1
        return next
    }

    /** Clears all transition overrides (never touches BPM / Camelot key caches). */
    fun resetAll() {
        variants = emptyMap()
        _generation.value += 1
    }
}

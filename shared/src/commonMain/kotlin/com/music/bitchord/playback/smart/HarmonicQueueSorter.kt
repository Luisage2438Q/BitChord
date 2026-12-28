/*
 * BitChord: harmonic and BPM-aware queue ordering for Automix.
 *
 * Reorders upcoming tracks using the same tempo-stretch and Camelot key rules
 * as [MixPlanner] so consecutive pairs qualify for beat-locked groove mixes
 * instead of falling back to short clash edits or plain crossfades.
 *
 * Copyright (C) 2026 BitChord Contributors
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation, either version 3 of the License, or (at your option)
 * any later version.
 */

package com.music.bitchord.playback.smart

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Result of sorting a list of upcoming tracks for Automix.
 *
 * [ordered] always contains the exact same elements as the input (no drops, no
 * duplicates): analysed tracks chained first, followed by unanalysed tracks in
 * their original relative order.
 */
data class HarmonicSortResult<T>(
    val ordered: List<T>,
    /** Number of tracks in the input that had a usable [TrackAnalysis]. */
    val analyzedCount: Int,
    /** Total tracks in the input. */
    val totalCount: Int,
    /** True when [ordered] differs from the input order. */
    val changed: Boolean,
)

/**
 * Orders upcoming tracks so adjacent pairs maximise Automix compatibility:
 *
 *  1. **Beat-lock compatibility** (including half/double-time folding, matching
 *     [MixPlanner.stretchAllowed]: -10% slow-down to +25% speed-up).
 *  2. **Camelot harmonic compatibility** (same key, ±1 step, relative major/minor,
 *     and avoiding key clashes that force [MixStrategy] into short `groove-clash` mixes).
 *  3. **Smooth energy continuity** between outgoing tail and incoming head.
 *
 * Pure and deterministic: no I/O, no audio, safe to call on any platform.
 */
object HarmonicQueueSorter {

    private const val KEY_CONFIDENT = 0.25
    private const val SOFT_BEAT_CONFIDENCE = 0.5
    private const val MAX_SLOW_DOWN = 0.10
    private const val MAX_SPEED_UP = 0.25

    /** Cap for trying every start node when there is no usable anchor. */
    private const val MAX_START_TRIALS = 24

    /** Cap for 2-opt local refinement so large queues stay sub-millisecond. */
    private const val MAX_TWO_OPT_ITEMS = 64

    /**
     * Compact label for UI badges, e.g. `"122 BPM · 8A"` when both tempo and a
     * confident Camelot key are available, or `"122 BPM"` when only tempo is known.
     */
    fun formatBadge(analysis: TrackAnalysis?): String? {
        if (analysis == null || !analysis.isUsable) return null
        val bpm = incomingBpm(analysis).takeIf { it > 0.0 }?.roundToInt() ?: return null
        val camelot = if (analysis.keyConfidence >= KEY_CONFIDENT) {
            MixPlanner.camelot(analysis.key)?.let { (num, minor) ->
                "$num${if (minor) "A" else "B"}"
            }
        } else {
            null
        }
        return if (camelot != null) "$bpm BPM · $camelot" else "$bpm BPM"
    }

    /**
     * Compatibility score for mixing from [from] into [to]. Higher is better.
     *
     * Asymmetric by design: [MixPlanner.stretchAllowed] allows speeding up the
     * incoming track by up to +25% but slowing it down by at most -10%.
     */
    fun transitionScore(from: TrackAnalysis, to: TrackAnalysis): Double {
        if (!from.isUsable || !to.isUsable) return 0.0

        var score = 0.0

        // 1. Tempo / beat-lock compatibility (0..100)
        val outBpm = outgoingBpm(from)
        val inBpm = incomingBpm(to)
        if (outBpm > 0.0 && inBpm > 0.0) {
            val raw = outBpm / inBpm
            val folded = foldRate(raw)
            val isHalfOrDouble = abs(folded - raw) > 1e-6
            val beatLocked = MixPlanner.stretchAllowed(folded)
            if (beatLocked) {
                val maxDelta = if (folded >= 1.0) MAX_SPEED_UP else MAX_SLOW_DOWN
                val closeness = (1.0 - (abs(folded - 1.0) / maxDelta).coerceIn(0.0, 1.0))
                score += 60.0 + 40.0 * closeness
                if (isHalfOrDouble) score -= 3.0
            } else {
                score += 20.0 / (1.0 + abs(folded - 1.0) * 4.0)
            }
        }

        // 2. Camelot harmonic key compatibility (-25..+35)
        val outKey = MixPlanner.camelot(from.key)
        val inKey = MixPlanner.camelot(to.key)
        if (outKey != null && inKey != null &&
            from.keyConfidence >= KEY_CONFIDENT && to.keyConfidence >= KEY_CONFIDENT
        ) {
            score += when (MixPlanner.camelotScore(outKey, inKey)) {
                3.0 -> 35.0
                2.5 -> 30.0
                1.0 -> 12.0
                else -> -25.0
            }
        }

        // 3. Energy continuity between outgoing tail and incoming head (0..15)
        val outEnergy = tailEnergy(from)
        val inEnergy = headEnergy(to)
        if (outEnergy != null && inEnergy != null) {
            val delta = abs(outEnergy - inEnergy).coerceIn(0.0, 1.0)
            score += 15.0 * (1.0 - delta)
        }

        // 4. Mild preference for keeping beat-confident tracks together rather than
        //    interleaving soft/rubato tracks in the middle of a groove run.
        val outSoft = from.tailBeats?.confidence?.let { it < SOFT_BEAT_CONFIDENCE } == true
        val inSoft = to.headBeats?.confidence?.let { it < SOFT_BEAT_CONFIDENCE } == true
        if (outSoft != inSoft) score -= 5.0

        return score
    }

    /**
     * Reorders [items] into an Automix-friendly sequence starting after [anchor].
     *
     * Analysed tracks are chained first; unanalysed tracks remain at the end in
     * their original relative order.
     */
    fun <T> sort(
        anchor: TrackAnalysis?,
        items: List<T>,
        analysisOf: (T) -> TrackAnalysis?,
    ): HarmonicSortResult<T> {
        if (items.size <= 1) {
            val analyzed = items.count { analysisOf(it)?.isUsable == true }
            return HarmonicSortResult(items, analyzed, items.size, changed = false)
        }

        val analyzedEntries = ArrayList<IndexedEntry<T>>(items.size)
        val unanalyzedItems = ArrayList<T>()

        items.forEachIndexed { index, item ->
            val analysis = analysisOf(item)?.takeIf { it.isUsable }
            if (analysis != null) {
                analyzedEntries.add(IndexedEntry(index, item, analysis))
            } else {
                unanalyzedItems.add(item)
            }
        }

        if (analyzedEntries.isEmpty()) {
            return HarmonicSortResult(items, 0, items.size, changed = false)
        }

        val usableAnchor = anchor?.takeIf { it.isUsable }

        // With only 1 analysed track and no usable anchor, reordering gains nothing.
        if (analyzedEntries.size == 1 && usableAnchor == null) {
            return HarmonicSortResult(items, 1, items.size, changed = false)
        }

        val n = analyzedEntries.size
        // Precompute pairwise scores for analysed items.
        val pairScore = Array(n) { i ->
            DoubleArray(n) { j ->
                if (i == j) Double.NEGATIVE_INFINITY
                else transitionScore(analyzedEntries[i].analysis, analyzedEntries[j].analysis)
            }
        }
        val anchorScore = if (usableAnchor != null) {
            DoubleArray(n) { i -> transitionScore(usableAnchor, analyzedEntries[i].analysis) }
        } else {
            null
        }

        val order = if (anchorScore != null) {
            greedyChain(n, pairScore, anchorScore, forcedStart = null)
        } else {
            val step = maxOf(1, n / MAX_START_TRIALS)
            var bestOrder = IntArray(n) { it }
            var bestTotal = Double.NEGATIVE_INFINITY
            var start = 0
            while (start < n) {
                val candidate = greedyChain(n, pairScore, anchorScore = null, forcedStart = start)
                val total = chainTotalScore(candidate, pairScore, anchorScore = null)
                if (total > bestTotal) {
                    bestTotal = total
                    bestOrder = candidate
                }
                start += step
            }
            bestOrder
        }

        val refined = if (n in 3..MAX_TWO_OPT_ITEMS) {
            twoOptRefine(order, pairScore, anchorScore)
        } else {
            order
        }

        val ordered = ArrayList<T>(items.size)
        for (idx in refined) {
            ordered.add(analyzedEntries[idx].item)
        }
        ordered.addAll(unanalyzedItems)

        val changed = ordered.indices.any { ordered[it] !== items[it] }
        return HarmonicSortResult(
            ordered = ordered,
            analyzedCount = n,
            totalCount = items.size,
            changed = changed,
        )
    }

    /**
     * Sorts upcoming tracks while preserving tier boundaries (e.g. USER_QUEUE
     * stays ahead of CONTEXT, which stays ahead of AUTOPLAY). Each tier is
     * anchored on the last track of the preceding tier (starting from [anchor]).
     */
    fun <T, K> sortPreservingGroups(
        anchor: TrackAnalysis?,
        items: List<T>,
        groupOf: (T) -> K,
        analysisOf: (T) -> TrackAnalysis?,
    ): HarmonicSortResult<T> {
        if (items.size <= 1) {
            val analyzed = items.count { analysisOf(it)?.isUsable == true }
            return HarmonicSortResult(items, analyzed, items.size, changed = false)
        }

        val ordered = ArrayList<T>(items.size)
        var currentAnchor = anchor?.takeIf { it.isUsable }
        var totalAnalyzed = 0
        var anyChanged = false

        var start = 0
        while (start < items.size) {
            val group = groupOf(items[start])
            var end = start + 1
            while (end < items.size && groupOf(items[end]) == group) end++

            val slice = items.subList(start, end)
            val result = sort(currentAnchor, slice, analysisOf)
            ordered.addAll(result.ordered)
            totalAnalyzed += result.analyzedCount
            if (result.changed) anyChanged = true

            // Carry the last analysed track's analysis forward to anchor the next tier.
            val tailAnalysis = result.ordered.lastOrNull()?.let(analysisOf)?.takeIf { it.isUsable }
            if (tailAnalysis != null) {
                currentAnchor = tailAnalysis
            }
            start = end
        }

        return HarmonicSortResult(
            ordered = ordered,
            analyzedCount = totalAnalyzed,
            totalCount = items.size,
            changed = anyChanged,
        )
    }

    private data class IndexedEntry<T>(
        val originalIndex: Int,
        val item: T,
        val analysis: TrackAnalysis,
    )

    private fun outgoingBpm(analysis: TrackAnalysis): Double =
        analysis.tailBeats?.bpm?.takeIf { it > 0.0 }
            ?: analysis.beatInterval.takeIf { it > 0.0 }?.let { 60.0 / it }
            ?: analysis.bpm

    private fun incomingBpm(analysis: TrackAnalysis): Double =
        analysis.headBeats?.bpm?.takeIf { it > 0.0 }
            ?: analysis.beatInterval.takeIf { it > 0.0 }?.let { 60.0 / it }
            ?: analysis.bpm

    private fun foldRate(raw: Double): Double =
        listOf(raw, raw / 2.0, raw * 2.0).minByOrNull { abs(it - 1.0) }!!

    private fun tailEnergy(analysis: TrackAnalysis): Double? {
        val curve = analysis.energyCurve
        if (curve.isEmpty()) return null
        val from = (curve.size * 3) / 4
        var sum = 0.0
        var count = 0
        for (i in from until curve.size) {
            val e = curve[i].energy
            if (e.isFinite()) {
                sum += e.coerceIn(0.0, 1.0)
                count++
            }
        }
        return if (count > 0) sum / count else null
    }

    private fun headEnergy(analysis: TrackAnalysis): Double? {
        val curve = analysis.energyCurve
        if (curve.isEmpty()) return null
        val to = maxOf(1, curve.size / 4)
        var sum = 0.0
        var count = 0
        for (i in 0 until to) {
            val e = curve[i].energy
            if (e.isFinite()) {
                sum += e.coerceIn(0.0, 1.0)
                count++
            }
        }
        return if (count > 0) sum / count else null
    }

    private fun greedyChain(
        n: Int,
        pairScore: Array<DoubleArray>,
        anchorScore: DoubleArray?,
        forcedStart: Int?,
    ): IntArray {
        val used = BooleanArray(n)
        val result = IntArray(n)

        val first = forcedStart ?: (0 until n).maxBy { i -> anchorScore!![i] }
        result[0] = first
        used[first] = true

        for (step in 1 until n) {
            val prev = result[step - 1]
            var bestIdx = -1
            var bestScore = Double.NEGATIVE_INFINITY
            for (cand in 0 until n) {
                if (!used[cand]) {
                    val s = pairScore[prev][cand]
                    if (s > bestScore) {
                        bestScore = s
                        bestIdx = cand
                    }
                }
            }
            result[step] = bestIdx
            used[bestIdx] = true
        }
        return result
    }

    private fun chainTotalScore(
        order: IntArray,
        pairScore: Array<DoubleArray>,
        anchorScore: DoubleArray?,
    ): Double {
        if (order.isEmpty()) return 0.0
        var total = anchorScore?.get(order[0]) ?: 0.0
        for (i in 0 until order.size - 1) {
            total += pairScore[order[i]][order[i + 1]]
        }
        return total
    }

    /**
     * Local 2-opt refinement for directed (asymmetric) transition scores.
     * Reverses subsegments `[i..j]` whenever that strictly increases total chain score.
     */
    private fun twoOptRefine(
        initial: IntArray,
        pairScore: Array<DoubleArray>,
        anchorScore: DoubleArray?,
    ): IntArray {
        val order = initial.copyOf()
        val n = order.size
        var bestTotal = chainTotalScore(order, pairScore, anchorScore)
        var improved = true
        var passes = 0
        while (improved && passes < 8) {
            improved = false
            passes++
            for (i in 0 until n - 1) {
                for (j in i + 1 until n) {
                    reverseRange(order, i, j)
                    val candidateTotal = chainTotalScore(order, pairScore, anchorScore)
                    if (candidateTotal > bestTotal + 1e-6) {
                        bestTotal = candidateTotal
                        improved = true
                    } else {
                        reverseRange(order, i, j)
                    }
                }
            }
        }
        return order
    }

    private fun reverseRange(array: IntArray, from: Int, to: Int) {
        var l = from
        var r = to
        while (l < r) {
            val tmp = array[l]
            array[l] = array[r]
            array[r] = tmp
            l++
            r--
        }
    }
}

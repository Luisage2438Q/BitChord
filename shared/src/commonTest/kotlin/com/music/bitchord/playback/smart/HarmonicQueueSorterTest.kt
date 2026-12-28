package com.music.bitchord.playback.smart

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HarmonicQueueSorterTest {

    private fun analysis(
        id: String,
        bpm: Double,
        key: String = "A minor",
        keyConfidence: Double = 0.9,
        energy: Double = 0.7,
    ) = TrackAnalysis(
        status = TrackAnalysis.STATUS_READY,
        trackId = id,
        duration = 200.0,
        bpm = bpm,
        beatInterval = if (bpm > 0) 60.0 / bpm else 0.0,
        beatConfidence = 0.85,
        key = key,
        keyConfidence = keyConfidence,
        energyCurve = List(20) { EnergySample(it * 10.0, energy) },
    )

    @Test
    fun `chains upcoming tracks by BPM and Camelot key from anchor`() {
        // Anchor: 120 BPM, A minor (8A)
        val anchor = analysis("anchor", bpm = 120.0, key = "A minor")
        val tracks = mapOf(
            "far" to analysis("far", bpm = 155.0, key = "F minor"),       // 4A, clashes & far BPM
            "match1" to analysis("match1", bpm = 122.0, key = "A minor"), // 8A, beat-locked & same key
            "match2" to analysis("match2", bpm = 126.0, key = "E minor"), // 9A, +1 step from 8A
            "match3" to analysis("match3", bpm = 132.0, key = "B minor"), // 10A, +1 step from 9A
        )

        val input = listOf("far", "match3", "match1", "match2")
        val result = HarmonicQueueSorter.sort(anchor, input) { tracks[it] }

        assertTrue(result.changed)
        assertEquals(4, result.analyzedCount)
        assertEquals(listOf("match1", "match2", "match3", "far"), result.ordered)
    }

    @Test
    fun `recognizes half and double time as beat-locked`() {
        val anchor = analysis("anchor", bpm = 128.0, key = "C major") // 8B
        val halfTime = analysis("half", bpm = 64.0, key = "C major")  // 8B, 2x = 128 BPM
        val unrelated = analysis("unrelated", bpm = 95.0, key = "F# minor") // 11A, clashes

        val result = HarmonicQueueSorter.sort(anchor, listOf("unrelated", "half")) {
            if (it == "half") halfTime else unrelated
        }

        assertEquals(listOf("half", "unrelated"), result.ordered)
        assertTrue(
            HarmonicQueueSorter.transitionScore(anchor, halfTime) >
                HarmonicQueueSorter.transitionScore(anchor, unrelated),
        )
    }

    @Test
    fun `keeps unanalyzed tracks at the end in original order`() {
        val anchor = analysis("anchor", bpm = 120.0, key = "A minor")
        val tracks = mapOf(
            "a" to analysis("a", bpm = 121.0, key = "A minor"),
            "b" to analysis("b", bpm = 124.0, key = "E minor"),
        )

        val input = listOf("u1", "b", "u2", "a", "u3")
        val result = HarmonicQueueSorter.sort(anchor, input) { tracks[it] }

        assertEquals(2, result.analyzedCount)
        assertEquals(5, result.totalCount)
        assertEquals(listOf("a", "b", "u1", "u2", "u3"), result.ordered)
    }

    @Test
    fun `returns unchanged when no tracks are analyzed`() {
        val input = listOf("x", "y", "z")
        val result = HarmonicQueueSorter.sort(null, input) { null }

        assertFalse(result.changed)
        assertEquals(0, result.analyzedCount)
        assertEquals(input, result.ordered)
    }

    @Test
    fun `preserves queue tier groups while chaining anchor across tiers`() {
        data class Item(val id: String, val tier: String)

        val anchor = analysis("anchor", bpm = 120.0, key = "A minor") // 8A
        val analyses = mapOf(
            "u1" to analysis("u1", bpm = 126.0, key = "E minor"), // 9A
            "u2" to analysis("u2", bpm = 121.0, key = "A minor"), // 8A -> should come first in USER
            "c1" to analysis("c1", bpm = 150.0, key = "F minor"), // 4A -> far
            "c2" to analysis("c2", bpm = 128.0, key = "B minor"), // 10A -> follows u1 (9A, 126 BPM)
        )

        val input = listOf(
            Item("u1", "USER"),
            Item("u2", "USER"),
            Item("c1", "CONTEXT"),
            Item("c2", "CONTEXT"),
        )

        val result = HarmonicQueueSorter.sortPreservingGroups(
            anchor = anchor,
            items = input,
            groupOf = { it.tier },
            analysisOf = { analyses[it.id] },
        )

        assertTrue(result.changed)
        assertEquals(
            listOf("u2", "u1", "c2", "c1"),
            result.ordered.map { it.id },
        )
    }

    @Test
    fun `formats BPM and Camelot badge when key is confident`() {
        assertEquals(
            "122 BPM · 8A",
            HarmonicQueueSorter.formatBadge(analysis("a", bpm = 122.4, key = "A minor", keyConfidence = 0.8)),
        )
        assertEquals(
            "128 BPM · 8B",
            HarmonicQueueSorter.formatBadge(analysis("b", bpm = 128.0, key = "C major", keyConfidence = 0.5)),
        )
        assertEquals(
            "118 BPM",
            HarmonicQueueSorter.formatBadge(analysis("c", bpm = 118.0, key = "A minor", keyConfidence = 0.1)),
        )
        assertEquals(null, HarmonicQueueSorter.formatBadge(null))
        assertEquals(null, HarmonicQueueSorter.formatBadge(TrackAnalysis()))
    }
}

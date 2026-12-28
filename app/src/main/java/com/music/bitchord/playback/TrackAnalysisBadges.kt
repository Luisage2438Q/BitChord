package com.music.bitchord.playback

import com.music.bitchord.playback.smart.HarmonicQueueSorter
import com.music.bitchord.playback.smart.TrackAnalysis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Process-local map of `trackId -> "122 BPM · 8A"` badges published by
 * [com.music.bitchord.playback.smart.TrackAnalyzer] as analyses are restored
 * from disk or computed in the background.
 */
object TrackAnalysisBadges {
    private val mutableBadges = MutableStateFlow<Map<String, String>>(emptyMap())
    val badges: StateFlow<Map<String, String>> = mutableBadges.asStateFlow()

    fun publish(trackId: String, analysis: TrackAnalysis) {
        if (trackId.isBlank()) return
        val badge = HarmonicQueueSorter.formatBadge(analysis) ?: return
        if (mutableBadges.value[trackId] == badge) return
        mutableBadges.update { it + (trackId to badge) }
    }
}

package com.music.bitchord.data.settings

/**
 * User-selectable transition preset for Automix (Spotify Mixer style):
 * - [AUTO]: full smart planning based on BPM, Camelot key, vocals, energy and Drop Guard.
 * - [FADE]: gentle, clean volume crossfade without aggressive DJ filters or long overlaps.
 * - [OVERLAP]: extended DJ-style overlap favoring 16-bar blends when a beat grid is available.
 * - [CLUB]: full multi-stage FX blend combining HP/LP sweeps, 3-band EQ, and reverb/echo tail.
 */
enum class AutomixPreset {
    AUTO,
    FADE,
    OVERLAP,
    CLUB,
}

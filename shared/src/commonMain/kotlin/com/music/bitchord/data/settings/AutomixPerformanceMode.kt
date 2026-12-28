package com.music.bitchord.data.settings

/** CPU budget for Automix's background analysis, not its audible mix algorithm. */
enum class AutomixPerformanceMode(val inferenceThreads: Int) {
    EFFICIENT(1),
    BALANCED(2),
    PERFORMANCE(4),
    ;

    /** Whether analysis should yield to playback rather than compete with it. */
    val yieldsToPlayback: Boolean get() = this == EFFICIENT

    /** Whether Automix may apply bass-swap EQ during transitions (disabled on Lite / low-RAM devices). */
    val allowsBassSwap: Boolean get() = this != EFFICIENT

    /** Whether full Float32 DSP and Golden Tuning enhancements are enabled for this profile. */
    val allowsFullDsp: Boolean get() = this == PERFORMANCE

    companion object {
        /**
         * Suggests a default profile from the device's physical RAM in megabytes:
         * - < 4.5 GB (<= 4 GB nominal): EFFICIENT (Lite / Inframundo)
         * - < 7.5 GB (6 GB nominal): BALANCED
         * - >= 7.5 GB (8+ GB nominal): PERFORMANCE (Full DSP)
         */
        fun recommendedForRamMb(totalRamMb: Long): AutomixPerformanceMode = when {
            totalRamMb <= 0L -> BALANCED
            totalRamMb <= 4_608L -> EFFICIENT
            totalRamMb <= 7_680L -> BALANCED
            else -> PERFORMANCE
        }
    }
}

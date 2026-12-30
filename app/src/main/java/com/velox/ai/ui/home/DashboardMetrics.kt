package com.velox.ai.ui.home

/**
 * the home dashboard's vertical rhythm, pure so the unit tests can pin it.
 *
 * put the orb's centre at ≈ 40 % of the screen height; lifts it a little (≈ 36 %) so its
 * position feels right, and the block below it (status pill, hint, weather, cards – everything
 * except the bottom navigation pill) follows upwards with slightly tighter gaps.
 */
object DashboardMetrics {
    const val HEADER_DP = 78f          // wordmark + greeting + paddings
    const val TOP_SPACER_DP = 6f
    const val CENTRE_FRACTION = 0.36f  // 0.40
    const val BEFORE_WEATHER_DP = 12   // 18
    const val BEFORE_CARDS_DP = 10     // 14

    fun orbSize(heightDp: Float): Int = if (heightDp < 720f) 250 else 290

    /** Gap between the header and the orb (dp). */
    fun orbLift(heightDp: Float): Float =
        (heightDp * CENTRE_FRACTION - HEADER_DP - orbSize(heightDp) / 2f).coerceIn(8f, 150f)

    /** Where the orb's centre really ends up, as a fraction of the screen height. */
    fun orbCentreFraction(heightDp: Float): Float =
        (TOP_SPACER_DP + HEADER_DP + orbLift(heightDp) + orbSize(heightDp) / 2f) / heightDp
}

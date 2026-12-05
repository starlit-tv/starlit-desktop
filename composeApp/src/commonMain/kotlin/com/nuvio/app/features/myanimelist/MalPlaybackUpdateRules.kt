package com.nuvio.app.features.myanimelist

internal const val DefaultMalPlaybackUpdateThresholdPercent = 85
internal const val MinimumMalPlaybackUpdateThresholdPercent = 80
internal const val MaximumMalPlaybackUpdateThresholdPercent = 95

internal fun normalizeMalPlaybackUpdateThresholdPercent(percent: Int): Int =
    ((percent.coerceIn(MinimumMalPlaybackUpdateThresholdPercent, MaximumMalPlaybackUpdateThresholdPercent) + 2) / 5) * 5

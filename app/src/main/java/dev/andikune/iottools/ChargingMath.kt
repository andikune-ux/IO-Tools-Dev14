package dev.andikune.iottools

/** Converts Android's BATTERY_PROPERTY_CURRENT_NOW (microamps) to a usable battery-side charging current. */
internal fun validatedChargingCurrentMilliAmp(currentMicroAmp: Long, charging: Boolean): Float? {
    if (!charging || currentMicroAmp == Long.MIN_VALUE) return null
    // Positive values indicate current flowing into the battery on Android.
    // Do not conceal a negative/discharging reading by taking its absolute value.
    if (currentMicroAmp < 10_000L || currentMicroAmp > 8_000_000L) return null
    return (currentMicroAmp / 1_000.0).toFloat()
}

/** Returns a percentage-per-hour rate only after a real increase over at least two minutes. */
internal fun calculateObservedChargeRate(startPercent: Int, endPercent: Int, startElapsedMs: Long, endElapsedMs: Long): Float? {
    val delta = endPercent - startPercent
    val elapsed = endElapsedMs - startElapsedMs
    if (startPercent !in 0..100 || endPercent !in 0..100 || delta <= 0 || elapsed < 120_000L) return null
    return delta * 3_600_000f / elapsed.toFloat()
}

/** Remaining whole minutes based on the observed percentage-per-hour rate. */
internal fun estimateRemainingChargeMinutes(percent: Int, ratePercentPerHour: Float): Long? {
    if (percent !in 0..100 || !ratePercentPerHour.isFinite() || ratePercentPerHour <= 0f) return null
    if (percent >= 100) return 0L
    return (((100 - percent) / ratePercentPerHour) * 60f).toLong().coerceAtLeast(1L)
}

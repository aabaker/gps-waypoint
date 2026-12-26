package uk.org.baker_net.gpswaypoint.model

/**
 * Running totals for one tracking/recording session, shown on the status screen.
 *
 * Times are supplied by the caller (monotonic milliseconds) so this class has no
 * Android dependencies and can be unit tested.
 */
class SessionStats {

    private var distanceM = 0.0
    private var startMs: Long? = null
    private var endMs: Long? = null
    private var heartRateSum = 0L
    private var heartRateCount = 0

    /** Highest heart rate seen this session, or null if none. */
    var peakHeartRate: Int? = null
        private set

    val averageHeartRate: Int?
        get() = if (heartRateCount == 0) null
        else Math.round(heartRateSum.toDouble() / heartRateCount).toInt()

    fun reset() {
        distanceM = 0.0
        startMs = null
        endMs = null
        heartRateSum = 0L
        heartRateCount = 0
        peakHeartRate = null
    }

    /** Call for every GPS fix with the distance moved since the previous one. */
    fun addFix(deltaM: Float, nowMs: Long) {
        if (startMs == null) startMs = nowMs
        distanceM += deltaM
    }

    fun addHeartRate(bpm: Int) {
        if (bpm <= 0) return
        heartRateSum += bpm
        heartRateCount++
        peakHeartRate = maxOf(peakHeartRate ?: bpm, bpm)
    }

    /** Freezes the elapsed time when the session ends. */
    fun finish(nowMs: Long) {
        if (endMs == null) endMs = nowMs
    }

    /** Overall average (including stops) since the first fix, in m/s. */
    fun averageSpeedMps(nowMs: Long): Float? {
        val start = startMs ?: return null
        val elapsed = (endMs ?: nowMs) - start
        return if (elapsed <= 0) null else (distanceM * 1000.0 / elapsed).toFloat()
    }
}

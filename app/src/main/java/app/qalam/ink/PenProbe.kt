package app.qalam.ink

/** Measures what the tablet really reports about the pen, as opposed to what the box claims. */
class PenProbe {
    data class Range(val min: Float = Float.MAX_VALUE, val max: Float = -Float.MAX_VALUE) {
        val seen get() = max >= min
        val span get() = if (seen) max - min else 0f
        fun with(v: Float) = Range(minOf(min, v), maxOf(max, v))
    }

    data class Report(
        val samples: Int = 0,
        val pressure: Float = 0f,
        val pressureRange: Range = Range(),
        val distinctPressures: Int = 0,
        /** Levels implied by the smallest step between two readings; 0 until there is enough data. */
        val impliedLevels: Int = 0,
        val tiltDeg: Float = 0f,
        val tiltRange: Range = Range(),
        val orientationDeg: Float = 0f,
        val orientationRange: Range = Range(),
        val sampleRateHz: Int = 0,
        val hoverSeen: Boolean = false,
        val buttonSeen: Boolean = false,
    )

    private val pressures = java.util.TreeSet<Float>()
    private var smallestStep = Float.MAX_VALUE
    private val times = LongArray(64)
    private var timeCount = 0

    var report = Report()
        private set

    fun strokeStarted() { timeCount = 0 }

    fun hover() { if (!report.hoverSeen) report = report.copy(hoverSeen = true) }

    fun button() { if (!report.buttonSeen) report = report.copy(buttonSeen = true) }

    fun add(s: PenSample) {
        if (s.pressure > 0f && pressures.size < 20_000 && pressures.add(s.pressure)) {
            pressures.lower(s.pressure)?.let { smallestStep = minOf(smallestStep, s.pressure - it) }
            pressures.higher(s.pressure)?.let { smallestStep = minOf(smallestStep, it - s.pressure) }
        }
        times[timeCount++ % times.size] = s.timeNanos
        val tilt = Math.toDegrees(s.tilt.toDouble()).toFloat()
        val orientation = Math.toDegrees(s.orientation.toDouble()).toFloat()
        report = report.copy(
            samples = report.samples + 1,
            pressure = s.pressure,
            pressureRange = report.pressureRange.with(s.pressure),
            distinctPressures = pressures.size,
            impliedLevels = if (pressures.size >= 50) Math.round(1f / smallestStep) else 0,
            tiltDeg = tilt,
            tiltRange = report.tiltRange.with(tilt),
            orientationDeg = orientation,
            orientationRange = report.orientationRange.with(orientation),
            sampleRateHz = rate() ?: report.sampleRateHz,
        )
    }

    private fun rate(): Int? {
        if (timeCount < 16) return null
        val n = minOf(timeCount, times.size)
        val newest = times[(timeCount - 1) % times.size]
        val oldest = times[(timeCount - n) % times.size]
        return if (newest > oldest) Math.round((n - 1) * 1e9 / (newest - oldest)).toInt() else null
    }
}

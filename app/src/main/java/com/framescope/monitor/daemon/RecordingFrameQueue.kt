package com.framescope.monitor.daemon

internal data class RecordingFrameDrain(
    val frames: List<DaemonFrame>,
    val missing: Long,
    val discontinuities: Int
)

/** The socket reader owns ordering. The engine drains this bounded queue at recording boundaries. */
internal class RecordingFrameQueue(private val capacity: Int = 64) {
    private val frames = ArrayDeque<DaemonFrame>()
    private var active = false
    private var producer: String? = null
    private var sequence = 0L
    private var missing = 0L
    private var discontinuities = 0

    @Synchronized
    fun begin() {
        frames.clear()
        missing = 0
        discontinuities = 0
        active = true
    }

    @Synchronized
    fun accept(frame: DaemonFrame): Boolean {
        val id = frame.producerId
        if (id != null && frame.sequence > 0) {
            if (producer == id) {
                if (frame.sequence <= sequence) return false
                if (active) missing += frame.sequence - sequence - 1
            } else if (active && producer != null) {
                discontinuities++
            }
            producer = id
            sequence = frame.sequence
            if (active && frame.frameIntervalsNs.isNotEmpty() && frame.sampleAgeMs == 0L) {
                if (frames.size == capacity) {
                    frames.removeFirst()
                    missing++
                }
                frames.addLast(frame)
            }
        }
        return true
    }

    @Synchronized
    fun disconnected() {
        if (active) discontinuities++
    }

    @Synchronized
    fun drain(final: Boolean = false): RecordingFrameDrain {
        if (final) active = false
        val result = RecordingFrameDrain(frames.toList(), missing, discontinuities)
        frames.clear()
        missing = 0
        discontinuities = 0
        return result
    }
}

package net.tamasoft.lifelog.core

/**
 * What the phone's motion sensor says, and what that asks of the satellites.
 *
 * The ordinary readings come every five to fifteen minutes and mostly from
 * Wi-Fi and cell towers, which is enough to say where the phone stayed and
 * cannot say how it travelled: a tram stops every minute or two. So when the
 * sensor says a ride began, the satellites are asked for a reading every few
 * seconds, for [RIDE_MS] and no longer however long the ride is, and for a
 * few readings more when it is over. The server works out the rest from where
 * the vehicle paused.
 *
 * Both askings happen ONCE a ride, and what makes a ride a new one is the
 * phone being carried on foot or by bicycle. A train standing in a station,
 * or a car in a jam, reads as a ride that ended and began again; counted as
 * rides, a five-hour train would be asked about at every station. So a ride
 * is asked about when it begins after he moved under his own power, and its
 * end is asked about when he next does.
 */
object Motion {
    const val STILL = "stationary"
    const val WALKING = "walking"
    const val RUNNING = "running"
    const val CYCLING = "cycling"
    const val VEHICLE = "automotive"

    /** Google's activity numbers that are kept: vehicle, bicycle, still, walking, running. */
    val KEPT = listOf(0, 1, 3, 7, 8)

    /** One of Google's activity numbers in OwnTracks' word for it, or null for one not kept. */
    fun word(type: Int): String? = when (type) {
        0 -> VEHICLE
        1 -> CYCLING
        3 -> STILL
        7 -> WALKING
        8 -> RUNNING
        else -> null
    }

    /** Under his own power: what has to happen between two rides for the second to be a new one. */
    fun ownPower(activity: String) = activity == WALKING || activity == RUNNING || activity == CYCLING

    enum class Ask(val why: String) { RIDE("ride"), STOP("stop") }

    const val EVERY_MS = 5_000L
    /** The satellites are asked for this long at the start of a ride. */
    const val RIDE_MS = 5 * 60_000L
    /** No answer from the satellites in this long: underground, and the asking stops. */
    const val PROBE_MS = 90_000L
    /** Faster than any tram: the stops are not what will name this ride, and the asking stops. */
    const val FAST_MPS = 20f
    /** When a ride is over: this many readings, or this long without them (the way up from the metro). */
    const val STOP_FIXES = 6
    const val STOP_MS = 4 * 60_000L
    /** A motion change heard this late is recorded, and asks nothing: the moment is gone. */
    const val STALE_MS = 3 * 60_000L
    /** How long a listening is trusted before the sensor is asked again. */
    const val LISTEN_AGAIN_MS = 60 * 60_000L

    /**
     * Whether the sensor needs asking to report: never asked, asked longer
     * ago than [LISTEN_AGAIN_MS], or asked before the phone last restarted.
     * Times are the phone's milliseconds since it started.
     *
     * Asking is not free of effect: the sensor answers every asking with the
     * state it is in, as a change. In 0.1.7 every send asked again, the answer
     * was queued and sent, and the send asked again: about 700 sends a minute
     * of one message, until the permission was taken away.
     */
    fun listenAgain(askedUpMs: Long, upMs: Long) =
        askedUpMs == 0L || upMs < askedUpMs || upMs - askedUpMs >= LISTEN_AGAIN_MS

    /**
     * Whether a change is one not heard before. The sensor stamps a change
     * with the phone's nanoseconds since it started, and says the same change
     * again, with the same stamp, whenever it is asked to report. [seenNanos]
     * is the newest stamp heard and [seenKeys] the changes that carried it
     * (a state ending and the next beginning can share one), comma-separated.
     */
    fun fresh(seenNanos: Long, seenKeys: String, nanos: Long, key: String) =
        nanos > seenNanos || (nanos == seenNanos && key !in seenKeys.split(","))

    /**
     * What a motion change asks of the satellites, or null for nothing.
     * [ownPowerSinceRide]: he walked, ran or cycled since a ride was last
     * asked about. [rodeSinceStop]: a vehicle was entered since the end of a
     * ride was last asked about.
     */
    fun asks(activity: String, enter: Boolean, ownPowerSinceRide: Boolean, rodeSinceStop: Boolean,
             atMs: Long, nowMs: Long): Ask? = when {
        !enter -> null
        nowMs - atMs > STALE_MS -> null
        activity == VEHICLE -> if (ownPowerSinceRide) Ask.RIDE else null
        ownPower(activity) -> if (rodeSinceStop) Ask.STOP else null
        else -> null
    }

    /** How long the asking goes on once the first reading of a ride has come. */
    fun rideLeftMs(startMs: Long, nowMs: Long) = (startMs + RIDE_MS - nowMs).coerceAtLeast(EVERY_MS)

    /** A reading at this speed ends a ride's asking: a train, a motorway. */
    fun tooFast(speedMps: Float?) = speedMps != null && speedMps > FAST_MPS
}

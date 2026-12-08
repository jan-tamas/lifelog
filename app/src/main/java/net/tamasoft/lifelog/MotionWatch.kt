package net.tamasoft.lifelog

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import net.tamasoft.lifelog.core.Motion
import net.tamasoft.lifelog.core.OwnTracks

/**
 * The motion sensor, as part of the location module: what it says began or
 * ended is sent as a message, and a ride beginning, and being over, each ask
 * the satellites for readings once ([Motion] has the rules and the reasons).
 * Nothing here runs unless location is on and Android's "Physical activity"
 * permission was given; without it the module works as it did.
 *
 * The readings of a burst come from the phone's own satellite receiver and
 * no other source, so that none at all means what it says: no sky. Android
 * ends the asking by itself after the time given, so a burst cannot outlive
 * its minutes even if this app is stopped in the middle of one.
 */
object MotionWatch {
    private const val NOW = "motion.now"               // what the sensor last said began
    // A ride's readings were asked for and he has not walked, run or cycled
    // since. Unset on a fresh install, so the first ride is asked about.
    private const val RIDE_ASKED = "motion.rideAsked"
    // A vehicle was entered since the end of a ride was last asked about.
    private const val RODE = "motion.rode"
    private const val START = "burst.start"            // 0: no burst open
    private const val WHY = "burst.why"
    private const val FIXES = "burst.fixes"
    private const val FIRST = "burst.first"
    private const val LAST = "burst.last"
    private const val UNTIL = "burst.until"
    // When the sensor was last asked to report, in the phone's ms since it
    // started; 0 when it is not listened to. And the newest change heard: the
    // sensor's own stamp, and which changes carried it.
    private const val LISTENING = "motion.listening"
    private const val SEEN_AT = "motion.seenAt"
    private const val SEEN = "motion.seen"
    private val LOCK = Any()

    private const val MUTABLE = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE

    private fun motionIntent(c: Context) = PendingIntent.getBroadcast(c, 3,
        Intent(c, MotionReceiver::class.java), MUTABLE)

    private fun burstIntent(c: Context) = PendingIntent.getBroadcast(c, 4,
        Intent(c, BurstReceiver::class.java), MUTABLE)

    /** One ordinary reading at once, to the receiver the fifteen-minute ones go to. */
    private fun onceIntent(c: Context) = PendingIntent.getBroadcast(c, 5,
        Intent(c, LocationReceiver::class.java), MUTABLE)

    /** What the sensor last said began, for the next reading to carry; null when it is not listened to. */
    fun now(c: Context): String? = Prefs(c).string(NOW)

    /** Listen, or stop listening, as the location switch and the permission say. Never throws. */
    @SuppressLint("MissingPermission")
    fun apply(c: Context, locationOn: Boolean) {
        val prefs = Prefs(c)
        val client = ActivityRecognition.getClient(c)
        if (!locationOn || !Perms.activity(c)) {
            runCatching { client.removeActivityTransitionUpdates(motionIntent(c)) }
            runCatching { LocationServices.getFusedLocationProviderClient(c).removeLocationUpdates(onceIntent(c)) }
            close(c, force = true)
            prefs.setString(NOW, null)
            prefs.setLong(LISTENING, 0)
            return
        }
        // Every send calls this, and the sensor answers every asking with its
        // present state as a change: ask once, and again only when the asking
        // may have been lost ([Motion.listenAgain]).
        val up = SystemClock.elapsedRealtime()
        if (!Motion.listenAgain(prefs.long(LISTENING), up)) return
        prefs.setLong(LISTENING, up)
        val failed = { why: String? ->
            prefs.setLong(LISTENING, 0)
            prefs.err(Module.LOCATION, "The motion sensor could not be listened to: $why")
        }
        val wanted = Motion.KEPT.flatMap { type ->
            listOf(ActivityTransition.ACTIVITY_TRANSITION_ENTER, ActivityTransition.ACTIVITY_TRANSITION_EXIT).map {
                ActivityTransition.Builder().setActivityType(type).setActivityTransition(it).build()
            }
        }
        runCatching {
            client.requestActivityTransitionUpdates(ActivityTransitionRequest(wanted), motionIntent(c))
                .addOnFailureListener { failed(it.message) }
        }.onFailure { failed(it.message) }
    }

    /** One change as the sensor reported it: Google's activity number, begun or ended, when, and the sensor's own stamp. */
    data class Heard(val type: Int, val enter: Boolean, val atMs: Long, val nanos: Long)

    /**
     * The sensor's changes: each one not heard before is sent, and a ride
     * beginning or ending asks the satellites. Returns how many were new.
     */
    fun heard(c: Context, events: List<Heard>): Int = synchronized(LOCK) { heardLocked(c, events) }

    private fun heardLocked(c: Context, events: List<Heard>): Int {
        val prefs = Prefs(c)
        val cfg = prefs.config ?: return 0
        val q = Location.queue(c)
        closeLocked(c, force = false)
        val now = System.currentTimeMillis()
        var seenAt = prefs.long(SEEN_AT)
        var seen = prefs.string(SEEN) ?: ""
        if (SystemClock.elapsedRealtimeNanos() < seenAt) { seenAt = 0; seen = "" }   // the phone restarted
        var new = 0
        for (e in events.sortedBy { it.nanos }) {
            val (type, enter, at) = e
            val key = "$type:$enter"
            if (!Motion.fresh(seenAt, seen, e.nanos, key)) continue      // said again, not a change
            seen = if (e.nanos > seenAt) key else "$seen,$key"
            seenAt = e.nanos
            prefs.setLong(SEEN_AT, seenAt)
            prefs.setString(SEEN, seen)
            val word = Motion.word(type) ?: continue
            new++
            q.add(OwnTracks.motion(at, cfg.tid, cfg.topic, word, enter, OwnTracks.newId()).toString())
            if (enter) prefs.setString(NOW, word) else if (prefs.string(NOW) == word) prefs.setString(NOW, null)
            val ask = Motion.asks(word, enter, !prefs.bool(RIDE_ASKED), prefs.bool(RODE), at, now)
            if (enter && word == Motion.VEHICLE) prefs.setBool(RODE, true)
            if (enter && Motion.ownPower(word)) prefs.setBool(RIDE_ASKED, false)
            when (ask) {
                Motion.Ask.RIDE -> prefs.setBool(RIDE_ASKED, true)
                Motion.Ask.STOP -> prefs.setBool(RODE, false)
                null -> {}
            }
            if (ask != null) start(c, ask)
        }
        return new
    }

    @SuppressLint("MissingPermission")
    private fun start(c: Context, ask: Motion.Ask) {
        if (!Perms.fineLocation(c)) return
        // Where the network puts the phone at this moment, satellites or not:
        // underground it is the only reading there will be.
        runCatching {
            LocationServices.getFusedLocationProviderClient(c).requestLocationUpdates(
                LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_000).setMaxUpdates(1)
                    .setDurationMillis(30_000).setMaxUpdateAgeMillis(0).build(), onceIntent(c))
        }
        // The platform's own request, with an end Android keeps, came with Android 12.
        if (Build.VERSION.SDK_INT < 31) return
        val lm = c.getSystemService(LocationManager::class.java) ?: return
        if (!runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) return
        closeLocked(c, force = true)
        val prefs = Prefs(c)
        val now = System.currentTimeMillis()
        val first = if (ask == Motion.Ask.RIDE) Motion.PROBE_MS else Motion.STOP_MS
        prefs.setLong(START, now)
        prefs.setString(WHY, ask.why)
        prefs.setLong(FIXES, 0)
        prefs.setLong(FIRST, 0)
        prefs.setLong(LAST, 0)
        prefs.setLong(UNTIL, now + first)
        // A ride's first request ends with its first reading or after the
        // probe; the reading asks for the rest of the five minutes.
        request(c, lm, first, if (ask == Motion.Ask.RIDE) 1 else Motion.STOP_FIXES)
    }

    @SuppressLint("MissingPermission", "NewApi")
    private fun request(c: Context, lm: LocationManager, durationMs: Long, most: Int?) {
        val b = android.location.LocationRequest.Builder(Motion.EVERY_MS)
            .setQuality(android.location.LocationRequest.QUALITY_HIGH_ACCURACY)
            .setDurationMillis(durationMs)
        if (most != null) b.setMaxUpdates(most)
        runCatching { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, b.build(), burstIntent(c)) }
            .onFailure { Prefs(c).err(Module.LOCATION, "The satellites could not be asked: ${it.message}") }
    }

    /** A burst's reading: sent as a location marked as the satellites', and counted. */
    fun reading(c: Context, fixes: List<android.location.Location>) {
        synchronized(LOCK) { readingLocked(c, fixes) }
    }

    private fun readingLocked(c: Context, fixes: List<android.location.Location>) {
        val prefs = Prefs(c)
        val cfg = prefs.config ?: return
        if (!prefs.on(Module.LOCATION)) return
        val (batt, bs) = Location.battery(c)
        val conn = Location.conn(c)
        val q = Location.queue(c)
        for (l in fixes) {
            q.add(OwnTracks.location(Location.fix(l), cfg.tid, cfg.topic, batt, bs, conn, cfg.regions,
                OwnTracks.newId(), satellites = true, motion = prefs.string(NOW)).toString())
        }
        val start = prefs.long(START)
        if (start == 0L || fixes.isEmpty()) return
        val now = System.currentTimeMillis()
        val before = prefs.long(FIXES)
        if (before == 0L) prefs.setLong(FIRST, now)
        prefs.setLong(FIXES, before + fixes.size)
        prefs.setLong(LAST, now)
        val ride = prefs.string(WHY) == Motion.Ask.RIDE.why
        if (ride && fixes.any { Motion.tooFast(if (it.hasSpeed()) it.speed else null) }) {
            closeLocked(c, force = true)          // a train or a motorway: not a ride the stops will name
        } else if (ride && before == 0L && Build.VERSION.SDK_INT >= 31) {
            val left = Motion.rideLeftMs(start, now)
            prefs.setLong(UNTIL, now + left)
            c.getSystemService(LocationManager::class.java)?.let { request(c, it, left, null) }
        } else if (!ride && before + fixes.size >= Motion.STOP_FIXES) {
            closeLocked(c, force = true)
        }
    }

    /**
     * Say what came of a burst once its time is over (or at once, with
     * [force]), and send what it gathered. Called wherever the app next wakes:
     * the next reading, the next motion change, the hourly send.
     */
    fun close(c: Context, force: Boolean = false) {
        synchronized(LOCK) { closeLocked(c, force) }
    }

    private fun closeLocked(c: Context, force: Boolean) {
        val prefs = Prefs(c)
        val start = prefs.long(START)
        if (start == 0L) return
        val now = System.currentTimeMillis()
        val until = prefs.long(UNTIL)
        if (!force && now < until) return
        val fixes = prefs.long(FIXES).toInt()
        val end = if (fixes > 0) prefs.long(LAST) else minOf(now, until)
        prefs.config?.let { cfg ->
            Location.queue(c).add(OwnTracks.burst(start, cfg.tid, cfg.topic, prefs.string(WHY) ?: "?", fixes,
                if (fixes > 0) (prefs.long(FIRST) - start) / 1000 else null, end, OwnTracks.newId()).toString())
        }
        prefs.setLong(START, 0)
        if (Build.VERSION.SDK_INT >= 31) runCatching {
            c.getSystemService(LocationManager::class.java)?.removeUpdates(burstIntent(c))
        }
        Scheduler.locationQueued(c)
    }
}

/** The motion sensor said something began or ended. */
class MotionReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val prefs = Prefs(c)
        if (prefs.config == null || !prefs.on(Module.LOCATION)) return
        if (!ActivityTransitionResult.hasResult(intent)) return
        val result = ActivityTransitionResult.extractResult(intent) ?: return
        // The sensor stamps a change with the time since the phone started.
        val wall = System.currentTimeMillis()
        val up = SystemClock.elapsedRealtimeNanos()
        try {
            val new = MotionWatch.heard(c, result.transitionEvents.map {
                MotionWatch.Heard(it.activityType, it.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER,
                    wall - (up - it.elapsedRealTimeNanos) / 1_000_000, it.elapsedRealTimeNanos)
            })
            // Only a change that is new is worth a send: the sensor repeats
            // its state whenever it is asked, and a send asks.
            if (new > 0) Scheduler.locationQueued(c)
        } catch (e: Exception) {
            prefs.err(Module.LOCATION, "A motion change could not be kept: ${e.message}")
        }
    }
}

/** A reading the satellites gave during a burst. They wait for the burst's end to be sent together. */
class BurstReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val fixes = buildList {
            @Suppress("DEPRECATION")
            (intent.getParcelableArrayExtra(LOCATIONS))?.forEach { (it as? android.location.Location)?.let(::add) }
            if (isEmpty()) {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra<android.location.Location>(LocationManager.KEY_LOCATION_CHANGED)?.let(::add)
            }
        }
        if (fixes.isEmpty()) return               // the provider was switched on or off: not a reading
        try {
            MotionWatch.reading(c, fixes)
        } catch (e: Exception) {
            Prefs(c).err(Module.LOCATION, "A satellite reading could not be kept: ${e.message}")
        }
    }

    companion object {
        /** LocationManager.KEY_LOCATIONS, which has that name only from Android 12. */
        const val LOCATIONS = "locations"
    }
}

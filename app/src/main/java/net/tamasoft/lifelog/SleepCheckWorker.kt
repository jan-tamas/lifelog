package net.tamasoft.lifelog

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.tamasoft.lifelog.core.SleepCheck

/**
 * A night's sleep, sent within minutes of the watch writing it rather than at
 * the next periodic send. Health Connect tells no app that a record arrived,
 * so this looks: at every unlock ([UnlockReceiver]), and then every few
 * minutes for half an hour, since the watch's app writes the night a little
 * after the owner wakes.
 *
 * It reads a change feed of its own that holds sleep records only, so a look
 * that finds nothing costs one local read and no network. When a sleep record
 * was written or rewritten, the ordinary health send runs at once and carries
 * it, with everything else that is new; this worker sends nothing itself.
 *
 * An unlock in the middle of the night finds no finished sleep and does
 * nothing. The periodic send stays as it is and catches whatever this misses.
 */
class SleepCheckWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val c = applicationContext
        val prefs = Prefs(c)
        if (prefs.config == null || !prefs.on(Module.HEALTH) || !Health.available(c)) return@withContext Result.success()
        val attempt = inputData.getInt(ATTEMPT, 0)
        try {
            if (!Health.maySleep(c)) return@withContext Result.success()
            val token = prefs.string(Prefs.HEALTH_SLEEP_CHANGES)
            var found = false
            var next = token
            if (token != null) {
                val seen = Health.written(c, token)
                if (seen.expired) next = null else { found = seen.any; next = seen.next }
            }
            // No feed yet, or it expired: start one. What was written before
            // now is the periodic send's to carry.
            if (next == null) next = Health.changesToken(c, setOf(Health.SLEEP))
            val now = System.currentTimeMillis()
            if (found) {
                Scheduler.now(c, Module.HEALTH)
                prefs.setLong(Prefs.HEALTH_SLEEP_FOUND, now)
            }
            prefs.setString(Prefs.HEALTH_SLEEP_CHANGES, next)
            val last = prefs.long(Prefs.HEALTH_SLEEP_FOUND)
            if (SleepCheck.again(found, attempt, if (last == 0L) null else now - last)) Scheduler.sleepCheck(c, attempt + 1)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not allowed in the background, or Health Connect is busy: the
            // periodic send reports that; this one waits for the next unlock.
        }
        Result.success()
    }

    companion object {
        const val ATTEMPT = "attempt"
    }
}

/** The phone was unlocked: registered by [LifelogService] while health is on. */
class UnlockReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_USER_PRESENT) return
        if (Prefs(c).on(Module.HEALTH)) Scheduler.sleepCheck(c, 0)
    }
}

package net.tamasoft.lifelog.core

/**
 * How long an unlock keeps looking for the night's sleep. The watch's app
 * writes it some minutes after the owner wakes, so one look at the unlock is
 * too early; looking for ever would be a poll. Every [EVERY_MINUTES] for
 * [LOOKS] looks, which is half an hour, and the next unlock starts over.
 *
 * Once a night has arrived, an unlock takes its one look and no more for
 * [QUIET_HOURS]: the day's unlocks still catch the watch rewriting the night,
 * without each of them looking for half an hour.
 */
object SleepCheck {
    const val EVERY_MINUTES = 3L
    const val LOOKS = 10
    const val QUIET_HOURS = 12L

    /**
     * Look again after look number [attempt] (the unlock's own look is 0)?
     * [sinceFoundMs]: how long ago a sleep record was last found, null for never.
     */
    fun again(found: Boolean, attempt: Int, sinceFoundMs: Long?): Boolean {
        if (found || attempt + 1 >= LOOKS) return false
        return sinceFoundMs == null || sinceFoundMs < 0 || sinceFoundMs >= QUIET_HOURS * 3_600_000
    }
}

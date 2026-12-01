package net.tamasoft.lifelog.core

/**
 * How long an unlock keeps looking for the night's sleep. The watch's app
 * writes it some minutes after the owner wakes, so one look at the unlock is
 * too early; looking for ever would be a poll. Every [EVERY_MINUTES] for
 * [LOOKS] looks, which is half an hour, and the next unlock starts over.
 *
 * Every unlock gets the full half hour, whatever was found before. 0.1.4 cut
 * it to one look for 12 hours after any sleep record, and an evening nap or a
 * night the watch closed early then left the morning with a single look.
 */
object SleepCheck {
    const val EVERY_MINUTES = 3L
    const val LOOKS = 10

    /** Look again after look number [attempt] (the unlock's own look is 0)? */
    fun again(found: Boolean, attempt: Int) = !found && attempt + 1 < LOOKS

    /** What the health send says started it (header `X-Trigger`). */
    const val SCHEDULE = "schedule"
    const val BUTTON = "button"

    /** The look that found the night: `sleep-look-1` is the unlock's own, `-2` three minutes later. */
    fun trigger(attempt: Int) = "sleep-look-${attempt + 1}"
}

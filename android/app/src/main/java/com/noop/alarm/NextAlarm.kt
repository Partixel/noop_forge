package com.noop.alarm

/**
 * Which alarm wakes the wearer next, for the screens that only state it (the Sleep tab's Tonight card and alarm row,
 * Today's Tonight card). Android has two: the phone alarm, whose guaranteed time is the end of its window and which
 * [SleepWindowWatcher] may move earlier, and the strap's own buzz. Both times are read as they were armed: the phone's
 * from [SmartAlarmStore.scheduledDeadlineMs], the strap's from `AppViewModel.strapAlarmPlan`. The planned wake time a
 * bedtime counts back from is not an alarm and never appears here.
 */
object NextAlarm {
    /** The instant it rings at the latest; [lightPhase] when it may ring earlier in a light phase. */
    data class Fire(val atMs: Long, val lightPhase: Boolean, val windowStartMs: Long? = null)

    /**
     * The earlier of the two that are really set, or null when none is. [phoneDeadlineMs] is the armed deadline (null or
     * 0 when the phone alarm is off or the system refuses exact alarms), [strapFireSec] the strap's next buzz (null when
     * it is off or never reaches the strap). [liveStream] is false for a watch, which sends no live heart rate to find a
     * light phase in, so its phone alarm is a plain one.
     */
    fun resolve(nowMs: Long, phoneDeadlineMs: Long?, strapFireSec: Long?, liveStream: Boolean,
                phoneWindowStartMs: Long? = null): Fire? {
        val phone = phoneDeadlineMs?.takeIf { it > nowMs }?.let { deadline ->
            val start = phoneWindowStartMs?.takeIf { liveStream && it in 1L until deadline }
            Fire(deadline, lightPhase = liveStream, windowStartMs = start)
        }
        val strap = strapFireSec?.let { it * 1000L }?.takeIf { it > nowMs }?.let { Fire(it, lightPhase = false) }
        return listOfNotNull(phone, strap).minByOrNull { (it.windowStartMs ?: it.atMs).coerceAtLeast(nowMs) }
    }

    /** Whether it rings within a day from now, so that the time alone names it; later ones carry their weekday. */
    fun isSoon(fire: Fire, nowMs: Long): Boolean = fire.atMs - nowMs <= 24 * 3_600_000L
}

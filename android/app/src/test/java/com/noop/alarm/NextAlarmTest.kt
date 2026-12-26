package com.noop.alarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bedtime cards name an alarm that will ring, or none: never the planned wake time. */
class NextAlarmTest {
    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L

    @Test fun nothingSetIsNoAlarm() {
        assertNull(NextAlarm.resolve(now, null, null, liveStream = true))
        // A cleared deadline is stored as 0 and one that has passed rings no more.
        assertNull(NextAlarm.resolve(now, 0L, null, liveStream = true))
        assertNull(NextAlarm.resolve(now, now - hour, (now - hour) / 1000, liveStream = true))
    }

    @Test fun theEarlierOfPhoneAndStrapIsNamed() {
        assertEquals(NextAlarm.Fire(now + 8 * hour, true),
                     NextAlarm.resolve(now, now + 8 * hour, (now + 9 * hour) / 1000, liveStream = true))
        assertEquals(NextAlarm.Fire(now + 7 * hour, false),
                     NextAlarm.resolve(now, now + 8 * hour, (now + 7 * hour) / 1000, liveStream = true))
    }

    @Test fun onlyThePhoneAlarmWithALiveStreamMayRingEarlier() {
        assertTrue(NextAlarm.resolve(now, now + hour, null, liveStream = true)!!.lightPhase)
        assertFalse(NextAlarm.resolve(now, now + hour, null, liveStream = false)!!.lightPhase)
        assertFalse(NextAlarm.resolve(now, null, (now + hour) / 1000, liveStream = true)!!.lightPhase)
    }

    @Test fun anAlarmDaysAwayCarriesItsWeekday() {
        assertTrue(NextAlarm.isSoon(NextAlarm.Fire(now + 23 * hour, false), now))
        assertFalse(NextAlarm.isSoon(NextAlarm.Fire(now + 60 * hour, false), now))
    }
    @Test fun choosesPhoneWhenItsWindowCanRingBeforeTheStrap() {
        val deadline = now + 8 * hour
        val start = now + 7 * hour
        val strap = (now + 7 * hour + 30 * 60_000) / 1000

        assertEquals(NextAlarm.Fire(deadline, true, start),
                     NextAlarm.resolve(now, deadline, strap, liveStream = true, phoneWindowStartMs = start))
        assertEquals(NextAlarm.Fire(strap * 1000, false),
                     NextAlarm.resolve(now, deadline, strap, liveStream = false, phoneWindowStartMs = start))
    }
}

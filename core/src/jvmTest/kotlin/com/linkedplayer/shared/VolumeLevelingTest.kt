package com.linkedplayer.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VolumeLevelingTest {
    @Test
    fun picksTheModesNumberThenTheOther() {
        assertEquals(-6.0, VolumeLeveling.pick(VolumeLeveling.TRACK, -6.0, -4.0)!!, 0.0)
        assertEquals(-4.0, VolumeLeveling.pick(VolumeLeveling.ALBUM, -6.0, -4.0)!!, 0.0)
        assertEquals(-4.0, VolumeLeveling.pick(VolumeLeveling.TRACK, null, -4.0)!!, 0.0)
        assertEquals(-6.0, VolumeLeveling.pick(VolumeLeveling.ALBUM, -6.0, null)!!, 0.0)
        assertNull(VolumeLeveling.pick(VolumeLeveling.OFF, -6.0, -4.0))
        assertNull(VolumeLeveling.pick(VolumeLeveling.TRACK, null, null))
    }

    @Test
    fun turnsDownOnlyAndNeverToSilence() {
        assertEquals(1.0, VolumeLeveling.volume(null), 0.0)
        assertEquals(1.0, VolumeLeveling.volume(3.5), 0.0)
        assertEquals(0.5012, VolumeLeveling.volume(-6.0), 0.0001)
        assertEquals(0.1, VolumeLeveling.volume(-20.0), 0.0001)
        assertEquals(VolumeLeveling.MIN_VOLUME, VolumeLeveling.volume(-60.0), 0.0)
        assertEquals(1.0, VolumeLeveling.volumeFor(VolumeLeveling.OFF, -9.0, -9.0), 0.0)
    }

    @Test
    fun readsGainText() {
        assertEquals(-6.52, VolumeLeveling.parseGain("-6.52 dB")!!, 0.0)
        assertEquals(1.3, VolumeLeveling.parseGain("+1.3 dB")!!, 0.0)
        assertEquals(-7.0, VolumeLeveling.parseGain("-7")!!, 0.0)
        assertNull(VolumeLeveling.parseGain("none"))
    }
}

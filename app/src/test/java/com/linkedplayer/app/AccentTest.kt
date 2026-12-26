package com.linkedplayer.app

import com.linkedplayer.app.ui.parts.AccentChoice
import org.junit.Assert.assertEquals
import org.junit.Test

/** (Apart from GlassColorsTest, which tools/dev/check.sh runs without Android's libraries.) */
class AccentTest {
    /** The same default on every platform: the app icon's color. */
    @Test fun theDefaultIsPurple() = assertEquals("Purple", AccentChoice.Default.name)
}

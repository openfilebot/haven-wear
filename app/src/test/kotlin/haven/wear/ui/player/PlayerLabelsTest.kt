package haven.wear.ui.player

import androidx.media3.common.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PlayerLabelsTest {
    @Test
    fun playbackModesHaveDistinctSpokenLabels() {
        assertEquals("Repeat off", repeatLabel(Player.REPEAT_MODE_OFF))
        assertEquals("Repeat one", repeatLabel(Player.REPEAT_MODE_ONE))
        assertEquals("Repeat all", repeatLabel(Player.REPEAT_MODE_ALL))
        assertEquals("Shuffle off", shuffleLabel(false))
        assertEquals("Shuffle on", shuffleLabel(true))
    }

    @Test
    fun clockSupportsShortSongsAndLongAlbums() {
        assertEquals("0:00 / 2:05", playbackClock(-1, 125_000))
        assertEquals("1:02:03 / 2:00:00", playbackClock(3_723_000, 7_200_000))
    }
}

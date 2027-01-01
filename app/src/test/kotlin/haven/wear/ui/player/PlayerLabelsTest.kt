package haven.wear.ui.player

import androidx.media3.common.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PlayerLabelsTest {
    @Test
    fun playlistPositionsStayDistinctEvenForRepeatedTitlesAndMissingArtists() {
        assertEquals("Up next", queueHeading(false))
        assertEquals("Queue · Shuffle on", queueHeading(true))
        assertEquals("1/90 · Sample", queueDetail(0, 90, false, "Sample"))
        assertEquals("2/90 · Current", queueDetail(1, 90, true, "Sample"))
        assertEquals("90/90", queueDetail(89, 90, false, " "))
    }

    @Test
    fun chapterActionAlwaysHasReadableText() {
        assertEquals("Chapter 2 of 8", nowPlayingChapter(1, 8, " "))
        assertEquals("3/8 · Interlude", nowPlayingChapter(2, 8, "Interlude"))
    }

    @Test
    fun currentChapterRetainsTheSeekTargetEvenWhenPaused() {
        assertEquals("0:00 · Current", chapterDetail(0, true))
        assertEquals("1:02:03 · Current", chapterDetail(3_723_000, true))
        assertEquals("1:30", chapterDetail(90_000, false))
    }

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

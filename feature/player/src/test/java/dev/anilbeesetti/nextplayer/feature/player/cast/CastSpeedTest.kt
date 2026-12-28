package dev.anilbeesetti.nextplayer.feature.player.cast

import org.junit.Assert.assertEquals
import org.junit.Test

class CastSpeedTest {
    @Test
    fun receiverPlaysUpToTwiceAsFastByItself() {
        assertEquals(
            CastSpeed(
                1.5f,
                1.0,
                1.5,
                transcoded = false,
            ),
            castSpeed(
                1.5f,
                true,
                false,
            ),
        )
        assertEquals(
            CastSpeed(
                0.5f,
                1.0,
                0.5,
                transcoded = false,
            ),
            castSpeed(
                0.25f,
                true,
                false,
            ),
        )
    }

    @Test
    fun fasterSpeedsUseASpedUpStreamAtTheReceiversTopRate() {
        assertEquals(
            CastSpeed(
                3f,
                1.5,
                2.0,
                transcoded = true,
            ),
            castSpeed(
                3f,
                true,
                false,
            ),
        )
        assertEquals(
            CastSpeed(
                4f,
                2.0,
                2.0,
                transcoded = true,
            ),
            castSpeed(
                8f,
                true,
                false,
            ),
        )
    }

    @Test
    fun filesThePhoneCannotReEncodeStopAtTwice() {
        assertEquals(
            CastSpeed(
                2f,
                1.0,
                2.0,
                transcoded = false,
            ),
            castSpeed(
                4f,
                false,
                false,
            ),
        )
    }

    @Test
    fun reEncodedFilesKeepTheirStreamAtNormalSpeeds() {
        assertEquals(
            CastSpeed(
                1f,
                1.0,
                1.0,
                transcoded = true,
            ),
            castSpeed(
                1f,
                true,
                true,
            ),
        )
    }
}

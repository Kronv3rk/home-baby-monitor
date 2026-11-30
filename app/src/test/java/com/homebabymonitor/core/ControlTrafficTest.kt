package com.homebabymonitor.core

import org.junit.Assert.*
import org.junit.Test

class ControlTrafficTest {
    @Test fun periodicReportsDoNotFillAnAlreadyBusyChannel() {
        for (message in listOf("RX_HEALTH:300:0:20:0", "RX_CAPS:62208000", "RX_CODECS:H264=62208000",
            "RX_PROFILES:H264=HD", "BATTERY:80:0", "QUALITY_STATUS:AUTO:HD",
            "MUSIC_STATE:OFF:0:20", "MIC_CAPTURE:ON", "NIGHT_EFFECT:OFF:0", "PING")) {
            assertTrue(message, ControlTraffic.canSend(message, 0, message.length))
            assertFalse(message, ControlTraffic.canSend(message, 1024, message.length))
        }
    }

    @Test fun commandsHaveReservedSpaceButCannotGrowQueueWithoutBound() {
        for (message in listOf("MUSIC:OFF:10:20", "TORCH:0", "MODE:AUDIO", "CAMERA_FAULT", "SOUND")) {
            assertTrue(message, ControlTraffic.canSend(message, 1024, message.length))
            assertFalse(message, ControlTraffic.canSend(message, 8192, message.length))
        }
    }

    @Test fun feedbackChannelAcceptsOnlyValidReceptionHealth() {
        assertTrue(ControlTraffic.isFeedback("RX_HEALTH:300:0:20:0"))
        assertFalse(ControlTraffic.isFeedback("RX_HEALTH:999999:0:20:0"))
        assertFalse(ControlTraffic.isFeedback("MUSIC:OFF:10:20"))
        assertFalse(ControlTraffic.isFeedback("PING"))
    }

    @Test fun boundsIncludeNewMessageAndRejectInvalidSizes() {
        assertFalse(ControlTraffic.canSend("TORCH:0", 8190, 7))
        assertFalse(ControlTraffic.canSend("TORCH:0", -1, 7))
        assertFalse(ControlTraffic.canSend("TORCH:0", 0, 2049))
        assertFalse(ControlTraffic.canSend("TORCH:0", Long.MAX_VALUE, 7))
    }
}

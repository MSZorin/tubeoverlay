package dev.tubeoverlay.overlay;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OverlayControllerTest {
    @Test
    void formatTimeUsesMinutesAndSecondsBelowOneHour() {
        assertEquals("0:00", OverlayController.formatTime(0L));
        assertEquals("0:00", OverlayController.formatTime(-5000L));
        assertEquals("0:00", OverlayController.formatTime(999L));
        assertEquals("0:01", OverlayController.formatTime(1000L));
        assertEquals("1:01", OverlayController.formatTime(61_000L));
        assertEquals("59:59", OverlayController.formatTime(3_599_000L));
        assertEquals("48:15", OverlayController.formatTime(2_895_999L));
    }

    @Test
    void formatTimeAddsHoursForLongVideos() {
        assertEquals("1:00:00", OverlayController.formatTime(3_600_000L));
        assertEquals("1:01:01", OverlayController.formatTime(3_661_000L));
        assertEquals("12:34:56", OverlayController.formatTime(45_296_000L));
    }
}

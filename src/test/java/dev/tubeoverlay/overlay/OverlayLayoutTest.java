package dev.tubeoverlay.overlay;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OverlayLayoutTest {
    private static final double EPSILON = 1.0e-9;

    @Test
    void defaultLayoutIsTopRightQuarter() {
        OverlayLayout layout = new OverlayLayout(0.5, 0.0, 0.5, 0.5);
        OverlayLayout.Rect rect = layout.resolve(960, 540);
        assertEquals(480, rect.x());
        assertEquals(0, rect.y());
        assertEquals(480, rect.w());
        assertEquals(270, rect.h());
    }

    @Test
    void normalizedClampsPositionAndSize() {
        OverlayLayout layout = new OverlayLayout(-1.0, 2.0, 2.0, 0.6).normalized();
        assertEquals(0.0, layout.x(), EPSILON);
        assertEquals(0.4, layout.y(), EPSILON);
        assertEquals(1.0, layout.w(), EPSILON);
        assertEquals(0.6, layout.h(), EPSILON);

        OverlayLayout tiny = new OverlayLayout(2.0, 2.0, 0.001, 0.001).normalized();
        assertEquals(OverlayLayout.MIN_FRACTION, tiny.w(), EPSILON);
        assertEquals(OverlayLayout.MIN_FRACTION, tiny.h(), EPSILON);
        assertEquals(1.0 - OverlayLayout.MIN_FRACTION, tiny.x(), EPSILON);
        assertEquals(1.0 - OverlayLayout.MIN_FRACTION, tiny.y(), EPSILON);
    }

    @Test
    void normalizedTreatsNaNAndInfinityAsBounds() {
        OverlayLayout nan = new OverlayLayout(Double.NaN, Double.NaN, Double.NaN, Double.NaN).normalized();
        assertEquals(0.0, nan.x(), EPSILON);
        assertEquals(0.0, nan.y(), EPSILON);
        assertEquals(OverlayLayout.MIN_FRACTION, nan.w(), EPSILON);
        assertEquals(OverlayLayout.MIN_FRACTION, nan.h(), EPSILON);

        OverlayLayout infinite = new OverlayLayout(Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 0.5, 0.5).normalized();
        assertEquals(0.5, infinite.x(), EPSILON);
        assertEquals(0.0, infinite.y(), EPSILON);
    }

    @Test
    void resolveEnforcesMinimumPixelSize() {
        OverlayLayout.Rect rect = new OverlayLayout(0.0, 0.0, 0.05, 0.05).resolve(1000, 600);
        assertEquals(OverlayLayout.MIN_PIXEL_WIDTH, rect.w());
        assertEquals(OverlayLayout.MIN_PIXEL_HEIGHT, rect.h());

        OverlayLayout.Rect large = new OverlayLayout(0.0, 0.0, 1.0, 1.0).resolve(1000, 600);
        assertEquals(1000, large.w());
        assertEquals(600, large.h());
    }

    @Test
    void resolveFitsTinyScreens() {
        OverlayLayout.Rect rect = new OverlayLayout(0.5, 0.5, 0.5, 0.5).resolve(100, 80);
        assertEquals(0, rect.x());
        assertEquals(0, rect.y());
        assertEquals(100, rect.w());
        assertEquals(80, rect.h());
    }

    @Test
    void fromRectRoundTripsThroughResolve() {
        OverlayLayout.Rect original = new OverlayLayout.Rect(480, 0, 480, 270);
        OverlayLayout layout = OverlayLayout.fromRect(original, 960, 540);
        assertEquals(new OverlayLayout(0.5, 0.0, 0.5, 0.5), layout);
        assertEquals(original, layout.resolve(960, 540));
    }

    @Test
    void clampRectKeepsRectInsideScreenAndHonorsMinimums() {
        OverlayLayout.Rect negative = OverlayLayout.clampRect(-50, -50, 300, 200, 960, 540);
        assertEquals(new OverlayLayout.Rect(0, 0, 300, 200), negative);

        OverlayLayout.Rect bottomRight = OverlayLayout.clampRect(900, 500, 300, 200, 960, 540);
        assertEquals(new OverlayLayout.Rect(660, 340, 300, 200), bottomRight);

        OverlayLayout.Rect tooSmall = OverlayLayout.clampRect(10, 10, 10, 10, 960, 540);
        assertEquals(OverlayLayout.MIN_PIXEL_WIDTH, tooSmall.w());
        assertEquals(OverlayLayout.MIN_PIXEL_HEIGHT, tooSmall.h());

        OverlayLayout.Rect oversized = OverlayLayout.clampRect(10, 10, 5000, 5000, 960, 540);
        assertEquals(new OverlayLayout.Rect(0, 0, 960, 540), oversized);
    }

    @Test
    void rectContainsUsesExclusiveRightAndBottomEdges() {
        OverlayLayout.Rect rect = new OverlayLayout.Rect(10, 20, 30, 40);
        assertEquals(40, rect.right());
        assertEquals(60, rect.bottom());
        assertTrue(rect.contains(10, 20));
        assertTrue(rect.contains(39.99, 59.99));
        assertFalse(rect.contains(40, 30));
        assertFalse(rect.contains(20, 60));
        assertFalse(rect.contains(9.99, 20));
    }
}

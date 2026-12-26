package dev.tubeoverlay.screen;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SearchScreenTest {
    private static final int PANEL_X = 100;
    private static final int PANEL_WIDTH = 400;
    private static final int ROWS_TOP = 92;
    private static final int ROWS_BOTTOM = 300;

    private static int indexAt(double x, double y, double scroll, int count) {
        return SearchScreen.rowIndexAt(x, y, PANEL_X, PANEL_WIDTH, ROWS_TOP, ROWS_BOTTOM, scroll, count);
    }

    @Test
    void rowsMapToTheirOwnIndex() {
        assertEquals(0, indexAt(200, ROWS_TOP, 0, 10));
        assertEquals(0, indexAt(200, ROWS_TOP + 47, 0, 10));
        assertEquals(1, indexAt(200, ROWS_TOP + 48, 0, 10));
        assertEquals(4, indexAt(200, ROWS_BOTTOM - 1, 0, 10));
    }

    @Test
    void scrollingMovesTheMapping() {
        assertEquals(1, indexAt(200, ROWS_TOP, 48, 10));
        assertEquals(1, indexAt(200, ROWS_TOP + 10, 60, 10));
        assertEquals(2, indexAt(200, ROWS_TOP + 10, 100, 10));
    }

    @Test
    void clicksOutsideTheRowsAreRejected() {
        assertEquals(-1, indexAt(200, ROWS_TOP - 1, 0, 10));
        assertEquals(-1, indexAt(200, ROWS_BOTTOM, 0, 10));
        assertEquals(-1, indexAt(PANEL_X + 1, ROWS_TOP + 10, 0, 10));
        assertEquals(-1, indexAt(PANEL_X + PANEL_WIDTH, ROWS_TOP + 10, 0, 10));
        assertEquals(-1, indexAt(200, ROWS_TOP + 10, 0, 0));
    }

    @Test
    void clicksPastTheLastResultAreRejected() {
        assertEquals(-1, indexAt(200, ROWS_TOP + 3 * 48 + 10, 0, 2));
    }

    @Test
    void bannerCoversOnlyTheBottomFourteenPixelsAndOnlyWhenVisible() {
        assertTrue(SearchScreen.isOverBanner(ROWS_BOTTOM - 14, ROWS_BOTTOM, true));
        assertTrue(SearchScreen.isOverBanner(ROWS_BOTTOM - 1, ROWS_BOTTOM, true));
        assertFalse(SearchScreen.isOverBanner(ROWS_BOTTOM - 15, ROWS_BOTTOM, true));
        assertFalse(SearchScreen.isOverBanner(ROWS_BOTTOM, ROWS_BOTTOM, true));
        assertFalse(SearchScreen.isOverBanner(ROWS_BOTTOM - 5, ROWS_BOTTOM, false));
    }
}

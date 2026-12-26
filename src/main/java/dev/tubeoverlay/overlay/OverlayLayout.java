package dev.tubeoverlay.overlay;

/**
 * Normalized overlay rectangle. Coordinates and sizes are fractions of the GUI size,
 * so the layout survives resolution and GUI scale changes.
 */
public record OverlayLayout(double x, double y, double w, double h) {
    public static final double MIN_FRACTION = 0.05;
    public static final int MIN_PIXEL_WIDTH = 190;
    public static final int MIN_PIXEL_HEIGHT = 125;

    public OverlayLayout normalized() {
        double nw = clamp(w, MIN_FRACTION, 1.0);
        double nh = clamp(h, MIN_FRACTION, 1.0);
        double nx = clamp(x, 0.0, 1.0 - nw);
        double ny = clamp(y, 0.0, 1.0 - nh);
        return new OverlayLayout(nx, ny, nw, nh);
    }

    public Rect resolve(int screenWidth, int screenHeight) {
        OverlayLayout n = normalized();
        int sw = Math.max(1, screenWidth);
        int sh = Math.max(1, screenHeight);
        int minW = Math.min(MIN_PIXEL_WIDTH, sw);
        int minH = Math.min(MIN_PIXEL_HEIGHT, sh);
        int pw = clamp((int) Math.round(n.w * sw), minW, sw);
        int ph = clamp((int) Math.round(n.h * sh), minH, sh);
        int px = clamp((int) Math.round(n.x * sw), 0, sw - pw);
        int py = clamp((int) Math.round(n.y * sh), 0, sh - ph);
        return new Rect(px, py, pw, ph);
    }

    public static OverlayLayout fromRect(Rect rect, int screenWidth, int screenHeight) {
        int sw = Math.max(1, screenWidth);
        int sh = Math.max(1, screenHeight);
        return new OverlayLayout(
                rect.x() / (double) sw,
                rect.y() / (double) sh,
                rect.w() / (double) sw,
                rect.h() / (double) sh
        ).normalized();
    }

    public static Rect clampRect(int x, int y, int w, int h, int screenWidth, int screenHeight) {
        int sw = Math.max(1, screenWidth);
        int sh = Math.max(1, screenHeight);
        int minW = Math.min(MIN_PIXEL_WIDTH, sw);
        int minH = Math.min(MIN_PIXEL_HEIGHT, sh);
        int cw = clamp(w, minW, sw);
        int ch = clamp(h, minH, sh);
        int cx = clamp(x, 0, sw - cw);
        int cy = clamp(y, 0, sh - ch);
        return new Rect(cx, cy, cw, ch);
    }

    public static double clamp(double value, double min, double max) {
        if (Double.isNaN(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }

    public static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    public record Rect(int x, int y, int w, int h) {
        public int right() {
            return x + w;
        }

        public int bottom() {
            return y + h;
        }

        public boolean contains(double px, double py) {
            return px >= x && px < right() && py >= y && py < bottom();
        }
    }
}

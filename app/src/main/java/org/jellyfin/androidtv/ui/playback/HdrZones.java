package org.jellyfin.androidtv.ui.playback;

/**
 * Turns the reduced picture that Amlogic decoders keep inside each 4K HDR buffer into 32 x 18 SDR colors.
 * The picture is a quarter of the film in each direction: 8 bit, limited range, BT.2020 with the PQ curve,
 * all luma rows followed by rows of alternating U and V. PQ and BT.2020 follow ITU-R BT.2100.
 */
final class HdrZones {
    static final int WIDTH = 32;
    static final int HEIGHT = 18;
    static final int COUNT = WIDTH * HEIGHT;
    private static final int SAMPLES = 4;
    private static final int ROWS = HEIGHT * SAMPLES;
    /** Brightness of ordinary white in HDR films, ITU-R BT.2408. */
    private static final float WHITE_NITS = 203;
    private static final float PEAK_NITS = 1000;

    private static final float[] LINEAR = new float[1024];
    private static final int[] SRGB = new int[1025];

    static {
        for (int i = 0; i < LINEAR.length; i++) {
            double p = Math.pow(i / (LINEAR.length - 1.0), 1 / 78.84375);
            LINEAR[i] = (float) (10000 * Math.pow(Math.max(0, p - 0.8359375) / (18.8515625 - 18.6875 * p), 1 / 0.1593017578125) / WHITE_NITS);
        }
        for (int i = 0; i < SRGB.length; i++) {
            double v = i / (SRGB.length - 1.0);
            SRGB[i] = (int) Math.round(255 * (v <= 0.0031308 ? v * 12.92 : 1.055 * Math.pow(v, 1 / 2.4) - 0.055));
        }
    }

    final int width;
    final int height;
    /** Where the needed rows start: first luma, then the matching chroma rows. */
    final int[] offsets = new int[ROWS * 2];

    HdrZones(int filmWidth, int filmHeight) {
        width = filmWidth / 4;
        height = filmHeight / 4;
        if (width < WIDTH * SAMPLES || height < ROWS) throw new IllegalArgumentException("Picture too small");
        int stride = align(width);
        for (int row = 0; row < ROWS; row++) {
            int y = (2 * row + 1) * height / (2 * ROWS);
            offsets[row] = y * stride;
            offsets[ROWS + row] = (align(height) + y / 2) * stride;
        }
    }

    int rowLength() {
        return align(width);
    }

    int byteCount() {
        return offsets.length * rowLength();
    }

    private static int align(int value) {
        return (value + 63) / 64 * 64;
    }

    void reduce(byte[] rows, int[] colors) {
        if (rows.length < byteCount() || colors.length != COUNT) throw new IllegalArgumentException();
        int stride = rowLength();
        for (int zone = 0; zone < COUNT; zone++) {
            int left = zone % WIDTH * SAMPLES;
            int top = zone / WIDTH * SAMPLES;
            int r = 0, g = 0, b = 0;
            for (int row = top; row < top + SAMPLES; row++) {
                for (int column = left; column < left + SAMPLES; column++) {
                    int x = (2 * column + 1) * width / (2 * WIDTH * SAMPLES);
                    int chroma = (ROWS + row) * stride + x / 2 * 2;
                    float y = ((rows[row * stride + x] & 255) - 16) / 219f;
                    float u = ((rows[chroma] & 255) - 128) / 224f;
                    float v = ((rows[chroma + 1] & 255) - 128) / 224f;
                    float red = linear(y + 1.4746f * v);
                    float green = linear(y - 0.16455f * u - 0.57135f * v);
                    float blue = linear(y + 1.8814f * u);
                    // Scale all three by the brightest one, so bright colors keep their hue.
                    float scale = compress(Math.max(red, Math.max(green, blue)));
                    // Average display values, like the lights app does for ordinary video.
                    r += srgb(scale * (1.6605f * red - 0.5876f * green - 0.0728f * blue));
                    g += srgb(scale * (-0.1246f * red + 1.1329f * green - 0.0083f * blue));
                    b += srgb(scale * (-0.0182f * red - 0.1006f * green + 1.1187f * blue));
                }
            }
            int n = SAMPLES * SAMPLES;
            colors[zone] = r / n << 16 | g / n << 8 | b / n;
        }
    }

    private static float linear(float signal) {
        return LINEAR[Math.max(0, Math.min(LINEAR.length - 1, Math.round(signal * (LINEAR.length - 1))))];
    }

    /** Extended Reinhard curve: 1000 nits becomes full brightness and dark parts stay as they are. */
    private static float compress(float peak) {
        float limit = PEAK_NITS / WHITE_NITS;
        return (1 + peak / (limit * limit)) / (1 + peak);
    }

    private static int srgb(float value) {
        return SRGB[Math.max(0, Math.min(SRGB.length - 1, Math.round(value * (SRGB.length - 1))))];
    }
}

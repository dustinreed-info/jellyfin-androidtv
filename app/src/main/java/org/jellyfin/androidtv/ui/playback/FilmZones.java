package org.jellyfin.androidtv.ui.playback;

/**
 * Turns the reduced picture that Amlogic decoders keep inside each HEVC, VP9 and AV1 buffer into 32 x 18 SDR colors.
 * The picture is a quarter of the film in each direction: 8 bit, limited range, with the colors of the film,
 * all luma rows followed by rows of alternating U and V. PQ and BT.2020 follow ITU-R BT.2100.
 * HDR becomes ordinary video with the curve of ITU-R BT.2390, so both light the lamps alike.
 */
final class FilmZones {
    /** How the film stores its colors. HLG is made to look right as ordinary video, so it needs no curve of its own. */
    enum Colors {
        BT601(0.299f, 0.114f, false),
        BT709(0.2126f, 0.0722f, false),
        BT2020(0.2627f, 0.0593f, false),
        PQ(0.2627f, 0.0593f, true);

        final float redV, greenU, greenV, blueU;
        final boolean pq;

        Colors(float kr, float kb, boolean pq) {
            redV = 2 * (1 - kr);
            blueU = 2 * (1 - kb);
            greenU = -blueU * kb / (1 - kr - kb);
            greenV = -redV * kr / (1 - kr - kb);
            this.pq = pq;
        }
    }

    static final int WIDTH = 32;
    static final int HEIGHT = 18;
    static final int COUNT = WIDTH * HEIGHT;
    private static final int SAMPLES = 4;
    private static final int ROWS = HEIGHT * SAMPLES;
    /** Brightness of white in ordinary films. Brighter parts of HDR films are compressed to fit below it. */
    private static final double WHITE_NITS = 100;
    private static final double PEAK_NITS = 1000;

    /** Light for each PQ signal, 1 is white. */
    private static final float[] LINEAR = new float[1024];
    /** What the compressed light is divided by the original light, for each PQ signal. */
    private static final float[] SCALE = new float[LINEAR.length];
    /** Signal for each square root of light, which has enough steps for dark parts. */
    private static final int[] DISPLAY = new int[1025];

    static {
        double peak = pq(PEAK_NITS);
        double white = pq(WHITE_NITS) / peak;
        double knee = 1.5 * white - 0.5;
        for (int i = 0; i < LINEAR.length; i++) {
            double signal = i / (LINEAR.length - 1.0);
            double nits = nits(signal);
            LINEAR[i] = (float) (nits / WHITE_NITS);
            double e = Math.min(1, signal / peak);
            double t = (e - knee) / (1 - knee);
            double fitted = e <= knee ? e : (2 * t * t * t - 3 * t * t + 1) * knee + (t * t * t - 2 * t * t + t) * (1 - knee) + (3 * t * t - 2 * t * t * t) * white;
            SCALE[i] = nits > 0 ? (float) (nits(fitted * peak) / nits) : 1;
        }
        for (int i = 0; i < DISPLAY.length; i++) {
            double root = i / (DISPLAY.length - 1.0);
            // Films are made for the BT.1886 curve of ordinary TVs
            DISPLAY[i] = (int) Math.round(255 * Math.pow(root * root, 1 / 2.4));
        }
    }

    private static double pq(double nits) {
        double p = Math.pow(nits / 10000, 0.1593017578125);
        return Math.pow((0.8359375 + 18.8515625 * p) / (1 + 18.6875 * p), 78.84375);
    }

    private static double nits(double signal) {
        double p = Math.pow(signal, 1 / 78.84375);
        return 10000 * Math.pow(Math.max(0, p - 0.8359375) / (18.8515625 - 18.6875 * p), 1 / 0.1593017578125);
    }

    final int width;
    final int height;
    /** Where the needed rows start: first luma, then the matching chroma rows. */
    final int[] offsets = new int[ROWS * 2];

    static boolean fits(int filmWidth, int filmHeight) {
        return filmWidth / 4 >= WIDTH * SAMPLES && filmHeight / 4 >= ROWS;
    }

    FilmZones(int filmWidth, int filmHeight) {
        if (!fits(filmWidth, filmHeight)) throw new IllegalArgumentException("Picture too small");
        width = filmWidth / 4;
        height = filmHeight / 4;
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

    void reduce(byte[] rows, Colors film, int[] colors) {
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
                    float red = y + film.redV * v;
                    float green = y + film.greenU * u + film.greenV * v;
                    float blue = y + film.blueU * u;
                    if (!film.pq) {
                        r += display(red);
                        g += display(green);
                        b += display(blue);
                        continue;
                    }
                    // Scale all three by the brightest one, so bright colors keep their hue.
                    float scale = SCALE[index(Math.max(red, Math.max(green, blue)))];
                    red = LINEAR[index(red)];
                    green = LINEAR[index(green)];
                    blue = LINEAR[index(blue)];
                    // Average display values, like the lights app does for ordinary video.
                    r += signal(scale * (1.6605f * red - 0.5876f * green - 0.0728f * blue));
                    g += signal(scale * (-0.1246f * red + 1.1329f * green - 0.0083f * blue));
                    b += signal(scale * (-0.0182f * red - 0.1006f * green + 1.1187f * blue));
                }
            }
            int n = SAMPLES * SAMPLES;
            colors[zone] = r / n << 16 | g / n << 8 | b / n;
        }
    }

    private static int display(float signal) {
        return Math.max(0, Math.min(255, Math.round(signal * 255)));
    }

    private static int index(float signal) {
        return Math.max(0, Math.min(LINEAR.length - 1, Math.round(signal * (LINEAR.length - 1))));
    }

    private static int signal(float light) {
        if (light <= 0) return 0;
        return DISPLAY[Math.min(DISPLAY.length - 1, Math.round((float) Math.sqrt(light) * (DISPLAY.length - 1)))];
    }
}

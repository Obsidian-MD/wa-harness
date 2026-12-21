package com.wa.mods.inspector;

/** HSV, HSL and RGB conversions for the color picker. */
final class ColorMath {
    private ColorMath() {}

    static int clamp(int v, int a, int b) {
        return Math.min(b, Math.max(a, v));
    }

    static float clampf(float v, float a, float b) {
        return Math.min(b, Math.max(a, v));
    }

    /** h in [0,360), s,v in [0,1] -> int[3] rgb 0..255. */
    static int[] hsvToRgb(float h, float s, float v) {
        float[] out = new float[3];
        for (int i = 0; i < 3; i++) {
            int n = new int[]{5, 3, 1}[i];
            float k = (n + h / 60f) % 6f;
            out[i] = v - v * s * Math.max(0f, Math.min(Math.min(k, 4 - k), 1f));
        }
        return new int[]{Math.round(out[0] * 255), Math.round(out[1] * 255), Math.round(out[2] * 255)};
    }

    /** h in [0,360), s,l in [0,1] -> int[3] rgb 0..255 */
    static int[] hslToRgb(float h, float s, float l) {
        float a = s * Math.min(l, 1 - l);
        int[] out = new int[3];
        int[] ns = {0, 8, 4};
        for (int i = 0; i < 3; i++) {
            float k = (ns[i] + h / 30f) % 12f;
            float f = l - a * Math.max(-1f, Math.min(Math.min(k - 3, 9 - k), 1f));
            out[i] = Math.round(f * 255);
        }
        return out;
    }

    /** r,g,b 0..255 -> float[3] {h, s[0,1], l[0,1]} */
    static float[] rgbToHsl(int r, int g, int b) {
        float[] hsv = rgbToHsv(r, g, b);
        float v = hsv[2], l = v * (1 - hsv[1] / 2f);
        float s = (l == 0 || l == 1) ? 0 : (v - l) / Math.min(l, 1 - l);
        return new float[]{hsv[0], s, l};
    }

    /** r,g,b 0..255 -> float[3] {h[0,360), s[0,1], v[0,1]}. */
    static float[] rgbToHsv(int r, int g, int b) {
        float rf = r / 255f, gf = g / 255f, bf = b / 255f;
        float M = Math.max(rf, Math.max(gf, bf)), m = Math.min(rf, Math.min(gf, bf)), d = M - m;
        float h = 0;
        if (d != 0) {
            if (M == rf) h = ((gf - bf) / d) % 6f;
            else if (M == gf) h = (bf - rf) / d + 2f;
            else h = (rf - gf) / d + 4f;
            h *= 60f;
            if (h < 0) h += 360f;
        }
        return new float[]{h, M == 0 ? 0 : d / M, M};
    }
}

package com.wa.mods.inspector;

import android.graphics.Path;
import android.graphics.RectF;

import java.util.ArrayList;
import java.util.List;

/**
 * Minimal SVG path-data parser into an {@link android.graphics.Path}, enough for Material icon glyphs:
 * M/L/H/V/C/S/Q/T/Z and elliptical arcs A, in absolute and relative forms. Coordinates are in the 24x24
 * icon viewport; the caller scales the Path.
 */
final class SvgPath {
    private SvgPath() {}

    static Path parse(String d) {
        Path path = new Path();
        List<float[]> tokens = tokenize(d);
        float cx = 0, cy = 0, startX = 0, startY = 0;
        float lastCtrlX = 0, lastCtrlY = 0;
        char prevCmd = 0;
        for (float[] t : tokens) {
            char cmd = (char) t[0];
            boolean rel = Character.isLowerCase(cmd);
            char u = Character.toUpperCase(cmd);
            float[] a = new float[t.length - 1];
            System.arraycopy(t, 1, a, 0, a.length);
            switch (u) {
                case 'M':
                    cx = rel ? cx + a[0] : a[0];
                    cy = rel ? cy + a[1] : a[1];
                    path.moveTo(cx, cy);
                    startX = cx; startY = cy;
                    for (int i = 2; i + 1 < a.length; i += 2) {
                        cx = rel ? cx + a[i] : a[i];
                        cy = rel ? cy + a[i + 1] : a[i + 1];
                        path.lineTo(cx, cy);
                    }
                    break;
                case 'L':
                    for (int i = 0; i + 1 < a.length; i += 2) {
                        cx = rel ? cx + a[i] : a[i];
                        cy = rel ? cy + a[i + 1] : a[i + 1];
                        path.lineTo(cx, cy);
                    }
                    break;
                case 'H':
                    for (float x : a) { cx = rel ? cx + x : x; path.lineTo(cx, cy); }
                    break;
                case 'V':
                    for (float y : a) { cy = rel ? cy + y : y; path.lineTo(cx, cy); }
                    break;
                case 'C':
                    for (int i = 0; i + 5 < a.length; i += 6) {
                        float x1 = rel ? cx + a[i] : a[i], y1 = rel ? cy + a[i + 1] : a[i + 1];
                        float x2 = rel ? cx + a[i + 2] : a[i + 2], y2 = rel ? cy + a[i + 3] : a[i + 3];
                        float x = rel ? cx + a[i + 4] : a[i + 4], y = rel ? cy + a[i + 5] : a[i + 5];
                        path.cubicTo(x1, y1, x2, y2, x, y);
                        lastCtrlX = x2; lastCtrlY = y2; cx = x; cy = y;
                    }
                    break;
                case 'S':
                    for (int i = 0; i + 3 < a.length; i += 4) {
                        float x1 = (u == Character.toUpperCase(prevCmd) && (prevCmd == 'C' || prevCmd == 'S' || prevCmd == 'c' || prevCmd == 's')) ? 2 * cx - lastCtrlX : cx;
                        float y1 = (prevCmd == 'C' || prevCmd == 'S' || prevCmd == 'c' || prevCmd == 's') ? 2 * cy - lastCtrlY : cy;
                        float x2 = rel ? cx + a[i] : a[i], y2 = rel ? cy + a[i + 1] : a[i + 1];
                        float x = rel ? cx + a[i + 2] : a[i + 2], y = rel ? cy + a[i + 3] : a[i + 3];
                        path.cubicTo(x1, y1, x2, y2, x, y);
                        lastCtrlX = x2; lastCtrlY = y2; cx = x; cy = y;
                    }
                    break;
                case 'Q':
                    for (int i = 0; i + 3 < a.length; i += 4) {
                        float x1 = rel ? cx + a[i] : a[i], y1 = rel ? cy + a[i + 1] : a[i + 1];
                        float x = rel ? cx + a[i + 2] : a[i + 2], y = rel ? cy + a[i + 3] : a[i + 3];
                        path.quadTo(x1, y1, x, y);
                        lastCtrlX = x1; lastCtrlY = y1; cx = x; cy = y;
                    }
                    break;
                case 'A':
                    for (int i = 0; i + 6 < a.length; i += 7) {
                        float rx = a[i], ry = a[i + 1], rot = a[i + 2];
                        boolean large = a[i + 3] != 0, sweep = a[i + 4] != 0;
                        float x = rel ? cx + a[i + 5] : a[i + 5], y = rel ? cy + a[i + 6] : a[i + 6];
                        arc(path, cx, cy, x, y, rx, ry, rot, large, sweep);
                        cx = x; cy = y;
                    }
                    break;
                case 'Z':
                    path.close();
                    cx = startX; cy = startY;
                    break;
                default:
                    break;
            }
            prevCmd = cmd;
        }
        return path;
    }

    /** Endpoint-parameterization arc -> center, then approximate with Path.arcTo. */
    private static void arc(Path path, float x0, float y0, float x, float y,
                            float rx, float ry, float rotDeg, boolean large, boolean sweep) {
        if (rx == 0 || ry == 0) { path.lineTo(x, y); return; }
        rx = Math.abs(rx); ry = Math.abs(ry);
        double phi = Math.toRadians(rotDeg % 360);
        double cosPhi = Math.cos(phi), sinPhi = Math.sin(phi);
        double dx = (x0 - x) / 2.0, dy = (y0 - y) / 2.0;
        double x1p = cosPhi * dx + sinPhi * dy;
        double y1p = -sinPhi * dx + cosPhi * dy;
        double rx2 = rx * rx, ry2 = ry * ry, x1p2 = x1p * x1p, y1p2 = y1p * y1p;
        double lambda = x1p2 / rx2 + y1p2 / ry2;
        if (lambda > 1) { double s = Math.sqrt(lambda); rx *= s; ry *= s; rx2 = rx * rx; ry2 = ry * ry; }
        double sign = (large == sweep) ? -1 : 1;
        double num = rx2 * ry2 - rx2 * y1p2 - ry2 * x1p2;
        double co = sign * Math.sqrt(Math.max(0, num) / (rx2 * y1p2 + ry2 * x1p2));
        double cxp = co * rx * y1p / ry;
        double cyp = -co * ry * x1p / rx;
        double cxc = cosPhi * cxp - sinPhi * cyp + (x0 + x) / 2.0;
        double cyc = sinPhi * cxp + cosPhi * cyp + (y0 + y) / 2.0;
        double startAng = angle(1, 0, (x1p - cxp) / rx, (y1p - cyp) / ry);
        double sweepAng = angle((x1p - cxp) / rx, (y1p - cyp) / ry, (-x1p - cxp) / rx, (-y1p - cyp) / ry);
        if (!sweep && sweepAng > 0) sweepAng -= 2 * Math.PI;
        else if (sweep && sweepAng < 0) sweepAng += 2 * Math.PI;
        RectF oval = new RectF((float) (cxc - rx), (float) (cyc - ry), (float) (cxc + rx), (float) (cyc + ry));
        path.arcTo(oval, (float) Math.toDegrees(startAng), (float) Math.toDegrees(sweepAng));
    }

    private static double angle(double ux, double uy, double vx, double vy) {
        double dot = ux * vx + uy * vy;
        double len = Math.sqrt((ux * ux + uy * uy) * (vx * vx + vy * vy));
        double a = Math.acos(Math.max(-1, Math.min(1, dot / len)));
        return (ux * vy - uy * vx < 0) ? -a : a;
    }

    private static List<float[]> tokenize(String d) {
        List<float[]> out = new ArrayList<>();
        List<Float> nums = new ArrayList<>();
        char cmd = 0;
        int i = 0, n = d.length();
        while (i < n) {
            char c = d.charAt(i);
            if (Character.isLetter(c)) {
                if (cmd != 0) out.add(pack(cmd, nums));
                cmd = c; nums.clear(); i++;
            } else if (c == '-' || c == '.' || Character.isDigit(c)) {
                int j = i;
                boolean dot = false, exp = false;
                if (d.charAt(j) == '-' || d.charAt(j) == '+') j++;
                while (j < n) {
                    char cj = d.charAt(j);
                    if (Character.isDigit(cj)) j++;
                    else if (cj == '.' && !dot && !exp) { dot = true; j++; }
                    else if ((cj == 'e' || cj == 'E') && !exp) { exp = true; j++; if (j < n && (d.charAt(j) == '-' || d.charAt(j) == '+')) j++; }
                    else break;
                }
                nums.add(Float.parseFloat(d.substring(i, j)));
                i = j;
            } else {
                i++;
            }
        }
        if (cmd != 0) out.add(pack(cmd, nums));
        return out;
    }

    private static float[] pack(char cmd, List<Float> nums) {
        float[] a = new float[nums.size() + 1];
        a[0] = cmd;
        for (int k = 0; k < nums.size(); k++) a[k + 1] = nums.get(k);
        return a;
    }
}

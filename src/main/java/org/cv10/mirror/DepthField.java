// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** The stereo field maps each output eye pixel back to the original, top-left-origin picture. */
final class DepthField {
    record Fit(int left, int top, int width, int height) {
        static Fit inside(int width, int height, int sourceW, int sourceH) {
            double scale = Math.min(width / (double)sourceW, height / (double)sourceH);
            int w = Math.min(width, Math.max(1, (int)Math.round(sourceW * scale)));
            int h = Math.min(height, Math.max(1, (int)Math.round(sourceH * scale)));
            return new Fit((width-w)/2, (height-h)/2, w, h);
        }
    }
    private final int w;
    private final Fit fit;
    private final byte[] normalized, warps;
    private final int[] owners;
    private final float[] samples = new float[1024];
    private boolean history;

    DepthField(int width, int height, Fit fit) {
        w = width; this.fit = fit;
        normalized = new byte[w * height]; warps = new byte[normalized.length*2];
        Arrays.fill(warps, (byte)128);
        owners = new int[w];
    }
    static boolean cut(byte[] previous, byte[] current, int stride, Fit fit) {
        long difference = 0;
        for (int y = 0; y < 12; y++) for (int x = 0; x < 16; x++) {
            int start = ((fit.top + (2*y+1)*fit.height/24)*stride + fit.left + (2*x+1)*fit.width/32)*4;
            for (int c = 0; c < 3; c++) difference += Math.abs((previous[start+c]&255) - (current[start+c]&255));
        }
        return difference > 12 * 16 * 3 * 52L;
    }
    void update(float[] raw, boolean reset, float alpha, float eyeShift, ByteBuffer destination) {
        int count = 0;
        for (int y = 0; y < 32; y++) for (int x = 0; x < 32; x++) {
            float value = raw[(fit.top+(2*y+1)*fit.height/64)*w + fit.left+(2*x+1)*fit.width/64];
            if (Float.isFinite(value)) samples[count++] = value;
        }
        Arrays.sort(samples, 0, count);
        float low = count == 0 ? 0 : samples[count/50];
        float high = count == 0 ? 0 : samples[count-1-count/50];
        float scale = high > low + 1e-6f ? 255f/(high-low) : 0f;
        for (int y = fit.top; y < fit.top + fit.height; y++) {
            int row = y*w, end = fit.left + fit.width;
            for (int x = fit.left; x < end; x++) {
                int i = row+x;
                int value = scale == 0 || !Float.isFinite(raw[i]) ? 128
                        : Math.min(255, Math.max(0, Math.round((raw[i]-low)*scale)));
                if (history && !reset) {
                    int old = normalized[i]&255, delta = value-old;
                    if (Math.abs(delta) < 3) value = old;
                    else if (Math.abs(delta) < 54) value = old + Math.round(delta*alpha);
                }
                normalized[i] = (byte)value;
            }
            for (int eye = 0; eye < 2; eye++) {
                Arrays.fill(owners, fit.left, end, -1);
                float offset = (eye == 0 ? 1 : -1) * eyeShift * fit.width / 127.5f;
                for (int x = fit.left; x < end; x++) {
                    int d = normalized[row+x]&255;
                    int dest = Math.max(fit.left, Math.min(end-1, x + Math.round((d-127.5f)*offset)));
                    owners[dest] = Math.max(owners[dest], d); // A nearer source covers a farther one.
                }
                int x = fit.left;
                while (x < end) {
                    if (owners[x] >= 0) { x++; continue; }
                    int first = x;
                    while (x < end && owners[x] < 0) x++;
                    int left = first > fit.left ? owners[first-1] : 255;
                    int right = x < end ? owners[x] : 255;
                    Arrays.fill(owners, first, x, Math.min(left, right));
                }
                for (x = fit.left; x < end; x++) warps[(row+x)*2+eye] = (byte)owners[x];
            }
        }
        history = true;
        destination.clear(); destination.put(warps).flip();
    }
}

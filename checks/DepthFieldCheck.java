// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import java.nio.ByteBuffer;
import java.util.Arrays;

public class DepthFieldCheck {
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static int channel(ByteBuffer map, int width, int x, int y, int eye) {
        return map.get(2 * (y * width + x) + eye) & 255;
    }
    public static void main(String[] args) {
        int width = 240, height = 140;
        DepthField.Fit fit = DepthField.Fit.inside(width, height, 1600, 900);
        require(fit.equals(new DepthField.Fit(0, 2, 240, 135)), "center wide input in an odd-sized letterbox");
        require(DepthField.Fit.inside(256, 256, 900, 1600).equals(new DepthField.Fit(56, 0, 144, 256)), "portrait fit");
        DepthField field = new DepthField(width, height, fit);
        ByteBuffer map = ByteBuffer.allocate(2 * width * height);
        float[] raw = new float[width * height];
        Arrays.fill(raw, Float.NaN);
        field.update(raw, true, 1, .01f, map);
        for (byte value : map.array()) require((value & 255) == 128, "invalid depth must be planar");
        Arrays.fill(raw, 3);
        field.update(raw, true, 1, .01f, map);
        require(channel(map, width, 119, 55, 0) == 128, "uniform output must be planar");

        // A nearer object spans x=80..159. At 1% each eye moves it two input pixels in opposite directions.
        Arrays.fill(raw, 0);
        for (int y=0; y<height; y++) Arrays.fill(raw, y*width+80, y*width+160, 1);
        field.update(raw, true, 1, .01f, map);
        require(channel(map, width, 81, 60, 0) == 0 && channel(map, width, 82, 60, 0) == 255,
                "left eye moves the foreground to the right and fills the exposed background");
        require(channel(map, width, 157, 60, 1) == 255 && channel(map, width, 158, 60, 1) == 0,
                "right eye moves the foreground to the left");
        for (int x=0; x<width; x++) require(channel(map,width,x,60,0) == channel(map,width,width-1-x,60,1),
                "symmetric source gives mirrored eye offsets");
        field.update(raw, false, .2f, 0, map);
        require(channel(map,width,80,60,0)==255 && channel(map,width,80,60,1)==255,
                "zero strength makes the two lookups identical");
        require(channel(map,width,100,0,0)==128, "padding is neutral");
        byte[] a=new byte[width*height*4], b=a.clone();
        for (int x=0; x<width; x++) b[x*4]=(byte)255;
        require(!DepthField.cut(a,b,width,fit), "letterbox bars do not trigger a cut");
        Arrays.fill(b,(byte)210);
        require(DepthField.cut(a,b,width,fit), "scene cuts reset temporal depth");
        System.out.println("Stereo depth field, eye direction, occlusion, portrait fit and cut checks passed");
    }
}

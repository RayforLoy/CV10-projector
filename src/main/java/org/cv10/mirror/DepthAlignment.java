// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.opengl.GLES20;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

/** Both eyes share these picture-space passes, independently of the pose used for the panel draw. */
final class DepthAlignment {
    static final int OUTPUT_UNIT = 3, DEPTH_UNIT = 6;
    private static final int GUIDE_UNIT = 1;
    private static final String VERTEX = """
        attribute vec2 position;
        varying highp vec2 uv;
        void main() {
            gl_Position = vec4(position, 0., 1.);
            uv = position * .5 + .5;
        }
        """;
    private static final String ALIGN = """
        #extension GL_OES_EGL_image_external : require
        precision highp float;
        varying vec2 uv;
        uniform samplerExternalOES phone;
        uniform sampler2D guide;
        uniform mat4 transform;
        uniform vec2 guideSize;
        void main() {
            vec2 st = (transform * vec4(uv.x, 1.-uv.y, 0., 1.)).xy;
            vec3 current = texture2D(phone, st).rgb;
            vec2 pos = uv * guideSize - .5;
            vec2 origin = floor(pos);
            float weightSum = 0.;
            float weightedDepth = 0.;
            for (int y = -2; y <= 2; y++) for (int x = -2; x <= 2; x++) {
                vec2 cell = clamp(origin + vec2(float(x),float(y)), vec2(0.), guideSize-1.);
                vec4 sampleValue = texture2D(guide, (cell+.5)/guideSize);
                vec2 distance = cell-pos;
                vec3 colour = sampleValue.rgb-current;
                // Gaussian sigmas are 1.5 guide texels and 0.25 in RGB.
                float weight = exp(-dot(distance,distance)/4.5 - 8.*dot(colour,colour));
                weightSum += weight;
                weightedDepth += weight * sampleValue.a;
            }
            gl_FragColor = vec4(weightedDepth / max(weightSum, 1.e-16));
        }
        """;
    private static final String WARP = """
        precision highp float;
        varying vec2 uv;
        uniform sampler2D alignedDepth, sceneMatch;
        uniform float width, eyeShift;

        float depthAt(float stepX) {
            float d = texture2D(alignedDepth, uv + vec2(stepX/width, 0.)).r;
            return clamp((255.*d-128.)/127., -1., 1.);
        }

        float nearestSurface(float best, float from, float to, float prevError, float error) {
            float span = error-prevError;
            if (prevError * error > 0. || abs(span) < .00001) return best;
            // Inside a newly exposed gap the background extends to the foreground silhouette.
            if (prevError < -.5 && error > .5 && span > 2.) return max(best, min(from,to));
            return max(best, mix(from, to, clamp(-prevError/span, 0., 1.)));
        }

        void main() {
            float match = texture2D(sceneMatch, vec2(.5)).r;
            float amplitude = width * eyeShift * match;
            if (amplitude <= 0.) { gl_FragColor = vec4(128./255.); return; }
            float radius = ceil(amplitude) + 1.;
            float stepX = -radius;
            float prev = depthAt(stepX);
            vec2 direction = vec2(amplitude,-amplitude);
            vec2 prevError = vec2(stepX) + direction*prev;
            vec2 best = vec2(-2.);
            // The input is capped at 1920 px, the grid at 480, and each eye shifts at most 1%.
            for (int sampleIndex = 0; sampleIndex < 12; sampleIndex++) {
                if (stepX >= radius) break;
                stepX += 1.;
                float d = depthAt(stepX);
                vec2 error = vec2(stepX) + direction*d;
                best.x = nearestSurface(best.x, prev, d, prevError.x, error.x);
                best.y = nearestSurface(best.y, prev, d, prevError.y, error.y);
                prevError = error;
                prev = d;
            }
            float fallback = depthAt(0.);
            if (best.x < -1.) best.x = fallback;
            if (best.y < -1.) best.y = fallback;
            vec2 field = (128. + 127.*match*best)/255.;
            gl_FragColor = vec4(field.x, 0., 0., field.y);
        }
        """;

    private final int width, height;
    private final int[] textures = new int[3], targets = new int[2];
    private int alignProgram, warpProgram, transform, eyeShift;

    DepthAlignment(int sourceWidth, int sourceHeight) {
        width = Math.max(1, (sourceWidth+3)/4);
        height = Math.max(1, (sourceHeight+3)/4);
    }

    void upload(ByteBuffer guide, int guideWidth, int guideHeight) {
        if (alignProgram == 0) initialize(guideWidth, guideHeight);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + GUIDE_UNIT);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[0]);
        GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, guideWidth, guideHeight,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, guide);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
    }

    private void initialize(int guideWidth, int guideHeight) {
        alignProgram = MirrorRenderer.linkProgram(VERTEX, ALIGN, "position");
        warpProgram = MirrorRenderer.linkProgram(VERTEX, WARP, "position");
        GLES20.glUseProgram(alignProgram);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(alignProgram,"guide"), GUIDE_UNIT);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(alignProgram,"guideSize"), guideWidth, guideHeight);
        transform = GLES20.glGetUniformLocation(alignProgram,"transform");
        GLES20.glUseProgram(warpProgram);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(warpProgram,"alignedDepth"), DEPTH_UNIT);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(warpProgram,"sceneMatch"), DepthSceneGate.UNIT);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(warpProgram,"width"), width);
        eyeShift = GLES20.glGetUniformLocation(warpProgram,"eyeShift");

        GLES20.glGenTextures(textures.length, textures, 0);
        GLES20.glGenFramebuffers(targets.length, targets, 0);
        try {
            texture(textures[0], GUIDE_UNIT, guideWidth, guideHeight, GLES20.GL_NEAREST);
            texture(textures[1], DEPTH_UNIT, width, height, GLES20.GL_NEAREST);
            texture(textures[2], OUTPUT_UNIT, width, height, GLES20.GL_LINEAR);
            for (int i=0; i<targets.length; i++) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targets[i]);
                GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                        GLES20.GL_TEXTURE_2D, textures[i+1], 0);
                if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE)
                    throw new IllegalStateException("深度轮廓对齐缓冲区创建失败");
            }
        } finally {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        }
    }

    private static void texture(int texture, int unit, int width, int height, int filter) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, filter);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, filter);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
    }

    void render(float[] matrix, FloatBuffer triangle, float shift, boolean align) {
        GLES20.glViewport(0, 0, width, height);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glEnableVertexAttribArray(0);
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, triangle);
        if (align) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targets[0]);
            GLES20.glUseProgram(alignProgram);
            GLES20.glUniformMatrix4fv(transform, 1, false, matrix, 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3);
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targets[1]);
        GLES20.glUseProgram(warpProgram);
        GLES20.glUniform1f(eyeShift, shift);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
    }

    void close() {
        if (alignProgram != 0) GLES20.glDeleteProgram(alignProgram);
        if (warpProgram != 0) GLES20.glDeleteProgram(warpProgram);
        GLES20.glDeleteFramebuffers(targets.length, targets, 0);
        GLES20.glDeleteTextures(textures.length, textures, 0);
    }
}

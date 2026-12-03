// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.content.Context;
import android.graphics.PixelFormat;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.media.ImageReader;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.os.Handler;
import android.util.Log;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.function.Consumer;

/** A single in-flight downsized image. The render thread never acquires a CPU image or waits for inference. */
final class StereoDepth {
    static final int UNIT = 3;
    static final String TAG = "Cv10Depth";
    private static final String VERTEX = """
        attribute vec2 position;
        uniform mat4 transform;
        varying highp vec2 st;
        void main() {
            gl_Position = vec4(position, 0., 1.);
            st = (transform * vec4(position * 0.5 + 0.5, 0., 1.)).xy;
        }
        """;
    private static final String FRAGMENT = """
        #extension GL_OES_EGL_image_external : require
        precision mediump float;
        uniform samplerExternalOES phone;
        varying highp vec2 st;
        void main() { gl_FragColor = texture2D(phone, st); }
        """;
    final StereoOptions.Model model;
    private final Context context;
    private final Handler render, worker;
    private final Runnable wake;
    private final Consumer<String> status;
    private final int sourceW, sourceH;
    private final DepthField.Fit fit;
    private final ImageReader reader;
    private final FloatBuffer triangle = DepthModel.direct(6*4).asFloatBuffer();
    private final int[] mapTexture = new int[1];
    private final DepthSceneGate sceneGate = new DepthSceneGate();
    private final EGLDisplay display;
    final EGLSurface surface;
    private int downsample, transform, rate;
    private long nextCapture, frameStamp, mapStamp, lastInferenceStamp;
    private volatile Job job;
    private record Job(long stamp, float strength) {}
    private boolean pending = true, ready, failed;
    private volatile boolean closed;
    private float mapStrength;
    private DepthModel engine;
    private DepthField field;
    private ByteBuffer map;
    private byte[] pixels, previous;
    private boolean previousValid;
    private float lastStrength;
    private DepthField.Fit outputFit;
    private boolean allocated, firstPresentation;
    private long lastInferenceUs;
    private String backend = "";
    private final Runnable retry;

    StereoDepth(Context context, EGLDisplay display, EGLConfig config, Handler render, Handler worker,
                Runnable wake, Consumer<String> status, StereoOptions options, int sourceW, int sourceH) {
        this.context = context; this.display = display; this.render = render; this.worker = worker;
        this.wake = wake; this.status = status; this.sourceW = sourceW; this.sourceH = sourceH;
        retry = () -> { if (!closed) wake.run(); };
        model = options.model(); rate = options.targetRate();
        fit = DepthField.Fit.inside(model.width, model.height, sourceW, sourceH);
        triangle.put(new float[]{-1,-1, 3,-1, -1,3}).flip();
        reader = ImageReader.newInstance(model.width, model.height, PixelFormat.RGBA_8888, 3,
                HardwareBuffer.USAGE_GPU_COLOR_OUTPUT | HardwareBuffer.USAGE_CPU_READ_OFTEN);
        surface = EGL14.eglCreateWindowSurface(display, config, reader.getSurface(), new int[]{EGL14.EGL_NONE}, 0);
        if (surface == null || surface == EGL14.EGL_NO_SURFACE) {
            reader.close(); throw new IllegalStateException("无法创建深度采样表面");
        }
        status.accept(model.title + " 正在加载");
        worker.post(this::open);
    }
    private void open() {
        if (closed) return;
        try {
            engine = new DepthModel(context, model);
            outputFit = DepthField.Fit.inside(engine.width, engine.height, sourceW, sourceH);
            field = new DepthField(engine.width, engine.height, outputFit);
            map = DepthModel.direct(engine.width * engine.height * 2);
            pixels = new byte[model.width * model.height * 4];
            previous = new byte[pixels.length];
            reader.setOnImageAvailableListener(this::receive, worker);
            render.post(() -> {
                if (closed) return;
                ready = true; backend = engine.backend;
                if (backend.startsWith("CPU")) rate = Math.min(rate, 10);
                report(); wake.run();
            });
        } catch (IOException | RuntimeException | LinkageError error) { failure(error); }
    }
    private void report() { status.accept(model.title + " · " + backend + " · 深度上限 " + rate + " 张/秒"); }

    void newFrame(long stamp) { frameStamp = stamp; pending = true; }
    void settingsChanged() { pending = true; nextCapture = 0; }
    boolean wantsFrame(long now, float strength) {
        if (!pending || !ready || failed || job != null || closed || strength <= 0) return false;
        if (now < nextCapture) {
            if (!render.hasCallbacks(retry)) render.postDelayed(retry, (nextCapture - now)/1_000_000L + 1);
            return false;
        }
        return true;
    }
    // Called with our ImageReader surface current. Presentation and callback only concern this tiny image.
    void capture(float[] matrix, long now, float strength) {
        if (downsample == 0) {
            downsample = MirrorRenderer.linkProgram(VERTEX, FRAGMENT, "position");
            transform = GLES20.glGetUniformLocation(downsample, "transform");
            EGL14.eglSwapInterval(display, 0);
        }
        GLES20.glViewport(0, 0, model.width, model.height);
        GLES20.glClearColor(0.5f, 0.5f, 0.5f, 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glClearColor(0,0,0,1);
        GLES20.glViewport(fit.left(), model.height-fit.top()-fit.height(), fit.width(), fit.height());
        GLES20.glUseProgram(downsample);
        GLES20.glUniformMatrix4fv(transform, 1, false, matrix, 0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glEnableVertexAttribArray(0);
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, triangle);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3);
        pending = false;
        job = new Job(frameStamp, strength);
        nextCapture = now + 1_000_000_000L/rate;
        EGLExt.eglPresentationTimeANDROID(display, surface, frameStamp);
        if (!EGL14.eglSwapBuffers(display, surface)) throw new IllegalStateException("深度采样提交失败");
    }
    private void receive(ImageReader source) {
        if (closed) return;
        Job task = job;
        if (task == null) return;
        try {
            try (Image image = source.acquireLatestImage()) {
                if (image == null) return;
                Image.Plane plane = image.getPlanes()[0];
                if (plane.getPixelStride() != 4) throw new IllegalStateException("深度采样像素格式不匹配");
                ByteBuffer buffer = plane.getBuffer();
                int row = model.width*4;
                if (plane.getRowStride() == row) buffer.get(pixels, 0, pixels.length);
                else for (int y = 0; y < model.height; y++) {
                    buffer.position(y*plane.getRowStride()); buffer.get(pixels, y*row, row);
                }
            }
            boolean same = previousValid && Arrays.equals(previous, pixels);
            if (same && lastStrength == task.strength) {
                render.post(() -> {
                    if (closed) return;
                    boolean faded = frameStamp - mapStamp > 120_000_000L;
                    mapStamp = task.stamp; job = null;
                    if (pending || faded) wake.run();
                });
                return;
            }
            boolean cut = !previousValid || (!same && DepthField.cut(previous, pixels, model.width, fit));
            if (cut) render.post(() -> { if (!closed) { mapStrength = 0; wake.run(); } });
            long elapsed = same ? 0 : engine.infer(pixels);
            float alpha = lastInferenceStamp == 0 ? 1f : (float) -Math.expm1(
                    -Math.max(0, task.stamp-lastInferenceStamp)/42_000_000.0);
            field.update(engine.depth, cut, alpha, task.strength, map);
            sceneGate.sample(pixels, model.width, fit);
            byte[] swap = previous; previous = pixels; pixels = swap;
            previousValid = true; lastStrength = task.strength; lastInferenceStamp = task.stamp;
            render.post(() -> deliver(task, elapsed));
        } catch (RuntimeException | LinkageError error) { failure(error); }
    }
    private void deliver(Job task, long elapsed) {
        if (closed || failed) return;
        // Upload during draw while its EGL context has a valid surface. Keep job occupied until upload.
        uploadedJob = task; lastInferenceUs = elapsed / 1000; wake.run();
    }
    private Job uploadedJob;
    void updateMap(float[] matrix, boolean newFrame) {
        if (closed) return;
        if (uploadedJob != null) upload();
        sceneGate.update(matrix, newFrame, triangle);
    }
    private void upload() {
        if (!allocated) GLES20.glGenTextures(1, mapTexture, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + UNIT);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, mapTexture[0]);
        if (!allocated) {
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE_ALPHA, engine.width, engine.height,
                    0, GLES20.GL_LUMINANCE_ALPHA, GLES20.GL_UNSIGNED_BYTE, map);
            allocated = true;
        } else GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, engine.width, engine.height,
                GLES20.GL_LUMINANCE_ALPHA, GLES20.GL_UNSIGNED_BYTE, map);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        mapStrength = uploadedJob.strength; mapStamp = uploadedJob.stamp;
        sceneGate.publish();
        firstPresentation = true; uploadedJob = null; job = null;
    }
    void uniforms(int transform, int shift) {
        float strength = mapStrength;
        if (strength > 0) {
            // An unchanged phone image remains valid indefinitely. Only new content ages a depth map.
            strength *= Math.max(0, Math.min(1, (220_000_000L - (frameStamp - mapStamp))/100_000_000f));
            GLES20.glUniform4f(transform, outputFit.width()/(float)engine.width, outputFit.height()/(float)engine.height,
                    outputFit.left()/(float)engine.width, outputFit.top()/(float)engine.height);
        }
        GLES20.glUniform1f(shift, strength);
    }
    void presented(long swapStart, long now) {
        if (!firstPresentation) return;
        firstPresentation = false;
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "model=" + model.title + " backend=" + backend
                + " inferUs=" + lastInferenceUs + " ageUs=" + (now-mapStamp)/1000
                + " sourceNs=" + mapStamp + " swapNs=" + swapStart + " queuedNs=" + now);
    }
    void cadence(double hz, double target, int cap) {
        if (!ready || failed) return;
        if (backend.startsWith("CPU")) cap = Math.min(10, cap);
        int next = hz < target * .975 ? Math.max(8, rate-4) : hz >= target*.99 ? Math.min(cap, rate+2) : rate;
        if (next != rate) { rate = next; report(); }
    }
    private void failure(Throwable error) {
        Log.e(TAG, model.title + " unavailable", error);
        render.post(() -> {
            if (closed) return;
            failed = true; job = null; mapStrength = 0;
            status.accept(model.title + " 无法运行，当前显示 2D"); wake.run();
        });
    }
    void close() {
        closed = true; render.removeCallbacks(retry);
        EGL14.eglDestroySurface(display, surface);
        if (mapTexture[0] != 0) GLES20.glDeleteTextures(1, mapTexture, 0);
        if (downsample != 0) GLES20.glDeleteProgram(downsample);
        sceneGate.close();
        worker.post(() -> {
            reader.close();
            if (engine != null) engine.close();
        });
    }
}

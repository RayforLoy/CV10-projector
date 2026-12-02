// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.function.Consumer;

final class MirrorRenderer {
    private static final String TAG = "Cv10MirrorRender";
    private static final int STRIDE = 8 * Float.BYTES;
    private static final long NANOS_PER_MS = 1_000_000L;
    private static final long SAMPLE_NANOS = 5_000_000_000L;
    private static final float TANGENT_SPAN = (float) Optics.TANGENT_SPAN;
    private static final String VERTEX = """
        attribute vec2 panel, r, g, b;
        uniform mat3 eyeToAnchor;
        uniform highp float tangentSpan;
        varying highp vec3 red, green, blue;

        vec3 screenRay(vec2 lensUv) {
            vec2 xy = (lensUv - 0.5) * vec2(tangentSpan, -tangentSpan);
            vec3 ray = eyeToAnchor * vec3(xy, -1.0);
            return vec3(ray.xy / vec2(tangentSpan, -tangentSpan), -ray.z);
        }

        void main() {
            gl_Position = vec4(panel, 0.0, 1.0);
            red = screenRay(r); green = screenRay(g); blue = screenRay(b);
        }
        """;
    private static final String FRAGMENT = """
        #extension GL_OES_EGL_image_external : require
        precision highp float;
        uniform samplerExternalOES phone;
        uniform sampler2D compensationReadout, ambientPalette;
        uniform mat4 textureTransform;
        uniform vec2 size, cursor;
        uniform vec3 ambientMargin; // horizontal, above, below
        uniform vec4 surround; // half angle, inverse radius, height, horizontal view limit
        uniform float tangentSpan;
        uniform float eyeOffset, screenYOffset;
        uniform vec3 eyeOrigin; // horizontal and vertical in tangent units, forward in screen depths
        uniform float cursorVisible, testEye;
        uniform vec2 cursorEffects;
        uniform vec2 eyePositionPoint;
        uniform float eyePositionEye;
        uniform int calibrationPattern;
        varying highp vec3 red, green, blue;

        vec3 siemensStar(vec2 uv) {
            vec2 p = uv - 0.5;
            float radius = length(p);
            if (radius > 0.42) return vec3(0.15);
            if (radius < 0.025) return vec3(radius < 0.008 ? 0.95 : 0.03);
            float spokes = cos(24.0 * atan(p.y, p.x));
            float softness = min(0.9, 0.013 / radius);
            return vec3(mix(0.03, 0.95, smoothstep(-softness, softness, spokes)));
        }

        vec3 ipdChart(vec2 uv) {
            vec3 star = siemensStar(uv);
            vec2 labelUv = (uv - vec2(0.365, 0.574)) / vec2(0.27, 0.0945);
            if (any(lessThan(labelUv, vec2(0.0))) || any(greaterThan(labelUv, vec2(1.0)))) return star;
            vec4 label = texture2D(compensationReadout, labelUv);
            return star * (1.0 - label.a) + label.rgb;
        }

        vec3 checkerboard(vec2 uv) {
            vec2 tiles = uv * vec2(12.0, 8.0);
            vec2 edge = min(tiles, vec2(12.0, 8.0) - tiles);
            float frame = 1.0 - smoothstep(0.05, 0.10, min(edge.x, edge.y));
            float square = mod(floor(tiles.x) + floor(tiles.y), 2.0);
            return vec3(mix(0.12, 0.91, max(frame, square)));
        }

        vec3 ambientColor(vec2 uv, vec2 rim, vec2 distance) {
            float horizontalSide = uv.x < 0.0 ? 0.625 : 0.875;
            float verticalSide = uv.y < 0.0 ? 0.125 : 0.375;
            vec3 color;
            if (distance.x == 0.0) {
                color = texture2D(ambientPalette, vec2(rim.x, verticalSide)).rgb;
            } else if (distance.y == 0.0) {
                color = texture2D(ambientPalette, vec2(rim.y, horizontalSide)).rgb;
            } else {
                vec3 side = texture2D(ambientPalette, vec2(rim.y, horizontalSide)).rgb;
                vec3 topOrBottom = texture2D(ambientPalette, vec2(rim.x, verticalSide)).rgb;
                float blend = smoothstep(0.0, 1.0, distance.y / (distance.x + distance.y));
                color = mix(side, topOrBottom, blend);
            }
            // Independent edge fades keep the slope smooth across the corner diagonal.
            vec2 fade = 1.0 - smoothstep(vec2(0.0), vec2(1.0), distance);
            return color * (fade.x * fade.y);
        }

        vec3 cursorTint() {
            return cursorEffects.x > 0.5 ? vec3(1.0, 0.18, 0.18) : vec3(1.0, 0.94, 0.45);
        }

        vec3 paint(vec3 ray) {
            if (calibrationPattern == 4 && abs(testEye - eyePositionEye) > 0.5) return vec3(0.0);
            if (ray.z <= 0.0001) return vec3(0.0);
            vec2 slope = ray.xy / ray.z - vec2(eyeOffset, 0.0);
            vec2 apex = eyeOrigin.xy + slope * (1.0 - eyeOrigin.z);
            vec2 uv;
            if (surround.x > 0.0) {
                float edgeDepth = surround.z / size.y;
                vec2 rimPlane = eyeOrigin.xy + slope * (edgeDepth - eyeOrigin.z);
                float rimX = surround.w * edgeDepth;
                if (ambientMargin.x > 0.0 && abs(rimPlane.x) > rimX) {
                    // The side bands continue from the left or right rim at its depth.
                    float excess = (abs(rimPlane.x) - rimX) / (edgeDepth * size.x);
                    uv = vec2(0.5 + sign(rimPlane.x) * (0.5 + excess),
                              0.5 + (rimPlane.y - screenYOffset) / surround.z);
                } else {
                    float verticalMargin = max(ambientMargin.y, ambientMargin.z);
                    vec2 limit = vec2(surround.w, size.y * (0.5 + verticalMargin));
                    limit.y += (abs(screenYOffset) + 0.03) / edgeDepth;
                    limit += (abs(eyeOrigin.xy) + limit * abs(eyeOrigin.z)) / (edgeDepth - abs(eyeOrigin.z));
                    if (any(greaterThan(abs(slope), limit))) return vec3(0.0);

                    // Solve for depth relative to the apex. This root stays stable as the arc flattens.
                    float x = apex.x * tangentSpan;
                    float dx = slope.x * tangentSpan;
                    float q = surround.y;
                    float b = 1.0 + q * x * dx;
                    float c = q * x * x;
                    float discriminant = b * b - q * (1.0 + dx * dx) * c;
                    if (discriminant < 0.0) return vec3(0.0);
                    float depthFromApex = -c / (b + sqrt(discriminant));
                    float angle = atan(q * (x + dx * depthFromApex), 1.0 + q * depthFromApex);
                    float y = apex.y + slope.y * depthFromApex - screenYOffset;
                    uv = vec2(angle / (2.0 * surround.x), y / surround.z) + 0.5;
                }
            } else {
                uv = (apex - vec2(0.0, screenYOffset)) / size + 0.5;
            }
            vec2 rim = clamp(uv, 0.0, 1.0);
            vec2 beyond = abs(uv - rim);
            bool outside = any(greaterThan(beyond, vec2(0.0)));
            if (calibrationPattern == 4) {
                vec2 d = abs(uv - eyePositionPoint) * size;
                float radius = length(d);
                bool ring = abs(radius - 0.017) < 0.0022;
                bool crosshair = max(d.x, d.y) < 0.009 && min(d.x, d.y) < 0.0015;
                if (ring || crosshair) return vec3(1.0, 0.76, 0.15);
                return outside ? vec3(0.0) : checkerboard(uv);
            }
            if (outside && ambientMargin.x == 0.0) return vec3(0.0);
            if (calibrationPattern == 2) return ipdChart(uv);
            if (calibrationPattern == 3) return checkerboard(uv);
            if (calibrationPattern == 1) {
                vec2 grid = abs(fract(uv * vec2(12.0, 8.0) + 0.5) - 0.5);
                float line = 1.0 - smoothstep(0.012, 0.028, min(grid.x, grid.y));
                vec2 p = (uv - vec2(0.5, 0.34)) * vec2(1.55, 1.0);
                bool shaft = abs(p.x) < 0.016 && p.y > -0.09 && p.y < 0.16;
                bool arrow = p.y >= -0.12 && p.y < -0.035 && abs(p.x) < (p.y + 0.12);
                bool left = p.y > 0.21 && p.y < 0.36 && p.x > -0.048 && (p.x < -0.028 || (p.y > 0.34 && p.x < 0.045));
                bool right = (p.x > -0.048 && p.x < -0.028 && p.y > 0.21 && p.y < 0.36)
                    || (p.y > 0.21 && p.y < 0.30 && abs(length((p - vec2(-0.018, 0.255)) * vec2(1.0, 1.0)) - 0.04) < 0.009)
                    || (p.y > 0.29 && p.y < 0.36 && abs(p.x - (p.y - 0.30)) < 0.012);
                return shaft || arrow || (testEye < 0.5 ? left : right) ? vec3(1.0)
                    : mix(testEye < 0.5 ? vec3(0.02, 0.15, 0.48) : vec3(0.48, 0.15, 0.02), vec3(0.86), line);
            }
            // The cursor and tap coordinates share the captured image's UVs in both modes.
            float cursorDistanceSquared = 1.0;
            if (cursorVisible > 0.5) {
                vec2 d = (uv - cursor) * size;
                cursorDistanceSquared = dot(d, d);
                if (cursorDistanceSquared < 0.0085 * 0.0085) {
                    return cursorDistanceSquared < 0.0055 * 0.0055 ? cursorTint() : vec3(0.06);
                }
            }
            vec3 picture;
            if (outside) {
                vec2 margin = vec2(ambientMargin.x, uv.y < 0.5 ? ambientMargin.y : ambientMargin.z);
                picture = any(greaterThan(beyond, margin)) ? vec3(0.0) : ambientColor(uv, rim, beyond / margin);
            } else {
                vec2 st = (textureTransform * vec4(uv.x, 1.0 - uv.y, 0.0, 1.0)).xy;
                picture = texture2D(phone, st).rgb;
            }
            if (cursorEffects.y > 0.5 && cursorDistanceSquared < 0.028 * 0.028) {
                float halo = 0.70 * (1.0 - smoothstep(0.0085, 0.028, sqrt(cursorDistanceSquared)));
                return mix(picture, cursorTint(), halo);
            }
            return picture;
        }

        void main() {
            gl_FragColor = vec4(paint(red).r, paint(green).g, paint(blue).b, 1.0);
        }
        """;

    private final HandlerThread thread = new HandlerThread("CV10 2D");
    private final Handler work;
    private final Handler callback;
    private final Consumer<String> errors;
    private final Stabilizer stabilizer = new Stabilizer();
    private final CompensationReadout compensationReadout = new CompensationReadout();
    private final AmbientPalette ambientPalette = new AmbientPalette();
    private final float[] eyeOffsets = new float[2];
    private final int[] mesh = new int[2];
    private final FloatBuffer meshScratch = ByteBuffer.allocateDirect(Optics.VERTICES * STRIDE)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final float[] transform = new float[16];
    private final float[] eyeToAnchorMatrix = new float[9];
    private final Runnable tick = this::drawSafely;
    private final Runnable ambientTick = this::requestDraw;
    private EGLDisplay egl = EGL14.EGL_NO_DISPLAY;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLSurface pbuffer = EGL14.EGL_NO_SURFACE;
    private EGLSurface window = EGL14.EGL_NO_SURFACE;
    private EGLConfig config;
    private SurfaceTexture texture;
    private Surface capture;
    private int textureId, program, sourceWidth = 1, sourceHeight = 1;
    private int fit, surround, eyeOffset, eyeOrigin, eyeToAnchor, screenYOffset, ambientMarginUniform;
    private int cursor, cursorVisible, cursorEffects, testEye, textureTransform, calibrationUniform;
    private int eyePositionEye, eyePositionPoint;
    private boolean dirty, latched, pointer, pointerAtEdge, pointerPressed, failed;
    private AmbientOptions ambientOptions = AmbientOptions.DEFAULT;
    private MirrorApp.HeadMode headMode = MirrorApp.HeadMode.FIXED;
    private CalibrationPattern calibration = CalibrationPattern.NONE;
    private float cursorX, cursorY;
    private int compensationPixels;
    private int nasalTop, nasalBottom;
    private int dirtyMeshes = 0b11;
    private EyePositionCalibration.Setup eyePosition = EyePositionCalibration.DEFAULT;
    private int portraitSize = MirrorApp.DEFAULT_PORTRAIT_SIZE, landscapeSize = MirrorApp.DEFAULT_LANDSCAPE_SIZE;
    private int portraitHeightOffset = MirrorApp.DEFAULT_HEIGHT_OFFSET;
    private int landscapeHeightOffset = MirrorApp.DEFAULT_HEIGHT_OFFSET;
    private int surroundAngle;
    private float halfEyeSeparation;
    private ScreenProjection screen;
    private ScreenProjection.Margin ambientMargin;
    private long framePeriodNanos, nextDrawNanos, sampleStartNanos;
    private long draws, latchedFrames, renderNanos, swapNanos, overBudget;
    private int outputWidth, outputHeight;
    private volatile Stabilizer.Pose pose;
    private record CaptureAim(int generation, ControllerAim.Frame frame) {}

    private int captureGeneration;
    private volatile CaptureAim aimFrame;
    volatile double submitHz = -1;

    MirrorRenderer(Handler callback, Consumer<String> errors) {
        this.callback = callback;
        this.errors = errors;
        thread.start();
        work = new Handler(thread.getLooper());
    }

    void capture(int width, int height, int generation, Consumer<Surface> ready) {
        work.post(() -> {
            try {
                if (context == EGL14.EGL_NO_CONTEXT) initialize();
                current(pbuffer);
                releaseCapture();
                sourceWidth = width;
                sourceHeight = height;
                captureGeneration = generation;
                pointer = false;
                screen = null;
                aimFrame = null;
                createCapture();
                texture.setDefaultBufferSize(width, height);
                Surface surface = capture;
                callback.post(() -> ready.accept(surface));
                requestDraw();
            } catch (RuntimeException error) {
                fail(error);
            }
        });
    }

    void output(Surface surface, int width, int height, float hz) {
        work.post(() -> {
            try {
                aimFrame = null;
                if (context == EGL14.EGL_NO_CONTEXT) return;
                current(pbuffer);
                if (window != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(egl, window);
                    window = EGL14.EGL_NO_SURFACE;
                }
                resetCadence(hz);
                if (surface != null && surface.isValid()) {
                    window = EGL14.eglCreateWindowSurface(egl, config, surface, new int[]{EGL14.EGL_NONE}, 0);
                    require(window != EGL14.EGL_NO_SURFACE, "外屏 EGL 表面创建失败");
                    outputWidth = width;
                    outputHeight = height;
                    current(window);
                    EGL14.eglSwapInterval(egl, 1);
                }
                if (window != EGL14.EGL_NO_SURFACE || dirty) requestDraw();
            } catch (RuntimeException error) {
                fail(error);
            }
        });
    }

    void options(MirrorApp.HeadMode headMode, CalibrationPattern calibration, int pixels, int portraitSize, int landscapeSize,
                 int portraitHeightOffset, int landscapeHeightOffset, int surroundAngle, int distanceMeters,
                 AmbientOptions ambientOptions, int returnSpeed, int returnDelayMs, int nasalTop, int nasalBottom,
                 EyePositionCalibration.Setup eyePosition) {
        work.post(() -> {
            if (this.headMode != headMode || this.calibration != calibration) stabilizer.recenter();
            if (this.calibration != calibration || this.portraitSize != portraitSize
                    || this.landscapeSize != landscapeSize || this.surroundAngle != surroundAngle) {
                screen = null;
            }
            this.headMode = headMode;
            this.calibration = calibration;
            if (this.nasalTop != nasalTop || this.nasalBottom != nasalBottom) {
                this.nasalTop = nasalTop;
                this.nasalBottom = nasalBottom;
                dirtyMeshes = 0b11;
            }
            for (int eye = 0; eye < mesh.length; eye++) {
                if (!this.eyePosition.forEye(eye).equals(eyePosition.forEye(eye))) dirtyMeshes |= 1 << eye;
            }
            this.eyePosition = eyePosition;
            compensationPixels = Optics.clampCompensation(pixels);
            for (int eye = 0; eye < eyeOffsets.length; eye++) {
                eyeOffsets[eye] = Optics.compensationOffset(compensationPixels, eye);
            }
            this.portraitSize = portraitSize;
            this.landscapeSize = landscapeSize;
            if (this.portraitHeightOffset != portraitHeightOffset || this.landscapeHeightOffset != landscapeHeightOffset) {
                ambientMargin = null;
            }
            this.portraitHeightOffset = portraitHeightOffset;
            this.landscapeHeightOffset = landscapeHeightOffset;
            this.surroundAngle = surroundAngle;
            if (!this.ambientOptions.equals(ambientOptions)) {
                this.ambientOptions = ambientOptions;
                ambientPalette.reset();
                ambientMargin = null;
            }
            halfEyeSeparation = ScreenProjection.halfEyeSeparation(distanceMeters);
            stabilizer.setReturnSpeed(returnSpeed);
            stabilizer.setReturnDelay(returnDelayMs);
            requestDraw();
        });
    }

    void outputRate(float hz) {
        work.post(() -> {
            resetCadence(hz);
            requestDraw();
        });
    }

    void cursor(boolean visible, float x, float y, boolean edge, boolean pressed) {
        work.post(() -> {
            pointer = visible;
            pointerAtEdge = edge;
            pointerPressed = pressed;
            cursorX = x;
            cursorY = y;
            requestDraw();
        });
    }

    ControllerAim.Frame aimFrame(int generation) {
        CaptureAim published = aimFrame;
        return published != null && published.generation() == generation ? published.frame() : null;
    }

    void pose(Orientation orientation, long received) { pose = new Stabilizer.Pose(orientation, received); }
    void recenter() { work.post(() -> { stabilizer.recenter(); requestDraw(); }); }

    private void initialize() {
        egl = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        require(EGL14.eglInitialize(egl, new int[1], 0, new int[1], 0), "EGL 初始化失败");
        int[] attributes = {EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 0, EGL14.EGL_NONE};
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        require(EGL14.eglChooseConfig(egl, attributes, 0, configs, 0, 1, count, 0) && count[0] == 1,
                "找不到 EGL 配置");
        config = configs[0];
        context = EGL14.eglCreateContext(egl, config, EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        pbuffer = EGL14.eglCreatePbufferSurface(egl, config,
                new int[]{EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
        current(pbuffer);

        program = linkProgram(VERTEX, FRAGMENT, "panel", "r", "g", "b");
        GLES20.glUseProgram(program);
        fit = uniform("size");
        surround = uniform("surround");
        eyeOffset = uniform("eyeOffset");
        screenYOffset = uniform("screenYOffset");
        eyeOrigin = uniform("eyeOrigin");
        eyeToAnchor = uniform("eyeToAnchor");
        GLES20.glUniform1f(uniform("tangentSpan"), TANGENT_SPAN);
        cursor = uniform("cursor");
        cursorVisible = uniform("cursorVisible");
        cursorEffects = uniform("cursorEffects");
        testEye = uniform("testEye");
        calibrationUniform = uniform("calibrationPattern");
        eyePositionEye = uniform("eyePositionEye");
        eyePositionPoint = uniform("eyePositionPoint");
        textureTransform = uniform("textureTransform");
        ambientMarginUniform = uniform("ambientMargin");
        GLES20.glUniform1i(uniform("compensationReadout"), CompensationReadout.TEXTURE_UNIT);
        GLES20.glUniform1i(uniform("ambientPalette"), AmbientPalette.TEXTURE_UNIT);

        GLES20.glGenBuffers(2, mesh, 0);
    }

    private void uploadMesh() {
        for (int eye = 0; eye < mesh.length; eye++) {
            if ((dirtyMeshes & (1 << eye)) == 0) continue;
            Optics.fillMesh(meshScratch, eye, nasalTop, nasalBottom, eyePosition.forEye(eye));
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, mesh[eye]);
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, meshScratch.remaining() * Float.BYTES,
                    meshScratch, GLES20.GL_STATIC_DRAW);
        }
        dirtyMeshes = 0;
    }

    private void createCapture() {
        int[] name = new int[1];
        GLES20.glGenTextures(1, name, 0);
        textureId = name[0];
        int target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES;
        GLES20.glBindTexture(target, textureId);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        texture = new SurfaceTexture(textureId);
        texture.setOnFrameAvailableListener(available -> {
            if (available != texture) return;
            dirty = true;
            requestDraw();
        }, work);
        capture = new Surface(texture);
    }

    private void releaseCapture() {
        if (capture != null) capture.release();
        if (texture != null) texture.release();
        if (textureId != 0) GLES20.glDeleteTextures(1, new int[]{textureId}, 0);
        capture = null;
        texture = null;
        textureId = 0;
        dirty = latched = false;
        ambientPalette.reset();
    }

    private int uniform(String name) { return GLES20.glGetUniformLocation(program, name); }

    static int linkProgram(String vertexSource, String fragmentSource, String... attributeNames) {
        int vertex = shader(GLES20.GL_VERTEX_SHADER, vertexSource);
        int fragment = shader(GLES20.GL_FRAGMENT_SHADER, fragmentSource);
        int linkedProgram = GLES20.glCreateProgram();
        GLES20.glAttachShader(linkedProgram, vertex);
        GLES20.glAttachShader(linkedProgram, fragment);
        for (int i = 0; i < attributeNames.length; i++) GLES20.glBindAttribLocation(linkedProgram, i, attributeNames[i]);
        GLES20.glLinkProgram(linkedProgram);
        int[] linked = new int[1];
        GLES20.glGetProgramiv(linkedProgram, GLES20.GL_LINK_STATUS, linked, 0);
        GLES20.glDeleteShader(vertex);
        GLES20.glDeleteShader(fragment);
        require(linked[0] == GLES20.GL_TRUE, "渲染程序链接失败 " + GLES20.glGetProgramInfoLog(linkedProgram));
        return linkedProgram;
    }

    private static int shader(int kind, String source) {
        int name = GLES20.glCreateShader(kind);
        GLES20.glShaderSource(name, source);
        GLES20.glCompileShader(name);
        int[] compiled = new int[1];
        GLES20.glGetShaderiv(name, GLES20.GL_COMPILE_STATUS, compiled, 0);
        require(compiled[0] == GLES20.GL_TRUE, "着色器编译失败 " + GLES20.glGetShaderInfoLog(name));
        return name;
    }

    private void resetCadence(float hz) {
        work.removeCallbacks(tick);
        work.removeCallbacks(ambientTick);
        framePeriodNanos = Math.round(1_000_000_000.0 / (hz > 1 ? hz : 90));
        nextDrawNanos = 0;
        sampleStartNanos = System.nanoTime();
        draws = latchedFrames = renderNanos = swapNanos = overBudget = 0;
        submitHz = -1;
    }

    private void requestDraw() {
        if (!failed && !work.hasCallbacks(tick)) {
            long delayMs = Math.max(0, (nextDrawNanos - System.nanoTime()) / NANOS_PER_MS);
            work.postAtTime(tick, SystemClock.uptimeMillis() + delayMs);
        }
    }

    private void drawSafely() {
        try {
            draw();
        } catch (RuntimeException error) {
            fail(error);
        }
    }

    private void draw() {
        if (window == EGL14.EGL_NO_SURFACE && !dirty) return;
        long startNanos = System.nanoTime();
        current(window == EGL14.EGL_NO_SURFACE ? pbuffer : window);
        boolean newFrame = dirty;
        if (dirty) {
            dirty = false;
            texture.updateTexImage();
            texture.getTransformMatrix(transform);
            latched = true;
            latchedFrames++;
        }
        if (window == EGL14.EGL_NO_SURFACE) return;
        // Keep the next frame on the same cadence after a late dispatch. Rebase after a whole idle period.
        if (nextDrawNanos == 0 || startNanos - nextDrawNanos >= framePeriodNanos) nextDrawNanos = startNanos;
        nextDrawNanos += framePeriodNanos;
        boolean test = calibration != CalibrationPattern.NONE;
        if (!latched && !test) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            require(EGL14.eglSwapBuffers(egl, window), "外屏提交失败");
            return;
        }
        boolean ambient = ambientOptions.enabled() && !test;
        boolean animateAmbient = false;
        if (ambient) animateAmbient = ambientPalette.update(transform, SystemClock.uptimeMillis(), newFrame, ambientOptions);
        else ambientPalette.reset();
        GLES20.glUseProgram(program);
        GLES20.glViewport(0, 0, outputWidth, outputHeight);
        GLES20.glUniformMatrix4fv(textureTransform, 1, false, transform, 0);
        if (screen == null) {
            screen = switch (calibration) {
                case EYE_GRID -> ScreenProjection.fit(Optics.screenExtent(Optics.DEFAULT_SCREEN_SIZE), 1.55f, 0);
                case SIEMENS_STAR -> ScreenProjection.fit(0.72f, 1f, 0);
                case CHECKERBOARD, EYE_POSITION -> ScreenProjection.fit(Optics.screenExtent(Optics.DEFAULT_SCREEN_SIZE),
                        EyePositionCalibration.CHART_ASPECT, 0);
                case NONE -> ScreenProjection.fit(ScreenProjection.extent(portraitSize, landscapeSize, sourceWidth, sourceHeight),
                        sourceWidth / (float) sourceHeight, surroundAngle);
            };
            ambientMargin = null;
        }
        float yOffset = test ? 0 : ScreenProjection.verticalOffset(
                portraitHeightOffset, landscapeHeightOffset, sourceWidth, sourceHeight);
        if (ambient && ambientMargin == null) ambientMargin = ambientOptions.margin(screen, yOffset);
        ScreenProjection.Margin margin = ambient ? ambientMargin : ScreenProjection.Margin.NONE;
        GLES20.glUniform3f(ambientMarginUniform, (float) margin.x(), (float) margin.top(), (float) margin.bottom());
        GLES20.glUniform1f(screenYOffset, yOffset);
        GLES20.glUniform2f(fit, screen.width(), screen.height());
        GLES20.glUniform4f(surround, screen.halfAngle(), screen.inverseRadius(), screen.curvedHeight(), screen.edgeX());
        boolean worldFollow = headMode != MirrorApp.HeadMode.FIXED && !test;
        long now = System.nanoTime();
        Stabilizer.Pose latest = pose;
        Orientation warp = worldFollow ? stabilizer.sample(latest, now, headMode == MirrorApp.HeadMode.FOLLOW)
                : Orientation.IDENTITY;
        aimFrame = test ? null : new CaptureAim(captureGeneration,
                new ControllerAim.Frame(screen, yOffset, Stabilizer.tracked(latest, now), warp, margin));
        warp.writeMatrix(eyeToAnchorMatrix);
        GLES20.glUniformMatrix3fv(eyeToAnchor, 1, false, eyeToAnchorMatrix, 0);
        GLES20.glUniform2f(cursor, cursorX, cursorY);
        GLES20.glUniform1f(cursorVisible, pointer && !test ? 1 : 0);
        GLES20.glUniform2f(cursorEffects, pointerAtEdge ? 1 : 0, pointerPressed ? 1 : 0);
        GLES20.glUniform1i(calibrationUniform, calibration.shaderValue);
        if (calibration == CalibrationPattern.EYE_POSITION) {
            int point = eyePosition.point(), steps = EyePositionCalibration.SIDE - 1;
            GLES20.glUniform1f(eyePositionEye, eyePosition.eye());
            GLES20.glUniform2f(eyePositionPoint, (point % EyePositionCalibration.SIDE) / (float) steps,
                    (point / EyePositionCalibration.SIDE) / (float) steps);
        }
        if (calibration == CalibrationPattern.SIEMENS_STAR) compensationReadout.update(compensationPixels);
        if (dirtyMeshes != 0) uploadMesh();
        for (int eye = 0; eye < mesh.length; eye++) {
            GLES20.glUniform1f(eyeOffset, eyeOffsets[eye]);
            // The first matrix column rotates the horizontal eye separation into the anchor's frame.
            float baseline = test ? 0 : (eye == 0 ? -halfEyeSeparation : halfEyeSeparation);
            GLES20.glUniform3f(eyeOrigin, baseline * eyeToAnchorMatrix[0] / TANGENT_SPAN,
                    -baseline * eyeToAnchorMatrix[1] / TANGENT_SPAN, -baseline * eyeToAnchorMatrix[2]);
            GLES20.glUniform1f(testEye, eye);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, mesh[eye]);
            for (int attribute = 0; attribute < 4; attribute++) {
                GLES20.glEnableVertexAttribArray(attribute);
                GLES20.glVertexAttribPointer(attribute, 2, GLES20.GL_FLOAT, false, STRIDE, attribute * 2 * Float.BYTES);
            }
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, Optics.VERTICES);
        }
        long swapStartNanos = System.nanoTime();
        require(EGL14.eglSwapBuffers(egl, window), "外屏提交失败");
        recordSubmit(startNanos, swapStartNanos, System.nanoTime());
        work.removeCallbacks(ambientTick);
        if (worldFollow || (pointer && !test)) requestDraw();
        else if (animateAmbient) work.postAtTime(ambientTick, ambientPalette.nextUpdateMs());
    }

    private void recordSubmit(long startNanos, long swapStartNanos, long submittedNanos) {
        draws++;
        renderNanos += swapStartNanos - startNanos;
        swapNanos += submittedNanos - swapStartNanos;
        if (submittedNanos - startNanos > framePeriodNanos) overBudget++;
        long elapsed = submittedNanos - sampleStartNanos;
        if (elapsed < SAMPLE_NANOS) return;
        submitHz = 1_000_000_000.0 * draws / elapsed;
        Log.i(TAG, "submitted=" + draws + " captured=" + latchedFrames + " intervalMs=" + elapsed / NANOS_PER_MS
                + " meanRenderUs=" + renderNanos / draws / 1000 + " meanSwapUs=" + swapNanos / draws / 1000
                + " overBudget=" + overBudget);
        sampleStartNanos = submittedNanos;
        draws = latchedFrames = renderNanos = swapNanos = overBudget = 0;
    }

    private void current(EGLSurface surface) {
        require(EGL14.eglMakeCurrent(egl, surface, surface, context), "EGL 绑定失败");
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message + " (0x" + Integer.toHexString(EGL14.eglGetError()) + ")");
    }

    private void fail(RuntimeException error) {
        if (failed) return;
        failed = true;
        Log.e(TAG, "Renderer", error);
        callback.post(() -> errors.accept(error.getMessage()));
    }

    void close() {
        work.removeCallbacksAndMessages(null);
        work.post(() -> {
            releaseCapture();
            compensationReadout.close();
            if (egl != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(egl, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(egl, window);
                if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(egl, pbuffer);
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(egl, context);
                EGL14.eglTerminate(egl);
                EGL14.eglReleaseThread();
            }
            thread.quitSafely();
        });
    }
}

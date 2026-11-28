package io.familytime.launcher;

import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;

/**
 * Off-screen EGL probe so the launcher can report the *actual* GPU renderer string
 * (e.g. "Mali-G57 MC2") instead of guessing from the SoC model. Everything is best-effort:
 * any failure degrades to "unknown" rather than throwing.
 */
public final class GpuProbe {

    public static final class Info {
        public String renderer = "unknown";
        public String vendor = "unknown";
        public String glVersion = "unknown";
        public String glslVersion = "unknown";
    }

    private GpuProbe() {
    }

    public static Info probe() {
        Info info = new Info();
        EGLDisplay dpy = EGL14.EGL_NO_DISPLAY;
        EGLContext ctx = EGL14.EGL_NO_CONTEXT;
        EGLSurface surf = EGL14.EGL_NO_SURFACE;
        try {
            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            if (dpy == EGL14.EGL_NO_DISPLAY) {
                return info;
            }
            int[] version = new int[2];
            if (!EGL14.eglInitialize(dpy, version, 0, version, 1)) {
                return info;
            }

            int[] cfgAttribs = {
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_NONE
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] numConfigs = new int[1];
            if (!EGL14.eglChooseConfig(dpy, cfgAttribs, 0, configs, 0, 1, numConfigs, 0)
                    || numConfigs[0] == 0) {
                return info;
            }

            // Try a GLES 3 context first (needed to see the real version banner), fall back to 2.
            ctx = createContext(dpy, configs[0], 3);
            if (ctx == EGL14.EGL_NO_CONTEXT) {
                ctx = createContext(dpy, configs[0], 2);
            }
            if (ctx == EGL14.EGL_NO_CONTEXT) {
                return info;
            }

            int[] surfAttribs = {
                    EGL14.EGL_WIDTH, 1,
                    EGL14.EGL_HEIGHT, 1,
                    EGL14.EGL_NONE
            };
            surf = EGL14.eglCreatePbufferSurface(dpy, configs[0], surfAttribs, 0);
            if (surf == EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) {
                return info;
            }

            info.renderer = safeGet(GLES20.GL_RENDERER);
            info.vendor = safeGet(GLES20.GL_VENDOR);
            info.glVersion = safeGet(GLES20.GL_VERSION);
            info.glslVersion = safeGet(GLES20.GL_SHADING_LANGUAGE_VERSION);
        } catch (Throwable t) {
            // Vendor drivers do occasionally throw from EGL init; never crash the UI over it.
            info.renderer = "unknown (" + t.getClass().getSimpleName() + ")";
        } finally {
            try {
                if (dpy != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE,
                            EGL14.EGL_NO_CONTEXT);
                    if (surf != EGL14.EGL_NO_SURFACE) {
                        EGL14.eglDestroySurface(dpy, surf);
                    }
                    if (ctx != EGL14.EGL_NO_CONTEXT) {
                        EGL14.eglDestroyContext(dpy, ctx);
                    }
                    EGL14.eglTerminate(dpy);
                }
            } catch (Throwable ignored) {
            }
        }
        return info;
    }

    private static EGLContext createContext(EGLDisplay dpy, EGLConfig cfg, int clientVersion) {
        int[] ctxAttribs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, clientVersion, EGL14.EGL_NONE};
        return EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0);
    }

    private static String safeGet(int glEnum) {
        try {
            String s = GLES20.glGetString(glEnum);
            return s == null ? "unknown" : s;
        } catch (Throwable t) {
            return "unknown";
        }
    }
}

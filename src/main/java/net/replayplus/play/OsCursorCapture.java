package net.replayplus.play;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.win32.StdCallLibrary;
import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.*;
import org.lwjgl.BufferUtils;
import org.lwjgl.input.Cursor;
import org.lwjgl.input.Mouse;

import java.awt.image.BufferedImage;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.List;

/**
 * Captures the active OS pointer cursor (Win32 IDC_ARROW via JNA) into a reusable
 * Minecraft DynamicTexture so GUI replay playback automatically mirrors the user's
 * real Windows cursor theme, with a crisp fallback arrow on non-Windows/failure.
 */
public final class OsCursorCapture {
    public static final class CapturedCursor {
        public final BufferedImage image;
        public final int width;
        public final int height;
        public final int hotspotX;
        public final int hotspotY;

        CapturedCursor(BufferedImage image, int width, int height, int hotspotX, int hotspotY) {
            this.image = image;
            this.width = width;
            this.height = height;
            this.hotspotX = hotspotX;
            this.hotspotY = hotspotY;
        }
    }

    public interface User32 extends StdCallLibrary {
        User32 INSTANCE = (User32) Native.loadLibrary("user32", User32.class);

        Pointer LoadCursorW(Pointer hInstance, Pointer lpCursorName);
        Pointer CopyIcon(Pointer hIcon);
        boolean DestroyIcon(Pointer hIcon);
        boolean GetIconInfo(Pointer hIcon, ICONINFO piconinfo);
        boolean DrawIconEx(Pointer hdc, int xLeft, int yTop, Pointer hIcon,
                           int cxWidth, int cyWidth, int istepIfAniCur, Pointer hbrFlickerFreeDraw, int diFlags);
        Pointer GetDC(Pointer hWnd);
        int ReleaseDC(Pointer hWnd, Pointer hDC);
        int GetSystemMetrics(int nIndex);
    }

    public interface Gdi32 extends StdCallLibrary {
        Gdi32 INSTANCE = (Gdi32) Native.loadLibrary("gdi32", Gdi32.class);

        Pointer CreateCompatibleDC(Pointer hdc);
        boolean DeleteDC(Pointer hdc);
        Pointer SelectObject(Pointer hdc, Pointer hgdiobj);
        boolean DeleteObject(Pointer hObject);
        Pointer CreateDIBSection(Pointer hdc, BITMAPINFO pbmi, int iUsage, Pointer[] ppvBits, Pointer hSection, int dwOffset);
        int GetObjectW(Pointer hgdiobj, int cbBuffer, BITMAP lpvObject);
        int PatBlt(Pointer hdc, int nXLeft, int nYLeft, int nWidth, int nHeight, int dwRop);
    }

    public static class ICONINFO extends Structure {
        public int fIcon;
        public int xHotspot;
        public int yHotspot;
        public Pointer hbmMask;
        public Pointer hbmColor;

        @Override
        protected List<String> getFieldOrder() {
            return Arrays.asList("fIcon", "xHotspot", "yHotspot", "hbmMask", "hbmColor");
        }
    }

    public static class BITMAP extends Structure {
        public int bmType;
        public int bmWidth;
        public int bmHeight;
        public int bmWidthBytes;
        public short bmPlanes;
        public short bmBitsPixel;
        public Pointer bmBits;

        @Override
        protected List<String> getFieldOrder() {
            return Arrays.asList("bmType", "bmWidth", "bmHeight", "bmWidthBytes", "bmPlanes", "bmBitsPixel", "bmBits");
        }
    }

    public static class BITMAPINFOHEADER extends Structure {
        public int biSize = 40;
        public int biWidth;
        public int biHeight;
        public short biPlanes = 1;
        public short biBitCount = 32;
        public int biCompression = 0; // BI_RGB
        public int biSizeImage;
        public int biXPelsPerMeter;
        public int biYPelsPerMeter;
        public int biClrUsed;
        public int biClrImportant;

        @Override
        protected List<String> getFieldOrder() {
            return Arrays.asList("biSize", "biWidth", "biHeight", "biPlanes", "biBitCount",
                    "biCompression", "biSizeImage", "biXPelsPerMeter", "biYPelsPerMeter", "biClrUsed", "biClrImportant");
        }
    }

    public static class BITMAPINFO extends Structure {
        public BITMAPINFOHEADER bmiHeader = new BITMAPINFOHEADER();
        public int[] bmiColors = new int[1];

        @Override
        protected List<String> getFieldOrder() {
            return Arrays.asList("bmiHeader", "bmiColors");
        }
    }

    private static final int IDC_ARROW = 32512;
    private static final int SM_CXCURSOR = 13;
    private static final int SM_CYCURSOR = 14;
    private static final int BLACKNESS_ROP = 0x00000042;
    private static final int WHITENESS_ROP = 0x00FF0062;
    private static final int DI_NORMAL = 3;

    private static volatile boolean needsRefresh = true;
    private static volatile boolean captureFailed = false;
    private static C_66554568 dynamicTexture = null;
    private static C_22168528 dynamicLocation = null;
    private static int cachedW = 0;
    private static int cachedH = 0;
    private static int cachedHotX = 0;
    private static int cachedHotY = 0;
    private static Cursor blankCursor = null;
    private static boolean blankCursorInitAttempted = false;
    private static boolean hardwareCursorHidden = false;
    private static boolean sdlLookupDone = false;
    private static java.lang.reflect.Method sdlHideCursor = null;
    private static java.lang.reflect.Method sdlShowCursor = null;
    private static java.lang.reflect.Method sdlCursorVisible = null;

    private OsCursorCapture() {}

    private static synchronized void ensureSdlMouseInit() {
        if (sdlLookupDone) return;
        sdlLookupDone = true;
        try {
            Class<?> cls = Class.forName("org.lwjgl.sdl.SDLMouse");
            sdlHideCursor = cls.getMethod("SDL_HideCursor");
            sdlShowCursor = cls.getMethod("SDL_ShowCursor");
            sdlCursorVisible = cls.getMethod("SDL_CursorVisible");
        } catch (Throwable ignored) {
            sdlHideCursor = null;
            sdlShowCursor = null;
            sdlCursorVisible = null;
        }
    }

    public static void setHardwareCursorHidden(boolean hidden) {
        ensureSdlMouseInit();
        if (sdlHideCursor != null && sdlShowCursor != null) {
            try {
                boolean currentlyVisible = sdlCursorVisible != null
                        ? Boolean.TRUE.equals(sdlCursorVisible.invoke(null))
                        : !hardwareCursorHidden;
                if (hidden && currentlyVisible) {
                    sdlHideCursor.invoke(null);
                    hardwareCursorHidden = true;
                } else if (!hidden && !currentlyVisible) {
                    sdlShowCursor.invoke(null);
                    hardwareCursorHidden = false;
                } else {
                    hardwareCursorHidden = hidden;
                }
                return;
            } catch (Throwable ignored) {}
        }

        if (hardwareCursorHidden == hidden) {
            return;
        }
        try {
            if (!Mouse.isCreated()) {
                return;
            }
            if (hidden) {
                Cursor blank = getOrCreateBlankCursor();
                if (blank != null) {
                    Mouse.setNativeCursor(blank);
                    hardwareCursorHidden = true;
                }
            } else {
                Mouse.setNativeCursor(null);
                hardwareCursorHidden = false;
            }
        } catch (Throwable ignored) {
            hardwareCursorHidden = false;
        }
    }

    private static Cursor getOrCreateBlankCursor() {
        if (blankCursor != null) {
            return blankCursor;
        }
        if (blankCursorInitAttempted) {
            return null;
        }
        blankCursorInitAttempted = true;
        try {
            int minSize = Math.max(1, Cursor.getMinCursorSize());
            int size = Math.min(32, minSize);
            IntBuffer buf = BufferUtils.createIntBuffer(size * size);
            for (int i = 0; i < size * size; i++) {
                buf.put(0x00000000);
            }
            buf.flip();
            blankCursor = new Cursor(size, size, 0, 0, 1, buf, null);
        } catch (Throwable ignored) {
            blankCursor = null;
        }
        return blankCursor;
    }

    public static void markNeedsRefresh() {
        needsRefresh = true;
        captureFailed = false;
    }

    public static boolean renderSystemCursor(Minecraft mc, float cx, float cy, boolean clicked) {
        if (mc == null || mc.m_65924382() == null) {
            return false;
        }
        if (needsRefresh && !captureFailed) {
            refreshTexture(mc);
        }
        if (dynamicLocation == null || cachedW <= 0 || cachedH <= 0) {
            return false;
        }

        C_43718703 sr = new C_43718703(mc);
        float scale = Math.max(1.0f, (float) sr.m_51467571());
        double drawX = cx - (cachedHotX / scale);
        double drawY = cy - (cachedHotY / scale);
        double drawW = cachedW / scale;
        double drawH = cachedH / scale;

        mc.m_65924382().m_69671809(dynamicLocation);
        C_37925375.m_33736929(); // GlStateManager.enableTexture2D
        C_37925375.m_94088189(); // GlStateManager.enableBlend
        C_37925375.m_55656894(770, 771, 1, 0); // tryBlendFuncSeparate
        if (clicked) {
            C_37925375.m_64365553(0.55f, 0.88f, 1.0f, 1.0f);
        } else {
            C_37925375.m_64365553(1.0f, 1.0f, 1.0f, 1.0f);
        }

        C_96603444 tess = C_96603444.m_23865043();
        C_93396801 wr = tess.m_74061400();
        wr.m_90389466(7, C_90362304.f_42968381); // GL_QUADS, POSITION_TEX
        wr.m_07150154(drawX, drawY + drawH, 0.0).m_37170459(0.0, 1.0).m_27858740();
        wr.m_07150154(drawX + drawW, drawY + drawH, 0.0).m_37170459(1.0, 1.0).m_27858740();
        wr.m_07150154(drawX + drawW, drawY, 0.0).m_37170459(1.0, 0.0).m_27858740();
        wr.m_07150154(drawX, drawY, 0.0).m_37170459(0.0, 0.0).m_27858740();
        tess.m_70070273();

        C_37925375.m_64365553(1.0f, 1.0f, 1.0f, 1.0f);
        C_37925375.m_72824863(); // GlStateManager.disableBlend
        return true;
    }

    private static void refreshTexture(Minecraft mc) {
        needsRefresh = false;
        CapturedCursor captured = captureSystemArrowCursor();
        if (captured == null) {
            captureFailed = true;
            return;
        }
        try {
            C_82920792 tm = mc.m_65924382();
            if (dynamicTexture != null && cachedW == captured.width && cachedH == captured.height && dynamicLocation != null) {
                int[] data = dynamicTexture.m_64648215();
                captured.image.getRGB(0, 0, captured.width, captured.height, data, 0, captured.width);
                dynamicTexture.m_43836065();
            } else {
                if (dynamicLocation != null) {
                    try { tm.m_85604610(dynamicLocation); } catch (Throwable ignored) {}
                }
                dynamicTexture = new C_66554568(captured.image);
                dynamicLocation = tm.m_87114534("replayplus_os_cursor", dynamicTexture);
            }
            cachedW = captured.width;
            cachedH = captured.height;
            cachedHotX = captured.hotspotX;
            cachedHotY = captured.hotspotY;
        } catch (Throwable ignored) {
            captureFailed = true;
        }
    }

    public static CapturedCursor captureSystemArrowCursor() {
        String os = System.getProperty("os.name", "");
        if (!os.toLowerCase(java.util.Locale.ROOT).contains("win")) {
            return null;
        }
        Pointer hCursor = null;
        try {
            Pointer shared = User32.INSTANCE.LoadCursorW(null, Pointer.createConstant(IDC_ARROW));
            if (shared == null) {
                return null;
            }
            hCursor = User32.INSTANCE.CopyIcon(shared);
            if (hCursor == null) {
                return null;
            }
            ICONINFO info = new ICONINFO();
            if (!User32.INSTANCE.GetIconInfo(hCursor, info)) {
                return null;
            }
            int w = User32.INSTANCE.GetSystemMetrics(SM_CXCURSOR);
            int h = User32.INSTANCE.GetSystemMetrics(SM_CYCURSOR);
            BITMAP bm = new BITMAP();
            if (info.hbmColor != null && Gdi32.INSTANCE.GetObjectW(info.hbmColor, bm.size(), bm) > 0) {
                w = bm.bmWidth;
                h = bm.bmHeight;
            } else if (info.hbmMask != null && Gdi32.INSTANCE.GetObjectW(info.hbmMask, bm.size(), bm) > 0) {
                w = bm.bmWidth;
                h = bm.bmHeight / 2;
            }
            if (info.hbmMask != null) Gdi32.INSTANCE.DeleteObject(info.hbmMask);
            if (info.hbmColor != null) Gdi32.INSTANCE.DeleteObject(info.hbmColor);
            if (w <= 0 || h <= 0 || w > 256 || h > 256) {
                return null;
            }

            int[] onBlack = renderCursorToDib(hCursor, w, h, BLACKNESS_ROP);
            int[] onWhite = renderCursorToDib(hCursor, w, h, WHITENESS_ROP);
            if (onBlack == null || onWhite == null) {
                return null;
            }

            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            int nonTransparent = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int idx = y * w + x;
                    int pb = onBlack[idx];
                    int pw = onWhite[idx];
                    int rb = (pb >>> 16) & 0xFF, gb = (pb >>> 8) & 0xFF, bb = pb & 0xFF;
                    int rw = (pw >>> 16) & 0xFF, gw = (pw >>> 8) & 0xFF, bw = pw & 0xFF;
                    int diff = ((rw - rb) + (gw - gb) + (bw - bb)) / 3;
                    int alpha = Math.max(0, Math.min(255, 255 - diff));
                    int argb = 0;
                    if (alpha > 0) {
                        nonTransparent++;
                        if (diff < 0) {
                            argb = 0xFFFFFFFF;
                        } else {
                            int r = Math.max(0, Math.min(255, rb * 255 / alpha));
                            int g = Math.max(0, Math.min(255, gb * 255 / alpha));
                            int b = Math.max(0, Math.min(255, bb * 255 / alpha));
                            argb = (alpha << 24) | (r << 16) | (g << 8) | b;
                        }
                    }
                    img.setRGB(x, y, argb);
                }
            }
            if (nonTransparent == 0) {
                return null;
            }
            int hotX = Math.max(0, Math.min(w - 1, info.xHotspot));
            int hotY = Math.max(0, Math.min(h - 1, info.yHotspot));
            return new CapturedCursor(img, w, h, hotX, hotY);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (hCursor != null) {
                try { User32.INSTANCE.DestroyIcon(hCursor); } catch (Throwable ignored) {}
            }
        }
    }

    private static int[] renderCursorToDib(Pointer hCursor, int w, int h, int rop) {
        Pointer screenDc = null;
        Pointer memDc = null;
        Pointer hbm = null;
        Pointer old = null;
        try {
            screenDc = User32.INSTANCE.GetDC(null);
            memDc = Gdi32.INSTANCE.CreateCompatibleDC(screenDc);
            BITMAPINFO bmi = new BITMAPINFO();
            bmi.bmiHeader.biWidth = w;
            bmi.bmiHeader.biHeight = -h; // top-down
            Pointer[] bits = new Pointer[1];
            hbm = Gdi32.INSTANCE.CreateDIBSection(memDc, bmi, 0, bits, null, 0);
            if (hbm == null || bits[0] == null) {
                return null;
            }
            old = Gdi32.INSTANCE.SelectObject(memDc, hbm);
            Gdi32.INSTANCE.PatBlt(memDc, 0, 0, w, h, rop);
            User32.INSTANCE.DrawIconEx(memDc, 0, 0, hCursor, w, h, 0, null, DI_NORMAL);
            return bits[0].getIntArray(0, w * h);
        } finally {
            if (memDc != null && old != null) Gdi32.INSTANCE.SelectObject(memDc, old);
            if (hbm != null) Gdi32.INSTANCE.DeleteObject(hbm);
            if (memDc != null) Gdi32.INSTANCE.DeleteDC(memDc);
            if (screenDc != null) User32.INSTANCE.ReleaseDC(null, screenDc);
        }
    }
}

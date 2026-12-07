package net.replayplus.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.C_22168528; // ResourceLocation
import net.minecraft.unmapped.C_23014920; // FontRenderer
import net.minecraft.unmapped.C_29058632; // Gui
import net.minecraft.unmapped.C_37925375; // GlStateManager
import net.minecraft.unmapped.C_85125467; // GuiButton
import net.minecraft.unmapped.C_85740840; // GuiScreen

/**
 * Shared UI components for ReplayF screens.
 */
public final class ReplayUi {
    public static final C_22168528 LOGO_ICON = new C_22168528("replayf", "icon.png");
    public static final C_22168528 FOLDER_ICON = new C_22168528("replayf", "folder.png");

    // Kept for constructor compatibility.
    public static final int ACCENT_CYAN = 0xFFFFFFFF;
    public static final int ACCENT_GREEN = 0xFFFFFFFF;
    public static final int ACCENT_AMBER = 0xFFFFFFFF;
    public static final int ACCENT_PURPLE = 0xFFFFFFFF;
    public static final int ACCENT_RED = 0xFFFFFFFF;
    public static final int ACCENT_SLATE = 0xFFFFFFFF;

    private ReplayUi() {}

    public static final class FlatButton extends C_85125467 {
        public FlatButton(int id, int x, int y, int width, int height, String label) {
            super(id, x, y, width, height, label);
        }

        public FlatButton(int id, int x, int y, int width, int height, String label, int ignoredAccent) {
            super(id, x, y, width, height, label);
        }

        @Override
        public void m_43811351(Minecraft mc, int mouseX, int mouseY) {
            if (!this.f_59331544 || mc == null) return;
            C_23014920 fr = mc.f_21497584;
            int x1 = this.f_99054304;
            int y1 = this.f_24716782;
            int w = this.f_64784750;
            int h = this.f_00173992;
            int x2 = x1 + w;
            int y2 = y1 + h;

            this.f_58008334 = mouseX >= x1 && mouseY >= y1 && mouseX < x2 && mouseY < y2;

            int bg;
            int border;
            int textCol;
            if (!this.f_89460239) {
                bg = 0x38000000;
                border = 0x16FFFFFF;
                textCol = 0xFF6B7280;
            } else if (this.f_58008334) {
                bg = 0xB8000000;
                border = 0x70FFFFFF;
                textCol = 0xFFFFFFFF;
            } else {
                bg = 0x78000000;
                border = 0x28FFFFFF;
                textCol = 0xFFE5E7EB;
            }

            drawPanel(x1, y1, x2, y2, bg, border);

            if (fr != null && this.f_35112386 != null) {
                int tw = fr.m_09235706(this.f_35112386);
                int tx = x1 + (w - tw) / 2;
                int ty = y1 + (h - 8) / 2;
                fr.m_72964882(this.f_35112386, tx, ty, textCol);
            }
            C_37925375.m_64365553(1.0f, 1.0f, 1.0f, 1.0f);
        }
    }

    public static void drawBackdrop(Minecraft mc, C_85740840 screen, int width, int height) {
        if (mc != null && mc.f_26407825 != null && screen != null) {
            screen.m_34695786();
            C_29058632.m_57734177(0, 0, width, height, 0x48000000);
        } else {
            C_29058632.m_57734177(0, 0, width, height, 0xCC000000);
        }
    }

    public static void drawPanel(int x1, int y1, int x2, int y2, int fillColor, int borderColor) {
        if (x2 - x1 > 2 && y2 - y1 > 2 && (fillColor >>> 24) != 0) {
            C_29058632.m_57734177(x1 + 1, y1 + 1, x2 - 1, y2 - 1, fillColor);
        }
        if ((borderColor >>> 24) != 0 && x2 > x1 && y2 > y1) {
            C_29058632.m_57734177(x1, y1, x2, y1 + 1, borderColor);
            if (y2 - 1 > y1) {
                C_29058632.m_57734177(x1, y2 - 1, x2, y2, borderColor);
            }
            if (y2 - y1 > 2) {
                C_29058632.m_57734177(x1, y1 + 1, x1 + 1, y2 - 1, borderColor);
                if (x2 - 1 > x1) {
                    C_29058632.m_57734177(x2 - 1, y1 + 1, x2, y2 - 1, borderColor);
                }
            }
        }
        C_37925375.m_64365553(1.0f, 1.0f, 1.0f, 1.0f);
    }

    public static void drawTopAccentCard(int x1, int y1, int x2, int y2, int ignoredAccent) {
        C_29058632.m_57734177(x1 - 2, y1 - 2, x2 + 2, y2 + 2, 0x55000000);
        drawPanel(x1, y1, x2, y2, 0xDD000000, 0x38FFFFFF);
    }

    public static void drawScrollbar(int trackX, int trackY, int trackH, int totalItems, int visibleItems, int scrollOffset) {
        if (totalItems <= visibleItems || trackH <= 8) return;
        C_29058632.m_57734177(trackX, trackY, trackX + 3, trackY + trackH, 0x44000000);
        int maxScroll = Math.max(1, totalItems - visibleItems);
        int thumbH = Math.max(18, Math.round((float) trackH * ((float) visibleItems / (float) totalItems)));
        int thumbTravel = Math.max(0, trackH - thumbH);
        int thumbY = trackY + Math.round((float) thumbTravel * Math.min(1f, (float) scrollOffset / (float) maxScroll));
        C_29058632.m_57734177(trackX, thumbY, trackX + 3, thumbY + thumbH, 0xBBFFFFFF);
    }

    public static void drawLogo(Minecraft mc, int x, int y, int size) {
        drawIconTexture(mc, LOGO_ICON, x, y, size);
    }

    public static void drawFolderIcon(Minecraft mc, int x, int y, int size) {
        drawIconTexture(mc, FOLDER_ICON, x, y, size);
    }

    private static void drawIconTexture(Minecraft mc, C_22168528 icon, int x, int y, int size) {
        if (mc == null || mc.m_65924382() == null || icon == null) return;
        try {
            C_37925375.m_33736929();
            C_37925375.m_64365553(1.0f, 1.0f, 1.0f, 1.0f);
            mc.m_65924382().m_69671809(icon);
            C_37925375.m_94088189();
            C_37925375.m_55656894(770, 771, 1, 0);
            C_29058632.m_38144770(x, y, 0.0f, 0.0f, size, size, (float) size, (float) size);
            C_37925375.m_72824863();
            C_37925375.m_64365553(1.0f, 1.0f, 1.0f, 1.0f);
        } catch (Throwable ignored) {}
    }
}

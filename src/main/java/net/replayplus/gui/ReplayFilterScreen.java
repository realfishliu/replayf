package net.replayplus.gui;

import net.minecraft.unmapped.C_29058632; // Gui
import net.minecraft.unmapped.C_85125467; // GuiButton
import net.minecraft.unmapped.C_85740840; // GuiScreen
import net.replayplus.compat.ExternalModFilterBridge;
import net.replayplus.compat.OneClientHudBridge;
import net.replayplus.play.RenderFilterManager;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import java.util.ArrayList;
import java.util.List;

/**
 * Interactive HUD & Mod Visibility Filter screen for ReplayF playback.
 */
public class ReplayFilterScreen extends C_85740840 {
    private static final int BTN_BACK = 1;

    private static final int BTN_V_CHAT = 10;
    private static final int BTN_V_TAB = 11;
    private static final int BTN_V_SB = 12;
    private static final int BTN_V_TITLES = 13;
    private static final int BTN_V_HOTBAR = 14;
    private static final int BTN_V_ONECFG = 15;
    private static final int BTN_V_WMARK = 16;

    private static final int BTN_TAB_MODS = 20;
    private static final int BTN_TAB_ONECLIENT = 21;

    private final C_85740840 parent;
    private final List<ExternalModFilterBridge.ModEntry> externalMods = new ArrayList<>();
    private final List<OneClientHudBridge.HudEntry> oneClientHuds = new ArrayList<>();
    private final List<int[]> rowHitboxes = new ArrayList<>(); // [x1,y1,x2,y2,idx]
    private int rightTab = 0; // 0 = Mods (non-OneClient), 1 = OneClient HUDs
    private int scrollRow = 0;

    public ReplayFilterScreen(C_85740840 parent) {
        this.parent = parent;
    }

    @Override
    public void m_41805697() { // initGui
        super.m_41805697();
        this.f_78519977.clear();
        externalMods.clear();
        externalMods.addAll(ExternalModFilterBridge.listAllExternalMods());

        oneClientHuds.clear();
        oneClientHuds.addAll(OneClientHudBridge.listAllHuds());

        int cx = this.f_05230747 / 2;
        int leftX = Math.max(16, cx - 228);
        int wy = 56;
        RenderFilterManager rf = RenderFilterManager.get();
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_V_CHAT, leftX, wy, 180, 20, fmtToggle("Chat", rf.showChat), rf.showChat ? ReplayUi.ACCENT_GREEN : ReplayUi.ACCENT_RED)); wy += 23;
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_V_TAB, leftX, wy, 180, 20, fmtToggle("Tab List", rf.showTablist), rf.showTablist ? ReplayUi.ACCENT_GREEN : ReplayUi.ACCENT_RED)); wy += 23;
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_V_SB, leftX, wy, 180, 20, fmtToggle("Scoreboard", rf.showScoreboard), rf.showScoreboard ? ReplayUi.ACCENT_GREEN : ReplayUi.ACCENT_RED)); wy += 23;
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_V_TITLES, leftX, wy, 180, 20, fmtToggle("Titles", rf.showTitles), rf.showTitles ? ReplayUi.ACCENT_GREEN : ReplayUi.ACCENT_RED)); wy += 23;
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_V_HOTBAR, leftX, wy, 180, 20, fmtToggle("Hotbar & HUD", rf.showHotbarAndHud), rf.showHotbarAndHud ? ReplayUi.ACCENT_GREEN : ReplayUi.ACCENT_RED)); wy += 23;
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_V_ONECFG, leftX, wy, 180, 20, fmtToggle("OneClient HUDs", rf.showOneConfigHuds), rf.showOneConfigHuds ? ReplayUi.ACCENT_GREEN : ReplayUi.ACCENT_RED)); wy += 23;
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_V_WMARK, leftX, wy, 180, 20, fmtToggle("ReplayF Watermark", rf.showReplayWatermark), rf.showReplayWatermark ? ReplayUi.ACCENT_CYAN : ReplayUi.ACCENT_SLATE));

        int rightX = leftX + 194;
        int rightW = Math.max(220, Math.min(296, this.f_05230747 - rightX - 16));
        int halfW = (rightW - 4) / 2;
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_TAB_MODS, rightX, 56, halfW, 18,
                (rightTab == 0 ? "§f§l▶ " : "§7") + "Mods (" + externalMods.size() + ")"));
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_TAB_ONECLIENT, rightX + halfW + 4, 56, rightW - halfW - 4, 18,
                (rightTab == 1 ? "§f§l▶ " : "§7") + "OneClient (" + oneClientHuds.size() + ")"));

        this.f_78519977.add(new ReplayUi.FlatButton(BTN_BACK, cx - 75, this.f_07021018 - 28, 150, 20, "§fDone / Back"));
    }

    private static String fmtToggle(String label, boolean on) {
        return label + ": " + (on ? "§aShow" : "§cHide");
    }

    @Override
    protected void m_30778170(C_85125467 button) {
        RenderFilterManager rf = RenderFilterManager.get();
        switch (button.f_92999450) {
            case BTN_BACK:
                RenderFilterManager.save();
                this.f_78495264.m_52715402(parent);
                return;
            case BTN_V_CHAT:
                rf.showChat = !rf.showChat;
                RenderFilterManager.save();
                break;
            case BTN_V_TAB:
                rf.showTablist = !rf.showTablist;
                RenderFilterManager.save();
                net.replayplus.play.ReplayPlayer.refreshRenderFiltersNow();
                break;
            case BTN_V_SB:
                rf.showScoreboard = !rf.showScoreboard;
                RenderFilterManager.save();
                net.replayplus.play.ReplayPlayer.refreshRenderFiltersNow();
                break;
            case BTN_V_TITLES:
                rf.showTitles = !rf.showTitles;
                RenderFilterManager.save();
                break;
            case BTN_V_HOTBAR:
                rf.showHotbarAndHud = !rf.showHotbarAndHud;
                RenderFilterManager.save();
                break;
            case BTN_V_ONECFG:
                rf.showOneConfigHuds = !rf.showOneConfigHuds;
                RenderFilterManager.save();
                net.replayplus.play.ReplayPlayer.refreshRenderFiltersNow();
                break;
            case BTN_V_WMARK:
                rf.showReplayWatermark = !rf.showReplayWatermark;
                RenderFilterManager.save();
                break;
            case BTN_TAB_MODS:
                rightTab = 0;
                scrollRow = 0;
                break;
            case BTN_TAB_ONECLIENT:
                rightTab = 1;
                scrollRow = 0;
                break;
        }
        m_41805697();
    }

    @Override
    public void m_93956703(int mouseX, int mouseY, float partialTicks) {
        ReplayUi.drawBackdrop(this.f_78495264, this, this.f_05230747, this.f_07021018);
        int cx = this.f_05230747 / 2;
        int leftX = Math.max(16, cx - 228);
        int rightX = leftX + 194;
        int rightW = Math.max(220, Math.min(296, this.f_05230747 - rightX - 16));

        C_29058632.m_57734177(0, 0, this.f_05230747, 34, 0x99000000);
        C_29058632.m_57734177(0, 34, this.f_05230747, 35, 0x24FFFFFF);
        ReplayUi.drawLogo(this.f_78495264, leftX + 4, 10, 14);
        String title = "§f§lReplayF §8· §7Render & HUD Filters";
        this.f_11884601.m_72964882(title, leftX + 23, 13, 0xFFFFFFFF);

        this.f_11884601.m_72964882("§7Vanilla & Overlay Layers", leftX, 43, 0xFF9CA3AF);

        int listTop = 78;
        int listBottom = this.f_07021018 - 38;
        String rightHint = rightTab == 0
                ? "§7Click row to toggle mod"
                : "§7Click row to cycle Rec / Show / Hide";
        this.f_11884601.m_72964882(rightHint, rightX, 43, 0xFF9CA3AF);
        ReplayUi.drawPanel(rightX, listTop, rightX + rightW, listBottom, 0x52000000, 0x1CFFFFFF);

        C_29058632.m_57734177(0, this.f_07021018 - 36, this.f_05230747, this.f_07021018, 0x99000000);
        C_29058632.m_57734177(0, this.f_07021018 - 37, this.f_05230747, this.f_07021018 - 36, 0x24FFFFFF);

        rowHitboxes.clear();
        RenderFilterManager rf = RenderFilterManager.get();

        if (rightTab == 0) {
            if (externalMods.isEmpty()) {
                this.f_11884601.m_72964882("§8No controllable mods detected", rightX + 10, listTop + 12, 0xFF888888);
            } else {
                drawFilterList(mouseX, mouseY, rightX, rightW, listTop, listBottom, rf);
            }
        } else {
            if (oneClientHuds.isEmpty()) {
                this.f_11884601.m_72964882("§8No OneClient HUDs detected", rightX + 10, listTop + 12, 0xFF888888);
            } else {
                drawFilterList(mouseX, mouseY, rightX, rightW, listTop, listBottom, rf);
            }
        }

        super.m_93956703(mouseX, mouseY, partialTicks);
    }

    private void drawFilterList(int mouseX, int mouseY, int rightX, int rightW, int listTop, int listBottom,
                                RenderFilterManager rf) {
        int total = rightTab == 0 ? externalMods.size() : oneClientHuds.size();
        int rowH = 21;
        int visible = Math.max(1, (listBottom - listTop - 6) / rowH);
        int maxScroll = Math.max(0, total - visible);
        if (scrollRow > maxScroll) scrollRow = maxScroll;
        if (scrollRow < 0) scrollRow = 0;

        boolean hasScroll = total > visible;
        int cardRight = rightX + rightW - (hasScroll ? 10 : 4);
        int y = listTop + 4;
        for (int i = scrollRow; i < total && (y + rowH - 2) <= listBottom; i++) {
            boolean hover = mouseX >= rightX + 4 && mouseX <= cardRight && mouseY >= y && mouseY < y + rowH - 2;
            ReplayUi.drawPanel(rightX + 4, y, cardRight, y + rowH - 2,
                    hover ? 0x80000000 : ((i % 2 == 0) ? 0x58000000 : 0x44000000),
                    hover ? 0x55FFFFFF : 0x16FFFFFF);

            if (rightTab == 0) {
                ExternalModFilterBridge.ModEntry entry = externalMods.get(i);
                boolean enabled = rf.isModGroupEnabled(entry.id);
                String nameLbl = (enabled ? "§f" : "§c") + entry.displayName;
                if (nameLbl.length() > 30) nameLbl = nameLbl.substring(0, 27) + "...";
                this.f_11884601.m_72964882(nameLbl, rightX + 10, y + 6, 0xFFFFFFFF);

                String modeStr = enabled ? "§aON" : "§cOFF";
                int mw = this.f_11884601.m_09235706(modeStr);
                this.f_11884601.m_72964882(modeStr, cardRight - mw - 7, y + 6, 0xFFFFFFFF);
            } else {
                OneClientHudBridge.HudEntry entry = oneClientHuds.get(i);
                String nameLbl = "§f" + entry.displayName;
                if (nameLbl.length() > 30) nameLbl = nameLbl.substring(0, 27) + "...";
                this.f_11884601.m_72964882(nameLbl, rightX + 10, y + 6, 0xFFFFFFFF);

                RenderFilterManager.OverrideMode mode = rf.getOneClientHudOverride(entry.key);
                String modeStr;
                if (mode == RenderFilterManager.OverrideMode.FORCE_ON) modeStr = "§aShow";
                else if (mode == RenderFilterManager.OverrideMode.FORCE_OFF) modeStr = "§cHide";
                else modeStr = "§eRec";

                int mw = this.f_11884601.m_09235706(modeStr);
                this.f_11884601.m_72964882(modeStr, cardRight - mw - 7, y + 6, 0xFFFFFFFF);
            }
            rowHitboxes.add(new int[]{rightX + 4, y, cardRight, y + rowH - 2, i});
            y += rowH;
        }
        if (hasScroll) {
            ReplayUi.drawScrollbar(rightX + rightW - 7, listTop + 4, Math.max(8, listBottom - listTop - 8),
                    total, visible, scrollRow);
        }
    }

    @Override
    protected void m_23755539(int mouseX, int mouseY, int mouseButton) {
        super.m_23755539(mouseX, mouseY, mouseButton);
        for (int[] box : rowHitboxes) {
            if (mouseX >= box[0] && mouseX <= box[2] && mouseY >= box[1] && mouseY <= box[3]) {
                int idx = box[4];
                if (rightTab == 0 && idx < externalMods.size()) {
                    RenderFilterManager.get().toggleModGroupEnabled(externalMods.get(idx).id);
                } else if (rightTab == 1 && idx < oneClientHuds.size()) {
                    RenderFilterManager.get().cycleOneClientHudOverride(oneClientHuds.get(idx).key);
                }
                return;
            }
        }
    }

    @Override
    public void m_29921564() {
        super.m_29921564();
        int wheel = Mouse.getEventDWheel();
        if (wheel != 0) {
            scrollRow += (wheel > 0 ? -1 : 1);
            if (scrollRow < 0) scrollRow = 0;
        }
    }

    @Override
    protected void m_29116903(char typedChar, int keyCode) {
        if (keyCode == Keyboard.KEY_ESCAPE) {
            RenderFilterManager.save();
            this.f_78495264.m_52715402(parent);
            return;
        }
        super.m_29116903(typedChar, keyCode);
    }

    @Override
    public void m_47002234() { // onGuiClosed
        RenderFilterManager.save();
        super.m_47002234();
    }
}

package net.replayplus.gui;

import net.minecraft.unmapped.C_22168528; // ResourceLocation
import net.minecraft.unmapped.C_29058632; // Gui
import net.minecraft.unmapped.C_37925375; // GlStateManager
import net.minecraft.unmapped.C_57884255; // ServerList
import net.minecraft.unmapped.C_66554568; // DynamicTexture
import net.minecraft.unmapped.C_85125467; // GuiButton
import net.minecraft.unmapped.C_85740840; // GuiScreen
import net.minecraft.unmapped.C_91543234; // ServerData
import net.replayplus.ReplayPlusMod;
import net.replayplus.play.ReplayPlayer;
import net.replayplus.storage.ReplayMetadata;
import net.replayplus.storage.ReplayShareManager;
import net.replayplus.storage.ReplayStorage;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import javax.imageio.ImageIO;
import java.awt.Desktop;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * Main ReplayF Manager, Match Browser & Timeline Controller.
 * Accessible from Multiplayer Server Selection / Pause Menu ("ReplayF" button), /rpf command, or keybind.
 */
public class ReplayManagerScreen extends C_85740840 {
    private static final int BTN_PLAY = 1;
    private static final int BTN_FILTERS = 3;
    private static final int BTN_PIN = 4;
    private static final int BTN_DELETE = 5;
    private static final int BTN_FOLDER = 6;
    private static final int BTN_BACK = 7;
    private static final int BTN_NOTE = 8;
    private static final int BTN_SHARE = 9;
    private static final int BTN_IMPORT_LINK = 10;
    private static final int BTN_FAVORITE = 11;
    private static final int BTN_MODE_FILTER = 12;

    private static final int BTN_PB_TOGGLE = 20;
    private static final int BTN_PB_SPEED = 24;
    private static final int BTN_PB_STOP = 25;

    private static final int BTN_MODAL_CONFIRM = 100;
    private static final int BTN_MODAL_CANCEL = 101;
    private static final int BTN_NOTE_CLEAR = 102;
    private static final int BTN_LINK_PASTE = 103;
    private static final int BTN_IMPORT_SAVE_ONLY = 104;

    public static final String[] MODE_FILTER_LABELS = {
        "All Modes", "Manual", "BedWars", "Duels", "SkyWars", "Murder", "Arcade", "Other"
    };

    private enum ModalType {
        NONE,
        CONFIRM_DISCONNECT,
        EDIT_NOTE,
        IMPORT_LINK
    }

    private final C_85740840 parent;
    private List<ReplayMetadata> replays = new ArrayList<>();
    private int selectedIdx = 0;
    private int scrollOffset = 0;
    private boolean viewingFavorites = false;
    private int favoritesCount = 0;
    private int[] folderHitbox = null;
    private String searchQuery = "";
    private boolean searchFocused = false;
    private int modeFilterIdx = 0;
    private int[] searchHitbox = null;
    private int[] searchClearHitbox = null;
    private ReplayStorage.StorageStats cachedStorageStats = new ReplayStorage.StorageStats(0L, 0, 0);
    private boolean playAfterImportConfirm = true;
    private int visibleRowCount = 6;
    private int lastClickedRow = -1;
    private long lastRowClickMs = 0L;
    private static final C_22168528 UNKNOWN_SERVER_ICON = new C_22168528("textures/misc/unknown_server.png");
    private final List<int[]> rowHitboxes = new ArrayList<>();
    private final Map<String, C_22168528> serverIconTextures = new HashMap<>();
    private Map<String, String> serversDatIconLookup = null;
    private int timelineX = -1, timelineY = -1, timelineW = 0, timelineH = 0;
    private String statusToast = null;
    private long statusToastUntilMs = 0L;

    private ModalType modal = ModalType.NONE;
    private ReplayMetadata modalMeta = null;
    private String noteDraft = "";
    private String linkDraft = "";
    private ReplayShareManager.ImportStatus lastObservedImportStatus = ReplayShareManager.ImportStatus.IDLE;

    public ReplayManagerScreen(C_85740840 parent) {
        this.parent = parent;
    }

    public void openWithDisconnectConfirm(ReplayMetadata meta) {
        this.modalMeta = meta;
        this.modal = ModalType.CONFIRM_DISCONNECT;
    }

    public void openWithImportLink(String prefillUrl) {
        ReplayShareManager.resetState();
        this.lastObservedImportStatus = ReplayShareManager.getStatus();
        this.linkDraft = prefillUrl != null ? prefillUrl.trim() : "";
        this.modal = ModalType.IMPORT_LINK;
    }

    private void openNoteModal(ReplayMetadata meta) {
        if (meta == null) return;
        this.modalMeta = meta;
        this.noteDraft = meta.note != null ? meta.note : "";
        this.modal = ModalType.EDIT_NOTE;
        rebuildButtons();
    }

    @Override
    public void m_41805697() { // initGui
        super.m_41805697();
        Keyboard.enableRepeatEvents(true);
        refreshList();
        rebuildButtons();
    }

    @Override
    public void m_47002234() { // onGuiClosed
        Keyboard.enableRepeatEvents(false);
        clearServerIconCache();
        super.m_47002234();
    }

    private void refreshList() {
        refreshList(null);
    }

    private void refreshList(String preserveFileName) {
        List<ReplayMetadata> source;
        if (viewingFavorites) {
            source = ReplayStorage.listFavorites();
            favoritesCount = source.size();
        } else {
            source = ReplayStorage.listReplays();
            favoritesCount = ReplayStorage.listFavorites().size();
        }
        replays = filterReplays(source, searchQuery, modeFilterIdx);
        cachedStorageStats = ReplayStorage.getStorageStats();
        if (preserveFileName != null && !preserveFileName.isEmpty()) {
            for (int i = 0; i < replays.size(); i++) {
                if (preserveFileName.equals(replays.get(i).fileName)) {
                    selectedIdx = i;
                    ensureSelectedVisible();
                    return;
                }
            }
        }
        if (selectedIdx >= replays.size()) {
            selectedIdx = Math.max(0, replays.size() - 1);
        }
        ensureSelectedVisible();
    }

    public static List<ReplayMetadata> filterReplays(List<ReplayMetadata> source, String query, int modeFilterIndex) {
        if (source == null || source.isEmpty()) return new ArrayList<>();
        String q = query != null ? query.trim().toLowerCase(Locale.ROOT) : "";
        String modeFilter = (modeFilterIndex >= 0 && modeFilterIndex < MODE_FILTER_LABELS.length)
                ? MODE_FILTER_LABELS[modeFilterIndex]
                : "All Modes";
        boolean checkMode = !"All Modes".equals(modeFilter);
        if (q.isEmpty() && !checkMode) {
            return new ArrayList<>(source);
        }
        List<ReplayMetadata> out = new ArrayList<>(source.size());
        for (ReplayMetadata m : source) {
            if (m == null) continue;
            if (checkMode && !matchesModeFilter(m, modeFilter)) {
                continue;
            }
            if (!q.isEmpty() && !matchesSearchQuery(m, q)) {
                continue;
            }
            out.add(m);
        }
        return out;
    }

    private static boolean matchesModeFilter(ReplayMetadata m, String filterLabel) {
        if ("Manual".equals(filterLabel)) {
            return m.manual;
        }
        String g = (m.gameType != null ? m.gameType : "").toLowerCase(Locale.ROOT);
        String t = (m.title != null ? m.title : "").toLowerCase(Locale.ROOT);
        String combined = g + " " + t;
        if ("Other".equals(filterLabel)) {
            return !m.manual && !combined.contains("bedwars") && !combined.contains("bed wars")
                    && !combined.contains("duels") && !combined.contains("skywars") && !combined.contains("sky wars")
                    && !combined.contains("murder") && !combined.contains("arcade");
        }
        if ("BedWars".equals(filterLabel)) return combined.contains("bedwars") || combined.contains("bed wars");
        if ("SkyWars".equals(filterLabel)) return combined.contains("skywars") || combined.contains("sky wars");
        return combined.contains(filterLabel.toLowerCase(Locale.ROOT));
    }

    private static boolean matchesSearchQuery(ReplayMetadata m, String q) {
        return containsIgnoreCase(m.getDisplayTitle(), q)
                || containsIgnoreCase(m.gameType, q)
                || containsIgnoreCase(m.mode, q)
                || containsIgnoreCase(m.mapName, q)
                || containsIgnoreCase(m.serverIp, q)
                || containsIgnoreCase(m.note, q)
                || containsIgnoreCase(m.fileName, q);
    }

    private static boolean containsIgnoreCase(String s, String q) {
        return s != null && !s.isEmpty() && s.toLowerCase(Locale.ROOT).contains(q);
    }

    private void ensureSelectedVisible() {
        int vis = Math.max(1, visibleRowCount);
        if (selectedIdx < scrollOffset) {
            scrollOffset = Math.max(0, selectedIdx);
        } else if (selectedIdx >= scrollOffset + vis) {
            scrollOffset = Math.max(0, selectedIdx - vis + 1);
        }
    }

    private void rebuildButtons() {
        this.f_78519977.clear();
        int cx = this.f_05230747 / 2;
        int w = this.f_05230747;
        int h = this.f_07021018;

        if (modal != ModalType.NONE) {
            buildModalButtons(cx, h / 2);
            return;
        }

        if (ReplayPlayer.isPlayingReplay()) {
            int topY = 39;
            this.f_78519977.add(new ReplayUi.FlatButton(BTN_PB_TOGGLE, cx - 134, topY, 84, 18,
                    ReplayPlayer.isPaused() ? "§f▶ Resume" : "§fII Pause"));
            this.f_78519977.add(new ReplayUi.FlatButton(BTN_PB_SPEED, cx - 44, topY, 58, 18,
                    String.format("%.2fx", ReplayPlayer.getPlaybackSpeed())));
            this.f_78519977.add(new ReplayUi.FlatButton(BTN_PB_STOP, cx + 20, topY, 114, 18, "§cStop & Exit"));
        }

        int listX = Math.max(16, cx - 224);
        int listW = Math.min(448, this.f_05230747 - 32);
        int listTop = ReplayPlayer.isPlayingReplay() ? 84 : 40;
        int filterBarY = listTop + 4 + 24 + 3;
        String modeLbl = "§7Mode: §f" + MODE_FILTER_LABELS[modeFilterIdx % MODE_FILTER_LABELS.length];
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_MODE_FILTER, listX + listW - 5 - 108, filterBarY, 108, 18, modeLbl));

        int botY1 = h - 52;
        int botY2 = h - 28;
        ReplayMetadata sel = getSelectedMeta();
        String pinLbl = (sel != null && sel.pinned) ? "§fUnpin" : "§f★ Pin";
        String favLbl = viewingFavorites ? "§fMove Out" : "§f+ Favorite";
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_PLAY, cx - 201, botY1, 64, 20, "§f▶ Play"));
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_FILTERS, cx - 133, botY1, 60, 20, "§fFilters"));
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_PIN, cx - 69, botY1, 60, 20, pinLbl));
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_FAVORITE, cx - 5, botY1, 74, 20, favLbl));
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_NOTE, cx + 73, botY1, 54, 20, "§fNotes"));
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_SHARE, cx + 131, botY1, 70, 20, "§fShare File"));

        this.f_78519977.add(new ReplayUi.FlatButton(BTN_IMPORT_LINK, cx - 201, botY2, 98, 20, "§f+ Open Link"));
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_DELETE, cx - 99, botY2, 92, 20, "§cDelete"));
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_FOLDER, cx - 3, botY2, 100, 20, "§fOpen Folder"));
        this.f_78519977.add(new ReplayUi.FlatButton(BTN_BACK, cx + 101, botY2, 100, 20,
                ReplayPlayer.isPlayingReplay() ? "§fBack to Replay" : "§fBack"));
    }

    private void buildModalButtons(int cx, int cy) {
        if (modal == ModalType.CONFIRM_DISCONNECT) {
            this.f_78519977.add(new ReplayUi.FlatButton(BTN_MODAL_CONFIRM, cx - 122, cy + 28, 120, 20, "§cConfirm Disconnect"));
            this.f_78519977.add(new ReplayUi.FlatButton(BTN_MODAL_CANCEL, cx + 6, cy + 28, 116, 20, "Cancel"));
        } else if (modal == ModalType.EDIT_NOTE) {
            this.f_78519977.add(new ReplayUi.FlatButton(BTN_MODAL_CONFIRM, cx - 126, cy + 28, 84, 20, "§fSave"));
            this.f_78519977.add(new ReplayUi.FlatButton(BTN_NOTE_CLEAR, cx - 38, cy + 28, 76, 20, "§cClear"));
            this.f_78519977.add(new ReplayUi.FlatButton(BTN_MODAL_CANCEL, cx + 42, cy + 28, 84, 20, "Cancel"));
        } else if (modal == ModalType.IMPORT_LINK) {
            if (ReplayShareManager.isBusy()) {
                this.f_78519977.add(new ReplayUi.FlatButton(BTN_MODAL_CANCEL, cx - 60, cy + 44, 120, 20, "Cancel Download"));
            } else if (ReplayShareManager.getStatus() == ReplayShareManager.ImportStatus.AWAITING_CONFIRM) {
                this.f_78519977.add(new ReplayUi.FlatButton(BTN_MODAL_CONFIRM, cx - 156, cy + 46, 108, 20, "§fConfirm & Play"));
                this.f_78519977.add(new ReplayUi.FlatButton(BTN_IMPORT_SAVE_ONLY, cx - 44, cy + 46, 94, 20, "§fSave Only"));
                this.f_78519977.add(new ReplayUi.FlatButton(BTN_MODAL_CANCEL, cx + 54, cy + 46, 102, 20, "Cancel"));
            } else {
                String okLabel = ReplayShareManager.getStatus() == ReplayShareManager.ImportStatus.FAILED
                        ? "§fRetry Import"
                        : "§fCheck Link";
                this.f_78519977.add(new ReplayUi.FlatButton(BTN_MODAL_CONFIRM, cx - 134, cy + 44, 96, 20, okLabel));
                this.f_78519977.add(new ReplayUi.FlatButton(BTN_LINK_PASTE, cx - 34, cy + 44, 68, 20, "§fPaste"));
                this.f_78519977.add(new ReplayUi.FlatButton(BTN_MODAL_CANCEL, cx + 38, cy + 44, 96, 20, "Cancel"));
            }
        }
    }

    private void tryInitiatePlay(ReplayMetadata target) {
        if (target == null) {
            showToast("§cSelect a replay first");
            return;
        }
        if (ReplayPlusMod.needsDisconnectConfirm(this.f_78495264)) {
            openWithDisconnectConfirm(target);
            rebuildButtons();
            return;
        }
        ReplayPlusMod.requestPlayConfirmed(target, this);
    }

    private ReplayMetadata getSelectedMeta() {
        if (selectedIdx >= 0 && selectedIdx < replays.size()) {
            return replays.get(selectedIdx);
        }
        return null;
    }

    private void showToast(String msg) {
        statusToast = msg;
        statusToastUntilMs = System.currentTimeMillis() + 3000L;
    }

    @Override
    protected void m_30778170(C_85125467 button) {
        if (modal != ModalType.NONE) {
            handleModalButton(button.f_92999450);
            return;
        }
        ReplayMetadata sel = getSelectedMeta();
        switch (button.f_92999450) {
            case BTN_PLAY:
                if (sel == null) { showToast("§cNo replay selected"); return; }
                tryInitiatePlay(sel);
                return;
            case BTN_FILTERS:
                this.f_78495264.m_52715402(new ReplayFilterScreen(this));
                return;
            case BTN_PIN:
                if (sel != null) {
                    String fn = sel.fileName;
                    ReplayStorage.togglePinned(sel);
                    refreshList(fn);
                    rebuildButtons();
                    showToast(sel.pinned ? "§fPinned to top (protected from delete)" : "§7Unpinned replay");
                } else {
                    showToast("§cNo replay selected");
                }
                return;
            case BTN_FAVORITE:
                if (sel == null) {
                    showToast("§cNo replay selected");
                    return;
                }
                if (viewingFavorites) {
                    if (ReplayStorage.removeFromFavorites(sel)) {
                        refreshList();
                        rebuildButtons();
                        showToast("§7Moved out of Favorites: " + sel.getDisplayTitle());
                    } else {
                        showToast("§cFailed to move replay out of Favorites");
                    }
                } else {
                    if (ReplayStorage.moveToFavorites(sel)) {
                        refreshList();
                        rebuildButtons();
                        showToast("§fAdded to Favorites: " + sel.getDisplayTitle());
                    } else {
                        showToast("§cFailed to add replay to Favorites");
                    }
                }
                return;
            case BTN_NOTE:
                if (sel == null) { showToast("§cNo replay selected"); return; }
                openNoteModal(sel);
                return;
            case BTN_SHARE: {
                if (sel == null) { showToast("§cNo replay selected"); return; }
                String err = ReplayShareManager.copyReplayFileToClipboard(sel);
                if (err == null) {
                    showToast("§aCopied .rplus file to clipboard! Paste in Discord/Explorer");
                } else {
                    showToast("§cShare failed: " + err);
                }
                return;
            }
            case BTN_MODE_FILTER:
                modeFilterIdx = (modeFilterIdx + 1) % MODE_FILTER_LABELS.length;
                selectedIdx = 0;
                scrollOffset = 0;
                lastClickedRow = -1;
                refreshList();
                rebuildButtons();
                return;
            case BTN_IMPORT_LINK:
                openWithImportLink("");
                rebuildButtons();
                return;
            case BTN_DELETE:
                if (sel == null) {
                    showToast("§cNo replay selected");
                    return;
                }
                if (sel.pinned && (viewingFavorites || sel.favorite)) {
                    showToast("§cUnpin and move out of Favorites before deleting");
                    return;
                }
                if (viewingFavorites || sel.favorite) {
                    showToast("§cMove out of Favorites before deleting");
                    return;
                }
                if (sel.pinned || ReplayStorage.isDeletionProtected(sel)) {
                    showToast("§cUnpin replay before deleting");
                    return;
                }
                if (ReplayStorage.deleteReplay(sel)) {
                    refreshList();
                    rebuildButtons();
                    showToast("§cDeleted: " + sel.getDisplayTitle());
                } else {
                    showToast("§cCould not delete replay");
                }
                return;
            case BTN_FOLDER:
                try {
                    File dir = (viewingFavorites ? ReplayStorage.getFavoritesDir() : ReplayStorage.getReplayDir()).toFile();
                    if (Desktop.isDesktopSupported()) {
                        Desktop.getDesktop().open(dir);
                    } else {
                        showToast("Path: " + dir.getAbsolutePath());
                    }
                } catch (Throwable t) {
                    showToast("§cFailed to open folder: " + t.getMessage());
                }
                return;
            case BTN_BACK:
                if (ReplayPlayer.isPlayingReplay()) {
                    if (this.f_78495264.f_26407825 != null) {
                        this.f_78495264.m_52715402(null);
                    } else {
                        ReplayPlayer.stopPlayback(true);
                        refreshList();
                        rebuildButtons();
                    }
                } else {
                    this.f_78495264.m_52715402(parent);
                }
                return;
            case BTN_PB_TOGGLE:
                ReplayPlayer.togglePaused();
                rebuildButtons();
                return;
            case BTN_PB_SPEED: {
                float curSpd = ReplayPlayer.getPlaybackSpeed();
                float nextSpd = curSpd < 0.9f ? 1.0f : (curSpd < 1.4f ? 1.5f : (curSpd < 1.9f ? 2.0f : 0.5f));
                ReplayPlayer.setPlaybackSpeed(nextSpd);
                rebuildButtons();
                return;
            }
            case BTN_PB_STOP:
                ReplayPlayer.stopPlayback(true);
                refreshList();
                rebuildButtons();
                return;
        }
    }

    private void handleModalButton(int id) {
        if (modal == ModalType.CONFIRM_DISCONNECT) {
            if (id == BTN_MODAL_CONFIRM && modalMeta != null) {
                ReplayMetadata m = modalMeta;
                modal = ModalType.NONE;
                rebuildButtons();
                this.f_78495264.m_52715402(null);
                ReplayPlusMod.requestPlayConfirmed(m, null);
            } else if (id == BTN_MODAL_CANCEL) {
                modal = ModalType.NONE;
                rebuildButtons();
            }
            return;
        }
        if (modal == ModalType.EDIT_NOTE) {
            if (id == BTN_MODAL_CONFIRM && modalMeta != null) {
                modalMeta.note = noteDraft != null ? noteDraft.trim() : "";
                ReplayStorage.saveMetadata(modalMeta);
                refreshList();
                modal = ModalType.NONE;
                rebuildButtons();
                showToast(modalMeta.note.isEmpty() ? "§7Cleared note" : "§aSaved note");
            } else if (id == BTN_NOTE_CLEAR) {
                noteDraft = "";
            } else if (id == BTN_MODAL_CANCEL) {
                modal = ModalType.NONE;
                rebuildButtons();
            }
            return;
        }
        if (modal == ModalType.IMPORT_LINK) {
            ReplayShareManager.ImportStatus curSt = ReplayShareManager.getStatus();
            if (curSt == ReplayShareManager.ImportStatus.AWAITING_CONFIRM) {
                if (id == BTN_MODAL_CONFIRM || id == BTN_IMPORT_SAVE_ONLY) {
                    playAfterImportConfirm = (id == BTN_MODAL_CONFIRM);
                    ReplayShareManager.confirmPendingImport();
                    lastObservedImportStatus = ReplayShareManager.ImportStatus.AWAITING_CONFIRM;
                    rebuildButtons();
                } else if (id == BTN_MODAL_CANCEL) {
                    ReplayShareManager.cancelPendingImport();
                    lastObservedImportStatus = ReplayShareManager.getStatus();
                    modal = ModalType.NONE;
                    rebuildButtons();
                }
                return;
            }
            if (id == BTN_MODAL_CONFIRM && !ReplayShareManager.isBusy()) {
                playAfterImportConfirm = true;
                ReplayShareManager.startImportAsync(linkDraft);
                lastObservedImportStatus = ReplayShareManager.getStatus();
                rebuildButtons();
            } else if (id == BTN_LINK_PASTE && !ReplayShareManager.isBusy()) {
                pasteIntoLinkDraft();
            } else if (id == BTN_MODAL_CANCEL) {
                if (ReplayShareManager.isBusy()) {
                    ReplayShareManager.requestCancel();
                    rebuildButtons();
                } else {
                    ReplayShareManager.resetState();
                    modal = ModalType.NONE;
                    rebuildButtons();
                }
            }
        }
    }

    private void pasteIntoLinkDraft() {
        String clip = C_85740840.m_38845775();
        if (clip != null && !clip.isEmpty()) {
            clip = clip.replace('\r', ' ').replace('\n', ' ').trim();
            if (clip.length() > 2048) clip = clip.substring(0, 2048);
            linkDraft = clip;
        }
    }

    @Override
    public void m_93956703(int mouseX, int mouseY, float partialTicks) {
        ReplayUi.drawBackdrop(this.f_78495264, this, this.f_05230747, this.f_07021018);
        int cx = this.f_05230747 / 2;

        int listX = Math.max(16, cx - 224);
        int listW = Math.min(448, this.f_05230747 - 32);
        C_29058632.m_57734177(0, 0, this.f_05230747, 34, 0x99000000);
        C_29058632.m_57734177(0, 34, this.f_05230747, 35, 0x24FFFFFF);
        ReplayUi.drawLogo(this.f_78495264, listX + 4, 10, 14);
        String header = viewingFavorites
                ? "§f§lReplayF §8· §fFavorites"
                : "§f§lReplayF §8· §7First-Person Match Manager";
        this.f_11884601.m_72964882(header, listX + 23, 13, 0xFFFFFFFF);
        String countPill = (viewingFavorites
                ? ("§f" + replays.size() + " §8Favorites")
                : ("§7" + replays.size() + " §8Replays"))
                + "  §8·  §7" + ReplayStorage.formatSizeBytes(cachedStorageStats.totalBytes);
        int cw = this.f_11884601.m_09235706(countPill);
        this.f_11884601.m_72964882(countPill, listX + listW - cw - 4, 13, 0xFFFFFFFF);

        int listTop = ReplayPlayer.isPlayingReplay() ? 84 : 40;
        if (ReplayPlayer.isPlayingReplay()) {
            ReplayUi.drawPanel(listX, 37, listX + listW, 79, 0x80000000, 0x22FFFFFF);
            timelineX = cx - 205;
            timelineY = 62;
            timelineW = 410;
            timelineH = 10;
            long curMs = ReplayPlayer.getClockMs();
            long totMs = Math.max(1L, ReplayPlayer.getDurationMs());
            float frac = Math.min(1.0f, Math.max(0.0f, (float) curMs / (float) totMs));
            ReplayUi.drawPanel(timelineX, timelineY, timelineX + timelineW, timelineY + timelineH, 0x70000000, 0x33FFFFFF);
            int fillX = timelineX + 1 + Math.round((timelineW - 2) * frac);
            C_29058632.m_57734177(timelineX + 1, timelineY + 1, fillX, timelineY + timelineH - 1, 0xAAFFFFFF);
            C_29058632.m_57734177(Math.max(timelineX + 1, fillX - 1), timelineY, Math.min(timelineX + timelineW - 1, fillX + 1), timelineY + timelineH, 0xFFFFFFFF);
            String tLbl = String.format("%02d:%02d / %02d:%02d",
                    (curMs / 1000L) / 60L, (curMs / 1000L) % 60L,
                    (totMs / 1000L) / 60L, (totMs / 1000L) % 60L);
            this.f_11884601.m_72964882(tLbl, cx - (this.f_11884601.m_09235706(tLbl) / 2), timelineY + 1, 0xFFFFFFFF);
        } else {
            timelineX = -1;
        }

        int listBottom = this.f_07021018 - 62;
        ReplayUi.drawPanel(listX, listTop, listX + listW, listBottom, 0x52000000, 0x1CFFFFFF);

        int folderY = listTop + 4;
        int folderH = 24;
        int folderX1 = listX + 5;
        int folderX2 = listX + listW - 5;
        boolean folderHover = modal == ModalType.NONE
                && mouseX >= folderX1 && mouseX <= folderX2
                && mouseY >= folderY && mouseY < folderY + folderH;
        ReplayUi.drawPanel(folderX1, folderY, folderX2, folderY + folderH,
                folderHover ? 0x90000000 : 0x70000000,
                folderHover ? 0xAAFFFFFF : (viewingFavorites ? 0x66FFFFFF : 0x2EFFFFFF));
        ReplayUi.drawFolderIcon(this.f_78495264, folderX1 + 7, folderY + 5, 14);
        if (viewingFavorites) {
            this.f_11884601.m_72964882("§f§l< Back to All Replays", folderX1 + 26, folderY + 8, 0xFFFFFFFF);
            String note = "§7Move out to delete  §8·  §f" + replays.size() + " §8items";
            this.f_11884601.m_72964882(note, folderX2 - this.f_11884601.m_09235706(note) - 8, folderY + 8, 0xFFFFFFFF);
        } else {
            this.f_11884601.m_72964882("§f§lFavorites Folder", folderX1 + 26, folderY + 8, 0xFFFFFFFF);
            String rightTxt = "§7" + favoritesCount + " saved  §8>";
            this.f_11884601.m_72964882(rightTxt, folderX2 - this.f_11884601.m_09235706(rightTxt) - 8, folderY + 8, 0xFFFFFFFF);
        }
        folderHitbox = new int[]{folderX1, folderY, folderX2, folderY + folderH};

        int filterBarY = folderY + folderH + 3;
        int searchX1 = folderX1;
        int searchX2 = folderX2 - 112;
        boolean searchHover = modal == ModalType.NONE
                && mouseX >= searchX1 && mouseX <= searchX2
                && mouseY >= filterBarY && mouseY < filterBarY + 18;
        ReplayUi.drawPanel(searchX1, filterBarY, searchX2, filterBarY + 18,
                searchFocused ? 0xD0000000 : (searchHover ? 0x90000000 : 0x70000000),
                searchFocused ? 0x99FFFFFF : 0x2EFFFFFF);
        if (searchQuery.isEmpty() && !searchFocused) {
            this.f_11884601.m_72964882("§8Search title, map, server, note... (Ctrl+F)", searchX1 + 6, filterBarY + 5, 0xFF888888);
            searchClearHitbox = null;
        } else {
            boolean curBlink = searchFocused && ((System.currentTimeMillis() / 400L) % 2L == 0L);
            String shownQ = searchQuery + (curBlink ? "_" : "");
            int maxSearchPx = (searchX2 - searchX1) - 24;
            while (this.f_11884601.m_09235706(shownQ) > maxSearchPx && shownQ.length() > 1) {
                shownQ = shownQ.substring(1);
            }
            this.f_11884601.m_72964882(shownQ, searchX1 + 6, filterBarY + 5, 0xFFFFFFFF);
            if (!searchQuery.isEmpty()) {
                int clrX1 = searchX2 - 16;
                this.f_11884601.m_72964882("§7x", clrX1 + 5, filterBarY + 5, 0xFFAAAAAA);
                searchClearHitbox = new int[]{clrX1, filterBarY, searchX2, filterBarY + 18};
            } else {
                searchClearHitbox = null;
            }
        }
        searchHitbox = new int[]{searchX1, filterBarY, searchX2, filterBarY + 18};

        int rowsTop = filterBarY + 22;
        rowHitboxes.clear();
        if (replays.isEmpty()) {
            String empty = !searchQuery.isEmpty() || modeFilterIdx != 0
                    ? "§7No replays match your current search or mode filter."
                    : (viewingFavorites
                    ? "§7Favorites folder is empty. Select a replay and click + Favorite."
                    : "§7No replays yet. Matches auto-record in game, or click + Open Link.");
            this.f_11884601.m_72964882(empty, Math.max(listX + 10, cx - (this.f_11884601.m_09235706(empty) / 2)), rowsTop + 22, 0xFFAAAAAA);
        } else {
            int rowH = 36;
            int visible = Math.max(1, (listBottom - rowsTop - 4) / rowH);
            visibleRowCount = visible;
            int maxScroll = Math.max(0, replays.size() - visible);
            if (scrollOffset > maxScroll) scrollOffset = maxScroll;
            if (scrollOffset < 0) scrollOffset = 0;

            boolean hasScroll = replays.size() > visible;
            int cardRight = listX + listW - (hasScroll ? 11 : 5);
            SimpleDateFormat sdf = new SimpleDateFormat("MM/dd HH:mm:ss");
            int y = rowsTop;
            for (int i = scrollOffset; i < replays.size() && (y + rowH - 3) <= listBottom; i++) {
                ReplayMetadata m = replays.get(i);
                boolean sel = (i == selectedIdx);
                boolean hover = mouseX >= listX + 5 && mouseX <= cardRight && mouseY >= y && mouseY < y + rowH - 3;
                int bg = sel ? 0xA8000000 : (hover ? 0x80000000 : 0x58000000);
                int border = sel ? 0xCCFFFFFF : (hover ? 0x38FFFFFF : (m.pinned ? 0x2EFFFFFF : 0x16FFFFFF));
                ReplayUi.drawPanel(listX + 5, y, cardRight, y + rowH - 3, bg, border);

                int iconSize = 26;
                int iconX = listX + 11;
                int iconY = y + 3;
                renderServerIcon(m, iconX, iconY, iconSize);
                int textX = iconX + iconSize + 8;

                String pinPrefix = (m.imported ? "§7[Shared] " : "")
                        + (m.pinned ? "§f★ " : "");
                String noteTag = "";
                if (m.note != null && !m.note.trim().isEmpty()) {
                    String n = m.note.trim();
                    if (n.length() > 26) n = n.substring(0, 23) + "...";
                    noteTag = " §8· §7[" + n + "]";
                }
                String line1 = pinPrefix + "§f" + m.getDisplayTitle() + noteTag;
                String dateStr = sdf.format(new Date(m.startedAtMs));
                String sizeStr = m.fileSizeBytes >= 1048576L
                        ? String.format(Locale.US, "%.1fMB", m.fileSizeBytes / 1048576.0)
                        : Math.max(1L, m.fileSizeBytes / 1024L) + "KB";
                String warnTag = "";
                if (m.incomplete || m.getTotalDroppedRecords() > 0) {
                    int dropped = m.getTotalDroppedRecords();
                    warnTag = dropped > 0
                            ? ("  §8·  §c[!" + dropped + " dropped]")
                            : "  §8·  §c[! Incomplete]";
                }
                String line2 = "§7" + dateStr + "  §8·  §7" + m.getFormattedDuration()
                        + "  §8·  §7" + sizeStr
                        + (m.serverIp != null && !m.serverIp.isEmpty() ? ("  §8·  §7" + m.serverIp) : "")
                        + warnTag;

                this.f_11884601.m_72964882(line1, textX, y + 6, 0xFFFFFFFF);
                this.f_11884601.m_72964882(line2, textX, y + 18, 0xFF9CA3AF);

                rowHitboxes.add(new int[]{listX + 5, y, cardRight, y + rowH - 3, i});
                y += rowH;
            }
            if (hasScroll) {
                ReplayUi.drawScrollbar(listX + listW - 7, rowsTop, Math.max(10, listBottom - rowsTop - 4),
                        replays.size(), visible, scrollOffset);
            }
        }

        C_29058632.m_57734177(0, this.f_07021018 - 58, this.f_05230747, this.f_07021018, 0x99000000);
        C_29058632.m_57734177(0, this.f_07021018 - 59, this.f_05230747, this.f_07021018 - 58, 0x24FFFFFF);

        if (statusToast != null && System.currentTimeMillis() < statusToastUntilMs) {
            int tw = this.f_11884601.m_09235706(statusToast) + 16;
            int tx = cx - tw / 2;
            ReplayUi.drawPanel(tx, listBottom - 18, tx + tw, listBottom - 3, 0xDD000000, 0x55FFFFFF);
            this.f_11884601.m_72964882(statusToast, cx - (tw - 16) / 2, listBottom - 14, 0xFFFFFFFF);
        }

        if (modal != ModalType.NONE) {
            renderActiveModal(mouseX, mouseY, cx, this.f_07021018 / 2);
        }

        super.m_93956703(mouseX, mouseY, partialTicks);
    }

    private void renderActiveModal(int mouseX, int mouseY, int cx, int cy) {
        C_29058632.m_57734177(0, 0, this.f_05230747, this.f_07021018, 0xAA000000);
        if (modal == ModalType.CONFIRM_DISCONNECT) {
            int boxW = 308;
            int boxH = 114;
            int x1 = cx - boxW / 2, y1 = cy - boxH / 2;
            ReplayUi.drawTopAccentCard(x1, y1, x1 + boxW, y1 + boxH, 0);
            String title = "§f§lDisconnect from Server?";
            this.f_11884601.m_72964882(title, cx - this.f_11884601.m_09235706(title) / 2, y1 + 12, 0xFFFFFFFF);
            String l1 = "§7Opening ReplayF will disconnect from the current server.";
            String l2 = "§f" + (modalMeta != null ? modalMeta.getDisplayTitle() : "Replay");
            this.f_11884601.m_72964882(l1, cx - this.f_11884601.m_09235706(l1) / 2, y1 + 32, 0xFFFFFFFF);
            this.f_11884601.m_72964882(l2, cx - this.f_11884601.m_09235706(l2) / 2, y1 + 48, 0xFFFFFFFF);
            return;
        }

        if (modal == ModalType.EDIT_NOTE) {
            int boxW = 344;
            int boxH = 116;
            int x1 = cx - boxW / 2, y1 = cy - boxH / 2;
            ReplayUi.drawTopAccentCard(x1, y1, x1 + boxW, y1 + boxH, 0);
            String title = "§f§lReplay Note";
            this.f_11884601.m_72964882(title, cx - this.f_11884601.m_09235706(title) / 2, y1 + 10, 0xFFFFFFFF);
            String subTitle = "§7" + (modalMeta != null ? modalMeta.getDisplayTitle() : "");
            if (subTitle.length() > 48) subTitle = subTitle.substring(0, 45) + "...";
            this.f_11884601.m_72964882(subTitle, cx - this.f_11884601.m_09235706(subTitle) / 2, y1 + 24, 0xFF9CA3AF);

            int inX1 = x1 + 16, inY1 = cy - 14, inX2 = x1 + boxW - 16, inY2 = cy + 6;
            ReplayUi.drawPanel(inX1, inY1, inX2, inY2, 0xEE000000, 0x44FFFFFF);
            boolean blink = (System.currentTimeMillis() / 400L) % 2L == 0L;
            String shown = noteDraft + (blink ? "_" : "");
            int maxPx = (inX2 - inX1) - 10;
            while (this.f_11884601.m_09235706(shown) > maxPx && shown.length() > 1) {
                shown = shown.substring(1);
            }
            this.f_11884601.m_72964882(shown, inX1 + 6, inY1 + 6, 0xFFFFFFFF);
            String cnt = "§8(" + noteDraft.length() + "/120) · Enter=Save";
            this.f_11884601.m_72964882(cnt, cx - this.f_11884601.m_09235706(cnt) / 2, cy + 12, 0xFF9CA3AF);
            return;
        }

        if (modal == ModalType.IMPORT_LINK) {
            ReplayShareManager.ImportStatus st = ReplayShareManager.getStatus();
            if (st != lastObservedImportStatus) {
                lastObservedImportStatus = st;
                if (st == ReplayShareManager.ImportStatus.DONE) {
                    ReplayMetadata imported = ReplayShareManager.getImportedResult();
                    ReplayShareManager.resetState();
                    modal = ModalType.NONE;
                    refreshList();
                    if (imported != null) {
                        for (int idx = 0; idx < replays.size(); idx++) {
                            if (imported.fileName != null && imported.fileName.equals(replays.get(idx).fileName)) {
                                selectedIdx = idx;
                                break;
                            }
                        }
                        showToast("§fImported shared replay: " + imported.getDisplayTitle());
                        rebuildButtons();
                        if (playAfterImportConfirm) {
                            tryInitiatePlay(imported);
                        }
                    } else {
                        rebuildButtons();
                    }
                    return;
                }
                rebuildButtons();
            }

            if (st == ReplayShareManager.ImportStatus.AWAITING_CONFIRM) {
                ReplayShareManager.PendingImportPreview preview = ReplayShareManager.getPendingPreview();
                int boxW = 408;
                int boxH = 160;
                int x1 = cx - boxW / 2, y1 = cy - 80;
                ReplayUi.drawTopAccentCard(x1, y1, x1 + boxW, y1 + boxH, 0);

                String title = "§f§lConfirm Shared Replay Import";
                this.f_11884601.m_72964882(title, cx - this.f_11884601.m_09235706(title) / 2, y1 + 10, 0xFFFFFFFF);
                String warn = "§7Validated .rplus archive. Review details below before saving:";
                this.f_11884601.m_72964882(warn, cx - this.f_11884601.m_09235706(warn) / 2, y1 + 24, 0xFF9CA3AF);

                ReplayMetadata pm = preview != null ? preview.metadata : null;
                String pTitle = pm != null ? pm.getDisplayTitle() : "Shared Replay";
                if (pTitle.length() > 46) pTitle = pTitle.substring(0, 43) + "...";
                String pHost = preview != null && !preview.sourceHost.isEmpty() ? preview.sourceHost : "Unknown host";
                String pSize = ReplayStorage.formatSizeBytes(preview != null ? preview.fileSizeBytes : 0L);
                String pDur = pm != null ? pm.getFormattedDuration() : "00:00";
                String pSrv = pm != null && pm.serverIp != null && !pm.serverIp.isEmpty() ? pm.serverIp : "Unknown";
                String pNote = pm != null && pm.note != null ? pm.note.trim() : "";
                if (pNote.length() > 44) pNote = pNote.substring(0, 41) + "...";

                ReplayUi.drawPanel(x1 + 14, y1 + 38, x1 + boxW - 14, y1 + 114, 0xAA000000, 0x2EFFFFFF);
                this.f_11884601.m_72964882("§7Title:   §f" + pTitle, x1 + 22, y1 + 45, 0xFFFFFFFF);
                this.f_11884601.m_72964882("§7Source:  §f" + pHost + "  §8·  §7Size: §f" + pSize, x1 + 22, y1 + 59, 0xFFFFFFFF);
                this.f_11884601.m_72964882("§7Match:   §f" + pDur + "  §8·  §7Server: §f" + pSrv, x1 + 22, y1 + 73, 0xFFFFFFFF);
                if (!pNote.isEmpty()) {
                    this.f_11884601.m_72964882("§7Note:    §f" + pNote, x1 + 22, y1 + 87, 0xFFFFFFFF);
                } else if (pm != null && (!pm.gameType.isEmpty() || !pm.mapName.isEmpty())) {
                    String gm = (!pm.gameType.isEmpty() ? pm.gameType : "")
                            + (!pm.mapName.isEmpty() ? (" · " + pm.mapName) : "");
                    this.f_11884601.m_72964882("§7Details: §f" + gm, x1 + 22, y1 + 87, 0xFFFFFFFF);
                }
                return;
            }

            int boxW = 398;
            int boxH = 156;
            int x1 = cx - boxW / 2, y1 = cy - 78;
            ReplayUi.drawTopAccentCard(x1, y1, x1 + boxW, y1 + boxH, 0);

            String title = "§f§lOpen Shared Replay (.rplus Link)";
            this.f_11884601.m_72964882(title, cx - this.f_11884601.m_09235706(title) / 2, y1 + 10, 0xFFFFFFFF);

            String sub = "§7Paste an HTTPS direct .rplus link (Discord / Dropbox / Drive / GitHub):";
            this.f_11884601.m_72964882(sub, cx - this.f_11884601.m_09235706(sub) / 2, y1 + 24, 0xFF9CA3AF);

            int inX1 = x1 + 16, inY1 = cy - 38, inX2 = x1 + boxW - 16, inY2 = cy - 18;
            ReplayUi.drawPanel(inX1, inY1, inX2, inY2, 0xEE000000, 0x44FFFFFF);

            boolean blink = !ReplayShareManager.isBusy() && ((System.currentTimeMillis() / 400L) % 2L == 0L);
            String shown = linkDraft + (blink ? "_" : "");
            int maxPx = (inX2 - inX1) - 10;
            while (this.f_11884601.m_09235706(shown) > maxPx && shown.length() > 1) {
                shown = shown.substring(1);
            }
            this.f_11884601.m_72964882(shown, inX1 + 6, inY1 + 6, 0xFFFFFFFF);

            String warn1 = "§e§l⚠ Warning: Do NOT enter links from untrusted sources!";
            String warn2 = "§7Only use HTTPS links from people you trust (local IPs & http:// blocked).";
            this.f_11884601.m_72964882(warn1, cx - this.f_11884601.m_09235706(warn1) / 2, cy - 10, 0xFFFFFFFF);
            this.f_11884601.m_72964882(warn2, cx - this.f_11884601.m_09235706(warn2) / 2, cy + 2, 0xFF9CA3AF);

            if (st == ReplayShareManager.ImportStatus.DOWNLOADING || st == ReplayShareManager.ImportStatus.VALIDATING) {
                String det = ReplayShareManager.getDetail();
                this.f_11884601.m_72964882(det, cx - this.f_11884601.m_09235706(det) / 2, cy + 16, 0xFFE5E7EB);
                int barX = cx - 130, barY = cy + 28, barW = 260, barH = 8;
                ReplayUi.drawPanel(barX, barY, barX + barW, barY + barH, 0x66000000, 0x33FFFFFF);
                int fill = Math.round((barW - 2) * Math.max(0f, Math.min(1f, ReplayShareManager.getProgress())));
                C_29058632.m_57734177(barX + 1, barY + 1, barX + 1 + fill, barY + barH - 1, 0xDDFFFFFF);
            } else if (st == ReplayShareManager.ImportStatus.FAILED) {
                String err = ReplayShareManager.getErrorMessage() != null ? ReplayShareManager.getErrorMessage() : "Download failed.";
                if (err.length() > 60) err = err.substring(0, 57) + "...";
                this.f_11884601.m_72964882("§c" + err, cx - this.f_11884601.m_09235706("§c" + err) / 2, cy + 22, 0xFFFCA5A5);
            } else {
                String hint = "§8Supports Ctrl+V paste · Max 100MB · Enter=Import";
                this.f_11884601.m_72964882(hint, cx - this.f_11884601.m_09235706(hint) / 2, cy + 22, 0xFF9CA3AF);
            }
        }
    }

    @Override
    protected void m_23755539(int mouseX, int mouseY, int mouseButton) {
        super.m_23755539(mouseX, mouseY, mouseButton);
        if (modal != ModalType.NONE) {
            return;
        }
        if (ReplayPlayer.isPlayingReplay() && timelineX >= 0
                && mouseX >= timelineX && mouseX <= timelineX + timelineW
                && mouseY >= timelineY - 2 && mouseY <= timelineY + timelineH + 2) {
            float frac = Math.min(1.0f, Math.max(0.0f, (float) (mouseX - timelineX) / (float) Math.max(1, timelineW)));
            ReplayPlayer.seekToMs(Math.round(frac * ReplayPlayer.getDurationMs()));
            return;
        }
        if (mouseButton == 0 && searchClearHitbox != null
                && mouseX >= searchClearHitbox[0] && mouseX <= searchClearHitbox[2]
                && mouseY >= searchClearHitbox[1] && mouseY <= searchClearHitbox[3]) {
            searchQuery = "";
            searchFocused = true;
            selectedIdx = 0;
            scrollOffset = 0;
            refreshList();
            rebuildButtons();
            return;
        }
        if (mouseButton == 0 && searchHitbox != null
                && mouseX >= searchHitbox[0] && mouseX <= searchHitbox[2]
                && mouseY >= searchHitbox[1] && mouseY <= searchHitbox[3]) {
            searchFocused = true;
            return;
        }
        if (mouseButton == 0) {
            searchFocused = false;
        }
        if (mouseButton == 0 && folderHitbox != null
                && mouseX >= folderHitbox[0] && mouseX <= folderHitbox[2]
                && mouseY >= folderHitbox[1] && mouseY <= folderHitbox[3]) {
            viewingFavorites = !viewingFavorites;
            selectedIdx = 0;
            scrollOffset = 0;
            lastClickedRow = -1;
            refreshList();
            rebuildButtons();
            return;
        }
        for (int[] box : rowHitboxes) {
            if (mouseX >= box[0] && mouseX <= box[2] && mouseY >= box[1] && mouseY <= box[3]) {
                int clicked = box[4];
                long now = System.currentTimeMillis();
                boolean isDoubleClick = mouseButton == 0 && clicked == lastClickedRow && (now - lastRowClickMs) < 400L;
                lastClickedRow = clicked;
                lastRowClickMs = now;
                selectedIdx = clicked;
                rebuildButtons();
                if (isDoubleClick) {
                    ReplayMetadata sel = getSelectedMeta();
                    if (sel != null) {
                        tryInitiatePlay(sel);
                    }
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
            scrollOffset += (wheel > 0 ? -1 : 1);
            if (scrollOffset < 0) scrollOffset = 0;
        }
    }

    @Override
    protected void m_29116903(char typedChar, int keyCode) {
        if (modal == ModalType.EDIT_NOTE) {
            if (keyCode == Keyboard.KEY_ESCAPE) {
                modal = ModalType.NONE;
                rebuildButtons();
                return;
            }
            if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
                handleModalButton(BTN_MODAL_CONFIRM);
                return;
            }
            if (keyCode == Keyboard.KEY_BACK) {
                if (!noteDraft.isEmpty()) {
                    noteDraft = noteDraft.substring(0, noteDraft.length() - 1);
                }
                return;
            }
            boolean ctrl = Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL);
            if (ctrl && keyCode == Keyboard.KEY_V) {
                String clip = C_85740840.m_38845775();
                if (clip != null && !clip.isEmpty()) {
                    clip = clip.replace('\r', ' ').replace('\n', ' ');
                    noteDraft = (noteDraft + clip);
                    if (noteDraft.length() > 120) noteDraft = noteDraft.substring(0, 120);
                }
                return;
            }
            if (typedChar >= 32 && typedChar != 127 && noteDraft.length() < 120) {
                noteDraft += typedChar;
            }
            return;
        }
        if (modal == ModalType.IMPORT_LINK) {
            if (keyCode == Keyboard.KEY_ESCAPE) {
                if (ReplayShareManager.isBusy()) {
                    ReplayShareManager.requestCancel();
                } else {
                    ReplayShareManager.resetState();
                    modal = ModalType.NONE;
                }
                rebuildButtons();
                return;
            }
            if (ReplayShareManager.isBusy()) {
                return;
            }
            if (ReplayShareManager.getStatus() == ReplayShareManager.ImportStatus.AWAITING_CONFIRM) {
                if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
                    handleModalButton(BTN_MODAL_CONFIRM);
                }
                return;
            }
            if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
                handleModalButton(BTN_MODAL_CONFIRM);
                return;
            }
            if (keyCode == Keyboard.KEY_BACK) {
                if (!linkDraft.isEmpty()) {
                    linkDraft = linkDraft.substring(0, linkDraft.length() - 1);
                }
                return;
            }
            boolean ctrl = Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL);
            if (ctrl && keyCode == Keyboard.KEY_V) {
                pasteIntoLinkDraft();
                return;
            }
            if (typedChar >= 33 && typedChar != 127 && linkDraft.length() < 2048) {
                linkDraft += typedChar;
            }
            return;
        }
        boolean ctrl = Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL);
        if (ctrl && keyCode == Keyboard.KEY_F) {
            searchFocused = true;
            return;
        }
        if (searchFocused) {
            if (keyCode == Keyboard.KEY_ESCAPE || keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
                searchFocused = false;
                return;
            }
            if (keyCode == Keyboard.KEY_BACK) {
                if (!searchQuery.isEmpty()) {
                    searchQuery = searchQuery.substring(0, searchQuery.length() - 1);
                    selectedIdx = 0;
                    scrollOffset = 0;
                    refreshList();
                    rebuildButtons();
                }
                return;
            }
            if (typedChar >= 32 && typedChar != 127 && searchQuery.length() < 64) {
                searchQuery += typedChar;
                selectedIdx = 0;
                scrollOffset = 0;
                refreshList();
                rebuildButtons();
            }
            return;
        }
        if (viewingFavorites && keyCode == Keyboard.KEY_BACK) {
            viewingFavorites = false;
            selectedIdx = 0;
            scrollOffset = 0;
            lastClickedRow = -1;
            refreshList();
            rebuildButtons();
            return;
        }
        if (keyCode == Keyboard.KEY_ESCAPE) {
            if (modal != ModalType.NONE) {
                modal = ModalType.NONE;
                rebuildButtons();
                return;
            }
            if (ReplayPlayer.isPlayingReplay()) {
                if (this.f_78495264.f_26407825 != null) {
                    this.f_78495264.m_52715402(null);
                } else {
                    ReplayPlayer.stopPlayback(true);
                }
            } else {
                this.f_78495264.m_52715402(parent);
            }
            return;
        }
        super.m_29116903(typedChar, keyCode);
    }

    private void clearServerIconCache() {
        try {
            if (this.f_78495264 != null && this.f_78495264.m_65924382() != null) {
                for (C_22168528 loc : serverIconTextures.values()) {
                    if (loc != null && loc != UNKNOWN_SERVER_ICON) {
                        try { this.f_78495264.m_65924382().m_85604610(loc); } catch (Throwable ignored) {}
                    }
                }
            }
        } catch (Throwable ignored) {}
        serverIconTextures.clear();
        serversDatIconLookup = null;
    }

    private void ensureServersDatLookup() {
        if (serversDatIconLookup != null) return;
        serversDatIconLookup = new HashMap<>();
        if (this.f_78495264 == null) return;
        try {
            C_57884255 sl = new C_57884255(this.f_78495264);
            int n = sl.m_39715249();
            for (int i = 0; i < n; i++) {
                C_91543234 sd = sl.m_74634226(i);
                if (sd == null || sd.f_01631523 == null) continue;
                String b64 = sd.m_93007113();
                if (b64 == null || b64.isEmpty()) continue;
                String key = normalizeServerHostKey(sd.f_01631523);
                if (!key.isEmpty()) {
                    serversDatIconLookup.putIfAbsent(key, b64);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static String normalizeServerHostKey(String ip) {
        if (ip == null) return "";
        String s = ip.trim().toLowerCase(Locale.ROOT);
        if (s.endsWith(":25565")) {
            s = s.substring(0, s.length() - 6);
        }
        return s;
    }

    private C_22168528 resolveServerIconTexture(ReplayMetadata m) {
        if (m == null || this.f_78495264 == null || this.f_78495264.m_65924382() == null) {
            return UNKNOWN_SERVER_ICON;
        }
        String b64 = m.serverIconBase64 != null ? m.serverIconBase64.trim() : "";
        if (b64.isEmpty() && m.serverIp != null && !m.serverIp.isEmpty() && !"Singleplayer".equalsIgnoreCase(m.serverIp)) {
            ensureServersDatLookup();
            String key = normalizeServerHostKey(m.serverIp);
            String found = serversDatIconLookup.get(key);
            if (found == null) {
                int colon = key.indexOf(':');
                if (colon > 0) found = serversDatIconLookup.get(key.substring(0, colon));
            }
            if (found != null) b64 = found;
        }
        if (b64.isEmpty()) {
            return UNKNOWN_SERVER_ICON;
        }
        String cacheKey = "b64:" + Integer.toHexString(b64.hashCode()) + "_" + b64.length();
        C_22168528 existing = serverIconTextures.get(cacheKey);
        if (existing != null) {
            return existing;
        }
        try {
            String clean = b64.replace("\r", "").replace("\n", "").trim();
            int comma = clean.indexOf(',');
            if (comma >= 0 && clean.substring(0, comma).contains("base64")) {
                clean = clean.substring(comma + 1);
            }
            byte[] decoded = Base64.getDecoder().decode(clean);
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(decoded));
            if (img != null && img.getWidth() > 0 && img.getHeight() > 0) {
                C_66554568 dyn = new C_66554568(img);
                C_22168528 loc = this.f_78495264.m_65924382().m_87114534("replayplus_srv_" + serverIconTextures.size(), dyn);
                serverIconTextures.put(cacheKey, loc);
                return loc;
            }
        } catch (Throwable ignored) {}
        serverIconTextures.put(cacheKey, UNKNOWN_SERVER_ICON);
        return UNKNOWN_SERVER_ICON;
    }

    private void renderServerIcon(ReplayMetadata m, int x, int y, int size) {
        C_22168528 iconLoc = resolveServerIconTexture(m);
        if (this.f_78495264 == null || this.f_78495264.m_65924382() == null) return;
        C_29058632.m_57734177(x - 1, y - 1, x + size + 1, y + size + 1, 0x33FFFFFF);
        C_37925375.m_33736929(); // enableTexture2D
        C_37925375.m_64365553(1.0f, 1.0f, 1.0f, 1.0f);
        this.f_78495264.m_65924382().m_69671809(iconLoc);
        C_37925375.m_94088189(); // enableBlend
        C_37925375.m_55656894(770, 771, 1, 0);
        C_29058632.m_38144770(x, y, 0.0f, 0.0f, size, size, (float) size, (float) size);
        C_37925375.m_72824863(); // disableBlend
        C_37925375.m_64365553(1.0f, 1.0f, 1.0f, 1.0f);
    }
}

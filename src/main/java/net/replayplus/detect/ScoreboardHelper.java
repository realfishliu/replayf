package net.replayplus.detect;

import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.C_25287165; // Score
import net.minecraft.unmapped.C_30593188; // ScoreObjective
import net.minecraft.unmapped.C_34399650; // WorldClient
import net.minecraft.unmapped.C_73166169; // Scoreboard
import net.minecraft.unmapped.C_97595263; // ScorePlayerTeam

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public final class ScoreboardHelper {
    private ScoreboardHelper() {}

    public static String stripColor(String input) {
        if (input == null || input.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '\u00a7' && i + 1 < input.length()) {
                i++;
                continue;
            }
            if (c >= ' ' && c < '\u007f') {
                sb.append(c);
            } else if (c >= '\u4e00' && c <= '\u9fff') {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }

    public static String getSidebarTitle(Minecraft mc) {
        if (mc == null || mc.f_26407825 == null) return "";
        try {
            C_34399650 world = mc.f_26407825;
            C_73166169 sb = world.m_63054104();
            return sb != null ? extractTitle(sb) : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static String extractTitle(C_73166169 sb) {
        if (sb == null) return "";
        C_30593188 obj = sb.m_63794212(1);
        return obj != null ? stripColor(obj.m_42112106()) : "";
    }

    public static List<String> extractSidebarLines(C_73166169 sb) {
        if (sb == null) return Collections.emptyList();
        C_30593188 obj = sb.m_63794212(1);
        if (obj == null) return Collections.emptyList();
        Collection<C_25287165> scores = sb.m_58722273(obj);
        if (scores == null || scores.isEmpty()) return Collections.emptyList();

        List<C_25287165> list = new ArrayList<>();
        for (C_25287165 s : scores) {
            if (s != null && s.m_94164059() != null && !s.m_94164059().startsWith("#")) {
                list.add(s);
            }
        }
        int start = Math.max(0, list.size() - 15);
        List<String> out = new ArrayList<>();
        for (int i = list.size() - 1; i >= start; i--) {
            C_25287165 s = list.get(i);
            C_97595263 team = sb.m_42132668(s.m_94164059());
            String formatted = C_97595263.m_12027240(team, s.m_94164059());
            out.add(stripColor(formatted));
        }
        return out;
    }

    public static boolean looksLikeLobby(String title, List<String> lines) {
        if (title != null) {
            String upper = title.toUpperCase(Locale.ROOT);
            if (upper.contains("HYPIXEL") || upper.contains("PROTOTYPE")) {
                return true;
            }
        }
        for (String line : lines) {
            if (line == null) continue;
            String[] parts = line.split("  ");
            if (parts.length > 1) {
                String tag = parts[1].trim();
                if (!tag.isEmpty() && (tag.charAt(0) == 'L' || tag.startsWith("lobby"))) {
                    return true;
                }
            }
            if (line.contains("Mystery Dust:") || line.contains("Achievement Points:")
                    || line.contains("Hypixel Level:") || (line.contains("Coins:") && !containsGameLine(lines))) {
                return true;
            }
            if ((line.startsWith("Total Kills:") || line.startsWith("Total Wins:")
                    || line.startsWith("Progress:")) && !containsGameLine(lines)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsGameLine(List<String> lines) {
        for (String l : lines) {
            if (l.startsWith("R Red:") || l.startsWith("B Blue:") || l.contains("Time Left:")
                    || l.contains("Opponent:") || l.startsWith("Kills:") || l.contains("Players left:")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Extracts Hypixel per-game server/instance ID from the scoreboard header date line
     * (e.g. "12/07/26 m188W" -> "m188W"). Ignores lobby tags ("L45A", "lobby3").
     */
    public static String extractHypixelGameId(List<String> lines) {
        if (lines == null || lines.isEmpty()) return "";
        for (String line : lines) {
            if (line == null || line.isEmpty()) continue;
            String trimmed = line.trim();
            // Match date prefix (MM/DD/YY or DD/MM/YY or YYYY/MM/DD) followed by whitespace and instance token
            String[] tokens = trimmed.split("\\s+");
            if (tokens.length >= 2 && tokens[0].contains("/")) {
                String candidate = tokens[1].trim();
                if (!candidate.isEmpty()
                        && candidate.charAt(0) != 'L'
                        && !candidate.toLowerCase(Locale.ROOT).startsWith("lobby")
                        && candidate.length() >= 3 && candidate.length() <= 24) {
                    return candidate;
                }
            }
        }
        return "";
    }
}

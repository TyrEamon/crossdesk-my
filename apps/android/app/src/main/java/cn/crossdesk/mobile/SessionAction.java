package cn.crossdesk.mobile;

import java.util.ArrayList;
import java.util.List;

/**
 * One entry of the session edge toolbar. Codes use the existing cross-platform wire
 * mapping, so the desktop side translates them into native chords.
 */
enum SessionAction {
    OPERATE("操作", "sliders"),
    KEYBOARD("键盘", "keyboard"),
    SHOW_DESKTOP("显示桌面", "display"),
    SHOW_WINDOWS("展开所有窗口", "stack");

    /** Wire key codes; mirrors the presets shipped by {@link RemoteShortcuts}. */
    private static final int SUPER = 91, CTRL = 17, D = 68, TAB = 9, UP = 38;

    final String label;
    final String icon;

    SessionAction(String label, String icon) {
        this.label = label;
        this.icon = icon;
    }

    String title() {
        return L10n.tr(label);
    }

    static final class Chord {
        final int key;
        final int[] modifiers;

        Chord(int key, int... modifiers) {
            this.key = key;
            this.modifiers = modifiers;
        }
    }

    /**
     * Host binding for this entry, or {@code null} when the entry is handled locally or
     * the host has no verified equivalent. Windows reuses the shipped presets; macOS uses
     * Mission Control instead of F11, and unverified desktop environments stay hidden.
     */
    Chord chord(String platform, String linuxDesktop) {
        boolean gnome = "linux".equals(platform) && "gnome".equals(linuxDesktop);
        return switch (this) {
            case SHOW_DESKTOP -> "windows".equals(platform) || gnome ? new Chord(D, SUPER) : null;
            case SHOW_WINDOWS -> switch (platform) {
                case "windows" -> new Chord(TAB, SUPER);
                case "macos" -> new Chord(UP, CTRL);
                case "linux" -> gnome ? new Chord(SUPER) : null;
                default -> null;
            };
            default -> null;
        };
    }

    /** Entries to draw for the current session, in toolbar order. */
    static List<SessionAction> visible(String platform, String linuxDesktop, boolean viewOnly) {
        List<SessionAction> result = new ArrayList<>(4);
        for (SessionAction action : values()) {
            // Viewing mode keeps the operate panel only; every other entry injects input.
            if (viewOnly && action != OPERATE) continue;
            if (action != OPERATE && action != KEYBOARD && action.chord(platform, linuxDesktop) == null) continue;
            result.add(action);
        }
        return result;
    }
}
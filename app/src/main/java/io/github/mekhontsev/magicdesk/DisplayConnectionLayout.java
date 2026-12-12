package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * What starts on each display when the user connects an external display.
 *
 * <p>The external display and the built-in display each take one role. A Linux
 * role opens {@link #linuxEntry}, a guest desktop entry whose graphics mode is a
 * whole desktop, full-screen on that display. Linux on both displays is one desktop
 * spanning them, not two sessions. The layout only describes the request; admission,
 * ordering and failures belong to the auto-start.
 */
record DisplayConnectionLayout(Role external, Role builtIn, String linuxEntry) {
    enum Role {
        /** Leave the display unchanged. */
        NONE,
        /** The ASL Desktop. */
        DESKTOP,
        /** A full-screen Linux desktop from {@link #linuxEntry}. */
        LINUX
    }

    /** Where a connection starts its role. */
    enum Placement {
        /** Only the display the user connected. */
        EXTERNAL,
        /** The connected display and the built-in display. */
        ALL
    }

    static final DisplayConnectionLayout OFF = new DisplayConnectionLayout(Role.NONE, Role.NONE, "");

    private static final String EXTERNAL = "external";
    private static final String BUILT_IN = "builtIn";
    private static final String LINUX_ENTRY = "linuxEntry";

    /** The actions Settings offers, {@link Role#NONE} first: a connection starts one role. */
    static final List<Role> ACTIONS = List.of(Role.NONE, Role.DESKTOP, Role.LINUX);

    /**
     * Settings' choice: {@code action} on the connected display, and on the built-in display
     * too for {@link Placement#ALL}. {@link Role#NONE} is {@link #OFF}.
     */
    static DisplayConnectionLayout of(final Role action, final Placement placement, final String linuxEntry) {
        if (action == null || placement == null) throw new IllegalArgumentException("action and placement are required");
        if (action == Role.NONE) return new DisplayConnectionLayout(Role.NONE, Role.NONE, linuxEntry);
        return new DisplayConnectionLayout(action, placement == Placement.ALL ? action : Role.NONE, linuxEntry);
    }

    /** The action Settings shows; a layout that leaves the connected display unchanged has none. */
    Role action() {
        return external;
    }

    /** Where Settings shows the action starting. */
    Placement placement() {
        return builtIn == Role.NONE ? Placement.EXTERNAL : Placement.ALL;
    }

    /** Whether Settings' action and placement describe this layout completely. */
    boolean isChoice() {
        return builtIn == Role.NONE || builtIn == external;
    }

    /** One display and the role it takes, in start order. */
    record Step(int displayId, Role role) { }

    DisplayConnectionLayout {
        if (external == null || builtIn == null) throw new IllegalArgumentException("display role is required");
        linuxEntry = linuxEntry == null ? "" : linuxEntry;
        if (linuxEntry.indexOf('\0') >= 0) throw new IllegalArgumentException("invalid Linux desktop entry");
    }

    boolean active() {
        return external != Role.NONE || builtIn != Role.NONE;
    }

    boolean usesLinux() {
        return external == Role.LINUX || builtIn == Role.LINUX;
    }

    /**
     * One Linux desktop extended across the external display (its primary monitor) and the
     * built-in display, instead of a separate start on each.
     */
    boolean spansLinux() {
        return external == Role.LINUX && builtIn == Role.LINUX;
    }

    DisplayConnectionLayout withLinuxEntry(final String entry) {
        return new DisplayConnectionLayout(external, builtIn, entry);
    }

    /**
     * The arriving display starts first: it is the one the user just attached.
     * The built-in display follows, so a failure there cannot delay the new output.
     */
    List<Step> steps(final int externalDisplayId) {
        if (externalDisplayId <= 0) throw new IllegalArgumentException("external display required");
        final List<Step> steps = new ArrayList<>(2);
        if (external != Role.NONE) steps.add(new Step(externalDisplayId, external));
        if (builtIn != Role.NONE) steps.add(new Step(0, builtIn));
        return List.copyOf(steps);
    }

    JSONObject toJson() throws JSONException {
        final JSONObject json = new JSONObject()
                .put(EXTERNAL, external.name())
                .put(BUILT_IN, builtIn.name());
        if (!linuxEntry.isEmpty()) json.put(LINUX_ENTRY, linuxEntry);
        return json;
    }

    /** Unknown or missing values select {@link Role#NONE}; a stored layout never starts more than it names. */
    static DisplayConnectionLayout fromJson(final JSONObject json) {
        if (json == null) return OFF;
        final String entry = json.optString(LINUX_ENTRY, "");
        return new DisplayConnectionLayout(role(json.optString(EXTERNAL, "")),
                role(json.optString(BUILT_IN, "")), entry.indexOf('\0') >= 0 ? "" : entry);
    }

    private static Role role(final String value) {
        try {
            return Role.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            return Role.NONE;
        }
    }
}

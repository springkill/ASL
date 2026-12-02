package io.github.mekhontsev.magicdesk.hosted;

/** Immutable renderer policy captured by a graphical session, including its Android outputs. */
public enum HostedRenderer {
    /** GPU when available; Linux DMA-BUFs use the Android driver, else the bundled Turnip bridge. */
    AUTOMATIC("automatic", 0),
    /** GPU through the Android driver only, including its DMA-BUF import support. */
    SYSTEM_DRIVER("system-driver", 1),
    /** GPU presentation by the Android driver; DMA-BUF import by the bundled Turnip bridge. */
    BUNDLED_TURNIP("bundled-turnip", 2),
    SOFTWARE("software", 0);

    public static final String ENVIRONMENT = "MAGICDESK_GRAPHICS_RENDERER";
    public final String id;
    private final int importDriver;

    HostedRenderer(String id, int importDriver) { this.id = id; this.importDriver = importDriver; }

    public boolean softwareOnly() { return this == SOFTWARE; }

    /** Native MdgImportDriver for Linux DMA-BUF import. */
    public int importDriver() { return importDriver; }

    public static HostedRenderer fromId(String id) {
        for (var renderer : values()) if (renderer.id.equals(id)) return renderer;
        throw new IllegalArgumentException("Unknown graphics renderer: " + id);
    }
}

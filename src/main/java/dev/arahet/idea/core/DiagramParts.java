package dev.arahet.idea.core;

/** Parts of a Codewalk diagram SVG: the boxes a click can hit carry {@code data-qualified-name}. IDE-free. */
public final class DiagramParts {
    private DiagramParts() {}

    /** True when the SVG has a part with exactly this qualified name (what a real click on that box reports). */
    public static boolean has(String svg, String part) {
        if (svg == null || part == null || part.isEmpty()) return false;
        String esc = part.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;");
        return svg.contains("data-qualified-name=\"" + esc + "\"") || svg.contains("data-qualified-name='" + esc.replace("'", "&apos;") + "'");
    }
}

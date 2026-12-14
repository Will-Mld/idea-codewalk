package dev.arahet.idea.core;

/**
 * Text from a walk file shown in Swing. A label, list or tree whose text starts with "<html>" renders it as HTML and
 * loads its images, so a walk in an untrusted repository could make the IDE fetch a URL (or, on Windows, a network
 * share) just by being listed. Such text gets an invisible zero-width space in front, which keeps it plain.
 */
public final class UiText {
    private UiText() {}

    /** Text from a file inside a tooltip (which Swing shows as HTML if it starts with "<html>"): every markup character escaped. */
    public static String escape(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }

    public static String plain(String s) {
        return s != null && s.startsWith("<") ? "​" + s : s;
    }
}

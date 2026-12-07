package dev.arahet.idea.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Minimal Server-Sent Events parser for the Codewalk player's {@code GET /api/events} stream
 * ({@code data: <json>} lines, events separated by a blank line). IDE-free, so it can be unit-checked.
 */
public final class SseParser {
    private final StringBuilder data = new StringBuilder();

    /** Feeds one line (without its line terminator). Returns the event's data when the line ends an event, else null. */
    public String feed(String line) {
        if (line == null) return null;
        if (line.isEmpty()) {
            if (data.length() == 0) return null;
            String event = data.toString();
            data.setLength(0);
            return event;
        }
        if (line.startsWith(":")) return null;                    // comment / keep-alive
        if (line.startsWith("data:")) {
            String value = line.substring(5);
            if (value.startsWith(" ")) value = value.substring(1);
            if (data.length() > 0) data.append('\n');
            data.append(value);
        }
        return null;                                              // event:, id:, retry: are not used by Codewalk
    }

    /** Convenience for tests: all complete events in a block of text. */
    public static List<String> parseAll(String text) {
        SseParser p = new SseParser();
        List<String> out = new ArrayList<>();
        for (String line : text.split("\r?\n", -1)) {
            String ev = p.feed(line);
            if (ev != null) out.add(ev);
        }
        return out;
    }
}

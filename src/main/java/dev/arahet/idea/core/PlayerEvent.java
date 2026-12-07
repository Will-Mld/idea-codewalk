package dev.arahet.idea.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;

/**
 * One event from the Codewalk player's stream, reduced to what the plugin needs: the phrase to follow (from a
 * {@code phrase} event, or the {@code current} phrase of {@code hello}), the player's state (status, current phrase,
 * walk id, position, titles) and the raw object for less common events (questions, answers). Uses only Gson.
 */
public final class PlayerEvent {
    public final String type;
    public final String status;          // playing | paused | answering | discussing | chapter-end | ... (may be null)
    public final Phrase phrase;          // null when the event carries no phrase
    public final String statePhraseId;   // the player's current phrase (state.phraseId)
    public final String scriptId;        // the walk's id (state.scriptId)
    public final int index, total;       // state.index (0-based) and state.total; -1 when absent
    public final String chapterTitle, itemTitle;
    public final String voice;           // state.voice
    public final double rate;            // state.rate; NaN when absent
    public final JsonObject raw;

    public static final class Phrase {
        public final String id, text, file;
        public final int start, end;     // 1-based, inclusive; 0 when the phrase has no code
        public final Diagram diagram;    // null when the phrase has no diagram
        Phrase(String id, String text, String file, int start, int end, Diagram diagram) {
            this.id = id; this.text = text; this.file = file; this.start = start; this.end = end; this.diagram = diagram;
        }
        public boolean hasCode() { return file != null && !file.isBlank() && start > 0; }
    }

    /** The phrase's diagram: id, served URL, labels to focus and components (qualified names or aliases) to mark. */
    public static final class Diagram {
        public final String id, title, url;
        public final List<String> focus, components;
        Diagram(String id, String title, String url, List<String> focus, List<String> components) {
            this.id = id; this.title = title; this.url = url; this.focus = focus; this.components = components;
        }
    }

    private PlayerEvent(String type, String status, Phrase phrase, String statePhraseId, String scriptId,
                        int index, int total, String chapterTitle, String itemTitle, String voice, double rate, JsonObject raw) {
        this.type = type; this.status = status; this.phrase = phrase; this.statePhraseId = statePhraseId;
        this.scriptId = scriptId; this.index = index; this.total = total; this.chapterTitle = chapterTitle;
        this.itemTitle = itemTitle; this.voice = voice; this.rate = rate; this.raw = raw;
    }

    /** Parses one SSE data payload. Returns null for unparsable input. */
    public static PlayerEvent parse(String json) {
        JsonObject ev;
        try {
            JsonElement el = JsonParser.parseString(json);
            if (!el.isJsonObject()) return null;
            ev = el.getAsJsonObject();
        } catch (RuntimeException e) {
            return null;
        }
        String type = str(ev, "type");
        String status = null, statePhraseId = null, scriptId = null, chapter = null, item = null;
        int index = -1, total = -1;
        String voice = null;
        double rate = Double.NaN;
        JsonObject state = obj(ev, "state");
        if (state != null) {
            status = str(state, "status"); statePhraseId = str(state, "phraseId"); scriptId = str(state, "scriptId");
            chapter = str(state, "chapterTitle"); item = str(state, "itemTitle");
            index = num(state, "index", -1); total = num(state, "total", -1);
            voice = str(state, "voice");
            try { if (state.has("rate") && state.get("rate").isJsonPrimitive()) rate = state.get("rate").getAsDouble(); } catch (RuntimeException ignored) {}
        }
        JsonObject ph = null;
        if ("phrase".equals(type)) ph = obj(ev, "phrase");
        else if ("hello".equals(type)) {
            JsonObject current = obj(ev, "current");
            if (current != null) ph = obj(current, "phrase");
        }
        return new PlayerEvent(type, status, ph == null ? null : phraseOf(ph), statePhraseId, scriptId, index, total, chapter, item, voice, rate, ev);
    }

    /**
     * A phrase object as in a phrase event ({@code code {file,start,end}}, {@code diagram {id,url,focus,components}})
     * or in the walk script ({@code code}, {@code diagram} id, {@code diagramFocus}, {@code diagramComponents}).
     */
    static Phrase phraseOf(JsonObject ph) {
        JsonObject code = obj(ph, "code");
        String file = code == null ? null : str(code, "file");
        int start = code == null ? 0 : num(code, "start", 0);
        int end = code == null ? 0 : Math.max(num(code, "end", 0), start);
        Diagram diagram = null;
        JsonObject d = obj(ph, "diagram");
        if (d != null) {
            String id = str(d, "id");
            diagram = new Diagram(id, str(d, "title"), str(d, "url") != null ? str(d, "url") : (id == null ? null : "/diagram/" + id + ".svg"),
                    strings(d, "focus"), strings(d, "components"));
        } else if (str(ph, "diagram") != null) {                         // walk script form
            String id = str(ph, "diagram");
            diagram = new Diagram(id, id, "/diagram/" + id + ".svg", strings(ph, "diagramFocus"), strings(ph, "diagramComponents"));
        }
        return new Phrase(str(ph, "id"), str(ph, "text"), file, start, end, diagram);
    }

    static JsonObject obj(JsonObject o, String k) {
        JsonElement e = o == null ? null : o.get(k);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }
    static String str(JsonObject o, String k) {
        JsonElement e = o == null ? null : o.get(k);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }
    static int num(JsonObject o, String k, int dflt) {
        JsonElement e = o == null ? null : o.get(k);
        try { return e != null && e.isJsonPrimitive() ? e.getAsInt() : dflt; } catch (RuntimeException ex) { return dflt; }
    }
    static List<String> strings(JsonObject o, String k) {
        List<String> out = new ArrayList<>();
        JsonElement e = o == null ? null : o.get(k);
        if (e != null && e.isJsonArray()) for (JsonElement x : (JsonArray) e) if (x.isJsonPrimitive()) out.add(x.getAsString());
        return out;
    }
}

package dev.arahet.idea.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The walk's table of contents from the player's {@code hello.outline}: chapters → items (topics) → phrases, plus
 * the walk title and the voices the player offers. IDE-free.
 */
public final class Outline {
    public record Phrase(String id, int n, String text) {}
    public record Item(String title, String firstPhrase, List<Phrase> phrases) {}
    public record Chapter(String title, String firstPhrase, List<Item> items) {}

    public final String title;
    public final List<String> voices;
    public final List<Chapter> chapters;

    private Outline(String title, List<String> voices, List<Chapter> chapters) { this.title = title; this.voices = voices; this.chapters = chapters; }

    /** From a {@code hello} event's raw object; null when it carries no outline. */
    public static Outline fromHello(JsonObject hello) {
        JsonObject o = PlayerEvent.obj(hello, "outline");
        if (o == null) return null;
        List<Chapter> chapters = new ArrayList<>();
        for (JsonElement c : arr(o, "chapters")) {
            if (!c.isJsonObject()) continue;
            JsonObject co = c.getAsJsonObject();
            List<Item> items = new ArrayList<>();
            for (JsonElement it : arr(co, "items")) {
                if (!it.isJsonObject()) continue;
                JsonObject io = it.getAsJsonObject();
                List<Phrase> phrases = new ArrayList<>();
                for (JsonElement p : arr(io, "phrases")) {
                    if (!p.isJsonObject()) continue;
                    JsonObject po = p.getAsJsonObject();
                    phrases.add(new Phrase(PlayerEvent.str(po, "id"), PlayerEvent.num(po, "n", 0), PlayerEvent.str(po, "text")));
                }
                items.add(new Item(PlayerEvent.str(io, "title"), PlayerEvent.str(io, "firstPhrase"), List.copyOf(phrases)));
            }
            chapters.add(new Chapter(PlayerEvent.str(co, "title"), PlayerEvent.str(co, "firstPhrase"), List.copyOf(items)));
        }
        return new Outline(PlayerEvent.str(o, "title"), List.copyOf(PlayerEvent.strings(o, "voices")), List.copyOf(chapters));
    }

    private static Iterable<JsonElement> arr(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonArray() ? e.getAsJsonArray() : List.of();
    }
}

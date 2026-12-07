package dev.arahet.idea.core;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.time.Instant;

/**
 * The settings export/import file (arahet-codewalk-settings-v1): application settings, this project's settings
 * (T2 session) and, only when the user chose so, the Azure key. Field values are the settings' own field names
 * (CodewalkSettings.Data, CodewalkProjectSettings.Data); unknown fields are ignored on import, missing ones keep
 * their current values (SettingsImport; the setup wizard writes only what it found and asked). IDE-free.
 */
public final class SettingsBundle {
    public static final String FORMAT = "arahet-codewalk-settings-v1";
    public final JsonObject app, project;
    public final String azureKey;           // null = the file carries no key

    private SettingsBundle(JsonObject app, JsonObject project, String azureKey) { this.app = app; this.project = project; this.azureKey = azureKey; }

    public static String toJson(JsonObject app, JsonObject project, String azureKey) {
        JsonObject o = new JsonObject();
        o.addProperty("format", FORMAT);
        o.addProperty("exportedAt", Instant.now().toString());
        o.addProperty("note", azureKey == null ? "No Azure key in this file." : "Contains the Azure Speech key: keep this file private.");
        o.add("app", app == null ? new JsonObject() : app);
        o.add("project", project == null ? new JsonObject() : project);
        if (azureKey != null && !azureKey.isBlank()) o.addProperty("azureKey", azureKey.trim());
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(o) + "\n";
    }

    /** Parses an export file; throws IllegalArgumentException with a readable reason if it isn't one. */
    public static SettingsBundle parse(String json) {
        JsonElement el;
        String text = json == null ? "" : json;
        if (text.startsWith("\uFEFF")) text = text.substring(1);       // a BOM: PowerShell 5.1 writes one with -Encoding utf8
        try { el = JsonParser.parseString(text); }
        catch (RuntimeException e) { throw new IllegalArgumentException("not JSON: " + e.getMessage()); }
        if (!el.isJsonObject()) throw new IllegalArgumentException("not a settings file");
        JsonObject o = el.getAsJsonObject();
        String format = PlayerEvent.str(o, "format");
        if (!FORMAT.equals(format)) throw new IllegalArgumentException("unknown format " + (format == null ? "(none)" : format) + "; expected " + FORMAT);
        JsonObject app = o.has("app") && o.get("app").isJsonObject() ? o.getAsJsonObject("app") : new JsonObject();
        JsonObject project = o.has("project") && o.get("project").isJsonObject() ? o.getAsJsonObject("project") : new JsonObject();
        String key = PlayerEvent.str(o, "azureKey");
        return new SettingsBundle(app, project, key == null || key.isBlank() ? null : key.trim());
    }
}

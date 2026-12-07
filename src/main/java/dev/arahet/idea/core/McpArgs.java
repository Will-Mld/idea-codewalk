package dev.arahet.idea.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.math.BigDecimal;
import java.util.regex.Pattern;

/** Arguments of a Codewalk MCP tool call with exact types (no coercion of "80" to 80, 1.5 to 1 or "yes" to true). IDE-free. */
public final class McpArgs {
    /** A clean refusal: becomes an MCP tool error with this text. */
    public static final class Refused extends Exception { public Refused(String m) { super(m); } }

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9._:-]{1,80}");

    private final JsonObject o;
    public McpArgs(JsonObject o) { this.o = o; }

    public boolean has(String key) { return o.has(key) && !o.get(key).isJsonNull(); }

    private JsonElement get(String key) throws Refused {
        if (!has(key)) throw new Refused(key + " is required");
        return o.get(key);
    }

    public String str(String key, int max) throws Refused { return str(key, max, false); }

    public String str(String key, int max, boolean mayBeEmpty) throws Refused {
        JsonElement e = get(key);
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) throw new Refused(key + " must be a string");
        String s = e.getAsString();
        if (!mayBeEmpty && s.isBlank()) throw new Refused(key + " is empty");
        if (s.length() > max) throw new Refused(key + " is longer than " + max + " characters");
        return s;
    }

    public String id(String key) throws Refused {
        String s = str(key, 80);
        if (!ID.matcher(s).matches()) throw new Refused(key + " must be letters, digits, . _ : -");
        return s;
    }

    public boolean bool(String key) throws Refused {
        JsonElement e = get(key);
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isBoolean()) throw new Refused(key + " must be true or false");
        return e.getAsBoolean();
    }

    public int port(String key) throws Refused {
        JsonElement e = get(key);
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) throw new Refused(key + " must be a whole number 1-65535");
        BigDecimal v = e.getAsBigDecimal();
        if (v.signum() <= 0 || v.compareTo(BigDecimal.valueOf(65535)) > 0 || v.stripTrailingZeros().scale() > 0)
            throw new Refused(key + " must be a whole number 1-65535");
        return v.intValueExact();
    }
}

package dev.deadbean.mcp;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Shorthand for building and reading JSON. */
final class Json {
    /** One line per message, which the stdio transport depends on. */
    static final Gson COMPACT = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();

    private Json() {
    }

    /** Builds an object from alternating keys and values. Null values are left out. */
    static JsonObject object(Object... pairs) {
        JsonObject object = new JsonObject();
        for (int i = 0; i < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                object.add((String) pairs[i], COMPACT.toJsonTree(pairs[i + 1]));
            }
        }
        return object;
    }

    static JsonArray array(Object... items) {
        JsonArray array = new JsonArray();
        for (Object item : items) {
            array.add(COMPACT.toJsonTree(item));
        }
        return array;
    }

    static JsonObject objectAt(JsonObject parent, String key) {
        return parent != null && parent.get(key) instanceof JsonObject child ? child : null;
    }

    /** A text property, or null. */
    static String textAt(JsonObject parent, String key) {
        JsonElement value = parent == null ? null : parent.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : null;
    }

    static JsonObject text(String text) {
        return object("type", "text", "text", text);
    }
}

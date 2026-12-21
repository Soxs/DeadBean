package dev.deadbean.plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/**
 * What a plugin says about itself in {@code deadbean-plugin.json}, at the root of its jar.
 *
 * @param id       lowercase letters, digits and dashes; never changes
 * @param main     class that implements {@link Plugin}
 * @param api      the {@link Plugin#API_VERSION} it was made for
 * @param requires identifiers of plugins that must be started first
 */
public record PluginInfo(String id, String name, String version, String main, int api, String description, String author,
                         String homepage, String license, List<String> requires) {
    /** Name of the descriptor inside the jar. */
    public static final String FILE = "deadbean-plugin.json";

    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]{1,63}");

    /** @throws IllegalArgumentException saying what is missing or wrong */
    public static PluginInfo parse(String json) {
        JsonObject object;
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) {
                throw new IllegalArgumentException(FILE + " must contain a JSON object");
            }
            object = parsed.getAsJsonObject();
        } catch (JsonParseException e) {
            throw new IllegalArgumentException(FILE + " is not valid JSON: " + e.getMessage(), e);
        }
        String id = required(object, "id");
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException("The id '" + id + "' must consist of lowercase letters, digits and dashes");
        }
        List<String> requires = new ArrayList<>();
        if (object.get("requires") instanceof JsonArray array) {
            array.forEach(item -> requires.add(item.getAsString()));
        }
        int api = object.has("api") ? object.get("api").getAsInt() : 1;
        return new PluginInfo(id, optional(object, "name", id), required(object, "version"), required(object, "main"), api,
                optional(object, "description", ""), optional(object, "author", ""), optional(object, "homepage", ""),
                optional(object, "license", ""), List.copyOf(requires));
    }

    private static String required(JsonObject object, String key) {
        String value = optional(object, key, "");
        if (value.isBlank()) {
            throw new IllegalArgumentException(FILE + " has no \"" + key + "\"");
        }
        return value;
    }

    private static String optional(JsonObject object, String key, String fallback) {
        JsonElement value = object.get(key);
        return value == null || !value.isJsonPrimitive() ? fallback : value.getAsString().strip();
    }

    /** Compares versions number by number, so that 1.10 is newer than 1.9. */
    public static int compareVersions(String a, String b) {
        String[] left = a.replaceFirst("^v", "").split("[.+-]");
        String[] right = b.replaceFirst("^v", "").split("[.+-]");
        for (int i = 0; i < Math.max(left.length, right.length); i++) {
            String x = i < left.length ? left[i] : "0";
            String y = i < right.length ? right[i] : "0";
            boolean numbers = x.matches("\\d{1,9}") && y.matches("\\d{1,9}");
            int result = numbers ? Integer.compare(Integer.parseInt(x), Integer.parseInt(y)) : x.compareTo(y);
            if (result != 0) {
                return result;
            }
        }
        return 0;
    }
}

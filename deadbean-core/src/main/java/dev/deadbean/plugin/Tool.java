package dev.deadbean.plugin;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.deadbean.DeadBean;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Workspace;

/**
 * Something an AI agent can do, offered over the Model Context Protocol.
 *
 * <pre>{@code
 * Tool.named("count_classes", "Counts the classes in a workspace")
 *     .text("package", "Only count classes in this package", false)
 *     .readOnly()
 *     .run(call -> call.workspace().classes(false).size() + " classes");
 * }</pre>
 *
 * @param name        lowercase with underscores
 * @param description tells the agent when and how to use it
 * @param schema      JSON Schema of the arguments
 * @param effect      how far its effects reach
 */
public record Tool(String name, String title, String description, JsonObject schema, Effect effect, Action action) {
    /** What a tool can change. Decides which access level it needs. */
    public enum Effect {
        /** Only looks. */
        READ,
        /** Changes the open workspace, which can be undone, or writes files the caller names. */
        EDIT,
        /** Runs new code on this computer or reaches other programs. */
        HOST
    }

    @FunctionalInterface
    public interface Action {
        /**
         * @return text, a {@link JsonElement}, or a {@link Result}
         * @throws Exception whose message the agent sees; throw IllegalArgumentException for wrong arguments
         */
        Object run(Call call) throws Exception;
    }

    /**
     * @param structured data that repeats the text in a form programs can use, or null
     * @param more       further content blocks as defined by MCP, such as images
     */
    public record Result(String text, JsonElement structured, List<JsonObject> more) {
        public Result(String text, JsonElement structured) {
            this(text, structured, List.of());
        }

        /** A picture, with a text that says what it shows. */
        public static Result image(String text, byte[] data, String mimeType) {
            JsonObject block = new JsonObject();
            block.addProperty("type", "image");
            block.addProperty("data", Base64.getEncoder().encodeToString(data));
            block.addProperty("mimeType", mimeType);
            return new Result(text, null, List.of(block));
        }
    }

    /** One invocation. */
    public interface Call {
        DeadBean app();

        JsonObject arguments();

        /** Reports progress and notices cancellation. */
        Work work();

        /** The workspace named by the {@code workspace} argument, or the active one. */
        Workspace workspace();

        /**
         * Asks the person for permission, if their client can do that.
         *
         * @param argument a true/false argument that gives permission in advance
         * @throws IllegalArgumentException when permission is refused, or cannot be asked for
         */
        default void confirm(String question, String argument) {
            if (!flag(argument, false)) {
                throw new IllegalArgumentException(question + " Pass " + argument + "=true to go ahead.");
            }
        }

        default boolean has(String name) {
            JsonElement value = arguments().get(name);
            return value != null && !value.isJsonNull();
        }

        default String text(String name) {
            if (!has(name)) {
                throw new IllegalArgumentException("The argument '" + name + "' is missing");
            }
            JsonElement value = arguments().get(name);
            return value.isJsonPrimitive() ? value.getAsString() : value.toString();
        }

        default String text(String name, String fallback) {
            return has(name) ? text(name) : fallback;
        }

        default int number(String name, int fallback) {
            if (!has(name)) {
                return fallback;
            }
            try {
                return arguments().get(name).getAsInt();
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("The argument '" + name + "' must be a number");
            }
        }

        default boolean flag(String name, boolean fallback) {
            return has(name) ? Boolean.parseBoolean(text(name)) : fallback;
        }

        /** A list of texts. A single text counts as a list with one item. */
        default List<String> texts(String name) {
            if (!has(name)) {
                return List.of();
            }
            JsonElement value = arguments().get(name);
            return value.isJsonArray() ? value.getAsJsonArray().asList().stream().map(item -> item.isJsonPrimitive() ? item.getAsString() : item.toString()).toList()
                    : List.of(value.getAsString());
        }
    }

    public static Builder named(String name, String description) {
        return new Builder(name, description);
    }

    /** Describes a tool step by step. */
    public static final class Builder {
        private final String name;
        private final String description;
        private final Map<String, JsonObject> properties = new LinkedHashMap<>();
        private final JsonArray required = new JsonArray();
        private String title;
        private Effect effect = Effect.EDIT;

        private Builder(String name, String description) {
            if (!name.matches("[a-zA-Z0-9_.-]{1,64}")) {
                throw new IllegalArgumentException("Tool names consist of letters, digits, underscores and dashes: " + name);
            }
            this.name = name;
            this.description = description;
            this.title = Character.toUpperCase(name.charAt(0)) + name.substring(1).replace('_', ' ');
        }

        public Builder title(String text) {
            title = text;
            return this;
        }

        private Builder property(String key, String type, String about, boolean isRequired) {
            JsonObject property = new JsonObject();
            property.addProperty("type", type);
            property.addProperty("description", about);
            return property(key, property, isRequired);
        }

        /** An argument with a schema of its own. */
        public Builder property(String key, JsonObject schema, boolean isRequired) {
            properties.put(key, schema);
            if (isRequired) {
                required.add(key);
            }
            return this;
        }

        public Builder text(String key, String about, boolean isRequired) {
            return property(key, "string", about, isRequired);
        }

        public Builder number(String key, String about, boolean isRequired) {
            return property(key, "integer", about, isRequired);
        }

        public Builder flag(String key, String about) {
            return property(key, "boolean", about, false);
        }

        public Builder choice(String key, String about, boolean isRequired, String... options) {
            property(key, "string", about, isRequired);
            JsonArray values = new JsonArray();
            List.of(options).forEach(values::add);
            properties.get(key).add("enum", values);
            return this;
        }

        public Builder texts(String key, String about, boolean isRequired) {
            property(key, "array", about, isRequired);
            JsonObject items = new JsonObject();
            items.addProperty("type", "string");
            properties.get(key).add("items", items);
            return this;
        }

        /** The tool only looks at things. */
        public Builder readOnly() {
            effect = Effect.READ;
            return this;
        }

        /** The tool runs code or reaches other programs. */
        public Builder reachesHost() {
            effect = Effect.HOST;
            return this;
        }

        public Tool run(Action action) {
            JsonObject all = new JsonObject();
            properties.forEach(all::add);
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "object");
            schema.add("properties", all);
            if (!required.isEmpty()) {
                schema.add("required", required);
            }
            schema.addProperty("additionalProperties", false);
            return new Tool(name, title, description, schema, effect, action);
        }
    }
}

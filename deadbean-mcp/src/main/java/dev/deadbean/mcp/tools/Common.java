package dev.deadbean.mcp.tools;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.deadbean.plugin.Tool;
import dev.deadbean.search.SearchService;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Entry;
import dev.deadbean.workspace.Lookup;
import dev.deadbean.workspace.Workspace;

/** Arguments that many tools share. */
final class Common {
    private static final String CLASS = "Class name, such as com.example.Main. The short name is enough when only one class has it";
    private static final String MEMBER = "Method or field, written as name, name(int, String) or name(I)V";
    private static final Pattern RANGE = Pattern.compile("(\\d+)\\s*(?:-|\\.\\.|,|:)\\s*(\\d*)");

    private Common() {
    }

    /** Adds the argument that every tool working on an open program has. */
    static Tool.Builder inWorkspace(Tool.Builder tool) {
        return tool.text("workspace", "Handle such as w1. By default the program that was opened last", false);
    }

    static Tool.Builder withClass(String name, String description) {
        return Tool.named(name, description).text("class", CLASS, true);
    }

    static Tool.Builder withMember(String name, String description, boolean memberRequired) {
        return withClass(name, description).text("member", memberRequired ? MEMBER : MEMBER + ". Leave it out for the whole class", memberRequired);
    }

    static Lookup.Target target(Tool.Call call) {
        return Lookup.find(call.workspace(), call.text("class"), call.text("member", null));
    }

    /** Like {@link #target}, for tools that need a method. */
    static Lookup.Target method(Tool.Call call) {
        return Lookup.findMethod(call.workspace(), call.text("class"), call.text("member", null));
    }

    static SearchService.Scope scope(Tool.Call call) {
        return new SearchService.Scope(call.text("package", null), true);
    }

    /** A path argument, as people and programs write them. */
    static Path path(Tool.Call call, String name) {
        return path(call.text(name));
    }

    static Path path(String written) {
        String text = written.strip();
        if (text.length() > 1 && text.startsWith("\"") && text.endsWith("\"")) {
            text = text.substring(1, text.length() - 1);
        }
        try {
            if (text.startsWith("file:")) {
                return Path.of(URI.create(text));
            }
            if (text.equals("~") || text.startsWith("~/") || text.startsWith("~\\")) {
                text = System.getProperty("user.home") + text.substring(1);
            }
            return Path.of(text).toAbsolutePath().normalize();
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("'" + written + "' is not a path");
        }
    }

    /** Asks before something that exists is replaced. */
    static void confirmReplacing(Tool.Call call, Path target) {
        if (Files.exists(target)) {
            call.confirm(target + " already exists. Replace it?", "overwrite");
        }
    }

    /** A place for a file inside the opened program. The entry is null when nothing is there yet. */
    record Place(Container container, String path, Entry entry) {
        Place require() {
            if (entry == null) {
                List<String> known = new ArrayList<>(container.entries().keySet());
                String closest = Names.closest(path, known);
                throw new IllegalArgumentException("There is no file " + path + " in " + container.name() + (closest == null ? "" : "; did you mean " + closest + "?"));
            }
            return this;
        }
    }

    /** Finds a file by its path. Files in archives inside the program are written {@code inner.jar!/path}. */
    static Place place(Workspace workspace, String written) {
        String path = written.strip().replace('\\', '/').replaceFirst("^/+", "");
        int separator = path.lastIndexOf("!/");
        Container container = workspace.primary();
        if (separator >= 0) {
            String archive = path.substring(0, separator);
            path = path.substring(separator + 2);
            container = workspace.embedded().stream().filter(inner -> inner.id().equals(archive)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("There is no archive " + archive + " in " + workspace.name()));
        }
        return new Place(container, path, container.entry(path));
    }

    /** Cuts a range such as {@code 100-200} out of a text and says so. Returns the whole text when no range is given. */
    static String lines(Tool.Call call, String text) {
        String range = call.text("lines", null);
        if (range == null || range.isBlank()) {
            return text;
        }
        Matcher matcher = RANGE.matcher(range.strip());
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Write lines as a range, such as 100-200");
        }
        String[] lines = text.split("\n", -1);
        int first = Math.max(1, Integer.parseInt(matcher.group(1)));
        int last = matcher.group(2).isEmpty() ? lines.length : Math.min(lines.length, Integer.parseInt(matcher.group(2)));
        if (first > lines.length || last < first) {
            throw new IllegalArgumentException("The text has " + lines.length + " lines");
        }
        return String.join("\n", List.of(lines).subList(first - 1, last)) + "\n\n[Lines " + first + " to " + last + " of " + lines.length + "]";
    }

    /** Thrown for problems the caller can fix, with nothing changed. */
    static IllegalArgumentException refused(String text) {
        return new IllegalArgumentException(text.stripTrailing());
    }
}

package dev.deadbean.mcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.deadbean.DeadBean;
import dev.deadbean.Guides;
import dev.deadbean.decompile.Decompiler;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Workspace;

/** Ready-made requests a person can pick in their client, and suggestions while they fill them in. */
final class Prompts {
    private record Argument(String name, String description, boolean required) {
    }

    private record Prompt(String title, String description, List<Argument> arguments, String text) {
    }

    private static final Map<String, Prompt> PROMPTS = new LinkedHashMap<>();

    static {
        PROMPTS.put("analyze", new Prompt("Analyze a program", "Find out what a program does and whether it looks safe",
                List.of(new Argument("file", "Path of the jar, class file or folder", true)), """
                Analyze the program at {file} with DeadBean.

                1. Open it and read the overview.
                2. Follow the entry points and decompile what they lead to. Look closely at everything listed under what it can do, \
                and check with usages and call_graph when and why that code runs.
                3. If it is obfuscated, run deobfuscate and continue with the result.

                Then tell me: what the program is for, how it is built, which data it reads and where it sends it, and anything that is \
                unusual or risky. Name the classes and methods that back up each finding, and say what you could not determine."""));
        PROMPTS.put("deobfuscate", new Prompt("Deobfuscate a program", "Make obfuscated code readable and give it meaningful names",
                List.of(new Argument("file", "Path of the obfuscated file", true)), """
                Make the program at {file} readable with DeadBean.

                1. Open it and read the overview to see how it is protected.
                2. Run deobfuscate. Look at a few of the largest classes to see whether strings and control flow are clear now. If strings are \
                still encrypted, find the method that decrypts them and try it with run_method.
                3. Apply suggest_names for a first set of names.
                4. Work from the entry points outwards: understand a class, then rename it and its members after what they do.

                Save the result next to the original with the ending -readable.jar, and save the mappings too. Finish with a summary of what \
                the program does and what is still unclear."""));
        PROMPTS.put("explain", new Prompt("Explain a class or method", "A clear explanation of one piece of code",
                List.of(new Argument("class", "Class name", true), new Argument("member", "Method or field, if it is only about that", false)), """
                Explain {class} {member} from the open workspace. Decompile it, look at what it calls and at who uses it, and describe in \
                plain words what it does, what it expects, what it returns and what else it changes. Point out anything surprising."""));
        PROMPTS.put("change", new Prompt("Change what a program does", "Patch behaviour without the original source",
                List.of(new Argument("goal", "What should be different", true)), """
                Change the program in the open workspace so that: {goal}

                Find the code responsible with search and usages, and make sure it is the only place. Make the smallest change that works, \
                preferably with edit_method. Read the changed method again afterwards to confirm it. Then show me what you changed with \
                compare, and ask me where to save it."""));
        PROMPTS.put("carry_names", new Prompt("Carry names to a new version", "Use the names of an old version for a new one",
                List.of(new Argument("old", "File or workspace with the good names", true), new Argument("new", "File of the new version", true)), """
                Open {old} and {new} with DeadBean and use match_versions to give the new version the names of the old one. Report how many \
                classes were recognized. For unmatched classes that look important, compare them by hand and rename them where you are sure."""));
        PROMPTS.put("write_plugin", new Prompt("Write a plugin", "Extend DeadBean with something new",
                List.of(new Argument("idea", "What the plugin should do", true)), """
                Write a DeadBean plugin that does this: {idea}

                Read the plugins guide with the help tool first. Create the project with plugin_create, write the code, then build and install \
                it with plugin_build and try it out. Fix what does not work before you tell me how to use it."""));
    }

    private final DeadBean app;

    Prompts(DeadBean app) {
        this.app = app;
    }

    JsonObject list() {
        JsonArray list = new JsonArray();
        PROMPTS.forEach((name, prompt) -> list.add(Json.object("name", name, "title", prompt.title(), "description", prompt.description(), "arguments", prompt.arguments())));
        return Json.object("prompts", list);
    }

    JsonObject get(JsonObject params) {
        String name = Json.textAt(params, "name");
        Prompt prompt = name == null ? null : PROMPTS.get(name);
        if (prompt == null) {
            throw new RpcException(RpcException.INVALID_PARAMS, "Unknown prompt: " + name);
        }
        JsonObject arguments = Json.objectAt(params, "arguments");
        String text = prompt.text();
        for (Argument argument : prompt.arguments()) {
            String value = Json.textAt(arguments, argument.name());
            if (value == null && argument.required()) {
                throw new RpcException(RpcException.INVALID_PARAMS, "The argument '" + argument.name() + "' is missing");
            }
            text = text.replace("{" + argument.name() + "}", value == null ? "" : value);
        }
        return Json.object("description", prompt.description(), "messages", Json.array(Json.object("role", "user", "content", Json.text(text.replaceAll(" {2,}", " ")))));
    }

    /** Suggestions for an argument of a prompt, or for a variable in a resource address. */
    JsonObject complete(JsonObject params, Resources resources) {
        JsonObject reference = Json.objectAt(params, "ref");
        JsonObject argument = Json.objectAt(params, "argument");
        String name = Json.textAt(argument, "name");
        String value = Json.textAt(argument, "value");
        if (reference == null || name == null || value == null) {
            throw new RpcException(RpcException.INVALID_PARAMS, "The request needs ref and argument");
        }
        if ("ref/prompt".equals(Json.textAt(reference, "type")) && !PROMPTS.containsKey(String.valueOf(Json.textAt(reference, "name")))) {
            throw new RpcException(RpcException.INVALID_PARAMS, "Unknown prompt: " + Json.textAt(reference, "name"));
        }
        List<String> candidates = new ArrayList<>();
        Workspace active = app.active();
        switch (name) {
            case "class" -> {
                if (active != null) {
                    active.classes(false).stream().map(ClassEntry::name).map(Names::dotted).forEach(candidates::add);
                }
            }
            case "member" -> {
                String type = Json.textAt(Json.objectAt(Json.objectAt(params, "context"), "arguments"), "class");
                Workspace.Location location = active == null || type == null ? null : active.find(Names.internal(type));
                if (location != null) {
                    location.entry().info().methods().forEach(method -> candidates.add(method.name()));
                    location.entry().info().fields().forEach(field -> candidates.add(field.name()));
                }
            }
            case "path" -> {
                if (active != null) {
                    active.primary().files().forEach(file -> candidates.add(file.path()));
                }
            }
            case "workspace", "old" -> app.workspaces().forEach(workspace -> candidates.add(workspace.id()));
            case "topic" -> candidates.addAll(Guides.topics());
            case "engine" -> app.decompilers().engines().stream().map(Decompiler::id).forEach(candidates::add);
            default -> {
            }
        }
        String wanted = value.toLowerCase(Locale.ROOT);
        List<String> matching = candidates.stream().distinct().filter(candidate -> candidate.toLowerCase(Locale.ROOT).contains(wanted))
                .sorted((a, b) -> Boolean.compare(!a.toLowerCase(Locale.ROOT).startsWith(wanted), !b.toLowerCase(Locale.ROOT).startsWith(wanted))).toList();
        List<String> shown = matching.subList(0, Math.min(100, matching.size()));
        return Json.object("completion", Json.object("values", shown, "total", matching.size(), "hasMore", matching.size() > shown.size()));
    }
}

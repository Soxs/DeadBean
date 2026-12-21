package dev.deadbean.mcp.tools;

import java.util.ArrayList;
import java.util.List;

import dev.deadbean.Guides;
import dev.deadbean.plugin.Tool;
import dev.deadbean.util.Names;

/** Every tool that comes with DeadBean, in the order in which work usually proceeds. */
public final class BuiltInTools {
    private BuiltInTools() {
    }

    public static List<Tool> create() {
        List<Tool> tools = new ArrayList<>();
        tools.addAll(WorkspaceTools.opening());
        tools.addAll(ReadTools.create());
        tools.addAll(SearchTools.create());
        tools.addAll(EditTools.create());
        tools.addAll(NameTools.create());
        tools.addAll(CodeTools.create());
        tools.addAll(WorkspaceTools.saving());
        tools.addAll(HostTools.create());
        tools.add(help());
        return List.copyOf(tools);
    }

    private static Tool help() {
        StringBuilder topics = new StringBuilder("Explains how to use DeadBean. Read the guide before you write assembly, queries, scripts or plugins. Topics:");
        Guides.topics().forEach(topic -> topics.append(' ').append(topic).append(" (").append(Guides.title(topic)).append(")").append(';'));
        return Tool.named("help", topics.substring(0, topics.length() - 1))
                .choice("topic", "What to explain", true, Guides.topics().toArray(String[]::new))
                .readOnly()
                .run(call -> {
                    String text = Guides.text(call.text("topic"));
                    if (text == null) {
                        throw new IllegalArgumentException("There is no such topic; use " + Names.preview(Guides.topics(), 20));
                    }
                    return text;
                });
    }
}

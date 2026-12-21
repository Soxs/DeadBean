package dev.deadbean.script;

import java.util.List;

import dev.deadbean.DeadBean;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Workspace;

/** What a script can use, under the name {@code ctx}. */
public interface ScriptContext {
    DeadBean app();

    /** The workspace the script was started for. */
    Workspace workspace();

    List<String> arguments();

    /** Reports progress and notices cancellation. Long loops should call {@code ctx.work().check()}. */
    Work work();

    /** Adds a line to the script's output. */
    void print(Object line);
}

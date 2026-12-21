package dev.deadbean.ui;

import java.awt.EventQueue;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.atomic.AtomicReference;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import dev.deadbean.plugin.MenuAction;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.Workspace;

/** What a plugin gets to know about a click, and what it can do in return. Usable from any thread. */
record PluginTarget(Workbench bench, Workspace workspace, String className, String member) implements MenuAction.Target {
    @Override
    public void showText(String title, String text) {
        SwingUtilities.invokeLater(() -> bench.editors.open(TextEditor.plain(title, text, workspace)));
    }

    @Override
    public void message(String text) {
        SwingUtilities.invokeLater(() -> bench.status(text));
    }

    @Override
    public String ask(String question, String suggestion) {
        AtomicReference<String> answer = new AtomicReference<>();
        Runnable show = () -> answer.set((String) JOptionPane.showInputDialog(bench.frame, question, "Plugin", JOptionPane.QUESTION_MESSAGE, null, null, suggestion));
        if (EventQueue.isDispatchThread()) {
            show.run();
        } else {
            try {
                SwingUtilities.invokeAndWait(show);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (InvocationTargetException e) {
                throw new IllegalStateException(e.getCause());
            }
        }
        return answer.get();
    }

    @Override
    public void openClass(String type, String wanted) {
        int open = wanted == null ? -1 : wanted.indexOf('(');
        SwingUtilities.invokeLater(() -> bench.openDeclaration(workspace, Names.internal(type), wanted == null ? null : open < 0 ? wanted : wanted.substring(0, open), open < 0 ? null : wanted.substring(open)));
    }
}

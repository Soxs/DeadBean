package dev.deadbean.ui;

import java.awt.Dimension;
import java.util.function.Consumer;
import java.util.function.Function;

import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JEditorPane;

import dev.deadbean.workspace.Workspace;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;

/** Text to read: reports, guides, differences and what plugins have to say. */
final class TextEditor implements Editor {
    private final String title;
    private final Icon icon;
    private final Workspace workspace;
    private final JComponent component;

    private TextEditor(String title, Icon icon, Workspace workspace, JComponent component) {
        this.title = title;
        this.icon = icon;
        this.workspace = workspace;
        this.component = component;
    }

    static TextEditor plain(String title, String text, Workspace workspace) {
        CodeArea area = new CodeArea(SyntaxConstants.SYNTAX_STYLE_NONE, false);
        area.setText(text);
        return new TextEditor(title, Icons.FILE, workspace, area);
    }

    static TextEditor java(String title, String text, Workspace workspace) {
        CodeArea area = new CodeArea(SyntaxConstants.SYNTAX_STYLE_JAVA, false);
        area.setText(text);
        return new TextEditor(title, Icons.FILE, workspace, area);
    }

    static TextEditor markdown(String title, String text, Workspace workspace, Function<String, String> link, Consumer<String> follow) {
        JEditorPane pane = Markdown.pane(text, link, follow);
        JComponent scroll = Swing.scroll(pane);
        scroll.setPreferredSize(new Dimension(700, 600));
        return new TextEditor(title, Icons.LIST, workspace, scroll);
    }

    static TextEditor difference(String title, String unified, Workspace workspace) {
        DiffArea area = new DiffArea();
        area.show(unified);
        return new TextEditor(title, Icons.COMPARE, workspace, area);
    }

    @Override
    public JComponent component() {
        return component;
    }

    @Override
    public String title() {
        return title;
    }

    @Override
    public Icon icon() {
        return icon;
    }

    @Override
    public String explanation() {
        return workspace == null ? title : title + ", " + workspace.name();
    }

    @Override
    public Workspace workspace() {
        return workspace;
    }
}

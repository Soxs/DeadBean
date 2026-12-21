package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Color;

import javax.swing.JPanel;
import javax.swing.text.BadLocationException;

import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;

/** A comparison in unified form, with added and removed lines in colour. */
final class DiffArea extends JPanel {
    private final CodeArea area = new CodeArea(SyntaxConstants.SYNTAX_STYLE_JAVA, false);

    DiffArea() {
        super(new BorderLayout());
        area.editor().setHighlightCurrentLine(false);
        area.editor().setCodeFoldingEnabled(false);
        add(area);
    }

    void show(String unified) {
        RSyntaxTextArea editor = area.editor();
        editor.removeAllLineHighlights();
        area.setText(unified);
        String[] lines = unified.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            Color color = lines[i].startsWith("@@") || lines[i].startsWith("--- ") || lines[i].startsWith("+++ ") ? Themes.color("diff.header")
                    : lines[i].startsWith("+") ? Themes.color("diff.added") : lines[i].startsWith("-") ? Themes.color("diff.removed") : null;
            if (color != null) {
                try {
                    editor.addLineHighlight(i, color);
                } catch (BadLocationException e) {
                    return;
                }
            }
        }
    }
}

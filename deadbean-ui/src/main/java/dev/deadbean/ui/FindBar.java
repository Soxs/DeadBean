package dev.deadbean.ui;

import java.awt.FlowLayout;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;

import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rtextarea.SearchContext;
import org.fife.ui.rtextarea.SearchEngine;
import org.fife.ui.rtextarea.SearchResult;

/** Finds text in one editor. */
final class FindBar extends JPanel {
    private final RSyntaxTextArea editor;
    private final JTextField text = new JTextField(28);
    private final JToggleButton matchCase = toggle("Aa", "Match case");
    private final JToggleButton words = toggle("W", "Whole words");
    private final JToggleButton regex = toggle(".*", "Regular expression");
    private final JLabel count = new JLabel();

    FindBar(RSyntaxTextArea editor) {
        super(new FlowLayout(FlowLayout.LEADING, 4, 4));
        this.editor = editor;
        setVisible(false);
        setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Themes.color("line")));
        text.putClientProperty("JTextField.placeholderText", "Find in this text");
        text.putClientProperty("JTextField.leadingIcon", Icons.SEARCH);
        text.putClientProperty("JTextField.showClearButton", true);
        add(text);
        add(matchCase);
        add(words);
        add(regex);
        add(button(Icons.UP, "Previous match (Shift+Enter)", () -> next(false)));
        add(button(Icons.DOWN, "Next match (Enter)", () -> next(true)));
        add(count);
        add(button(Icons.CLOSE, "Close (Esc)", this::close));
        text.getDocument().addDocumentListener(Swing.onChange(this::mark));
        matchCase.addActionListener(e -> mark());
        words.addActionListener(e -> mark());
        regex.addActionListener(e -> mark());
        key(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "next", () -> next(true));
        key(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, KeyEvent.SHIFT_DOWN_MASK), "previous", () -> next(false));
        key(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "close", this::close);
        editor.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_F3, 0), "findNext");
        editor.getActionMap().put("findNext", Swing.action(() -> next(true)));
        editor.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_F3, KeyEvent.SHIFT_DOWN_MASK), "findPrevious");
        editor.getActionMap().put("findPrevious", Swing.action(() -> next(false)));
        editor.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "closeFind");
        editor.getActionMap().put("closeFind", Swing.action(() -> {
            if (isVisible()) {
                close();
            }
        }));
    }

    private static JToggleButton toggle(String label, String explanation) {
        JToggleButton button = new JToggleButton(label);
        button.setToolTipText(explanation);
        button.putClientProperty("JButton.buttonType", "toolBarButton");
        button.setFocusable(false);
        return button;
    }

    private static JButton button(Icon icon, String explanation, Runnable action) {
        JButton button = Swing.toolButton(icon, explanation, action);
        button.setFocusable(false);
        return button;
    }

    private void key(KeyStroke key, String name, Runnable action) {
        text.getInputMap().put(key, name);
        text.getActionMap().put(name, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                action.run();
            }
        });
    }

    void open(String selected) {
        setVisible(true);
        if (selected != null && !selected.isBlank() && selected.indexOf('\n') < 0) {
            text.setText(selected);
        }
        text.selectAll();
        text.requestFocusInWindow();
        mark();
    }

    private void close() {
        setVisible(false);
        SearchEngine.markAll(editor, new SearchContext());
        editor.requestFocusInWindow();
    }

    private SearchContext context() {
        SearchContext context = new SearchContext(text.getText(), matchCase.isSelected());
        context.setWholeWord(words.isSelected());
        context.setRegularExpression(regex.isSelected());
        context.setSearchWrap(true);
        context.setMarkAll(true);
        return context;
    }

    private boolean isValidPattern() {
        if (!regex.isSelected()) {
            return true;
        }
        try {
            Pattern.compile(text.getText());
            return true;
        } catch (PatternSyntaxException e) {
            count.setText(e.getDescription());
            return false;
        }
    }

    private void mark() {
        text.putClientProperty("JComponent.outline", null);
        if (text.getText().isEmpty()) {
            SearchEngine.markAll(editor, new SearchContext());
            count.setText("");
            return;
        }
        if (!isValidPattern()) {
            text.putClientProperty("JComponent.outline", "error");
            return;
        }
        int found = SearchEngine.markAll(editor, context()).getMarkedCount();
        count.setText(found == 0 ? "No matches" : found == 1 ? "1 match" : found + " matches");
        text.putClientProperty("JComponent.outline", found == 0 ? "warning" : null);
    }

    private void next(boolean forward) {
        if (text.getText().isEmpty() || !isValidPattern()) {
            return;
        }
        SearchContext context = context();
        context.setSearchForward(forward);
        SearchResult result = SearchEngine.find(editor, context);
        if (result.wasFound() && result.isWrapped()) {
            count.setText(forward ? "Continued from the top" : "Continued from the end");
        }
    }
}

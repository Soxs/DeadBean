package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Font;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.HyperlinkEvent;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultHighlighter;
import javax.swing.text.Highlighter;

import dev.deadbean.asm.Diagnostic;
import dev.deadbean.decompile.Symbol;
import org.fife.ui.rsyntaxtextarea.ErrorStrip;
import org.fife.ui.rsyntaxtextarea.LinkGeneratorResult;
import org.fife.ui.rsyntaxtextarea.RSyntaxDocument;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;
import org.fife.ui.rsyntaxtextarea.Token;
import org.fife.ui.rsyntaxtextarea.parser.AbstractParser;
import org.fife.ui.rsyntaxtextarea.parser.DefaultParseResult;
import org.fife.ui.rsyntaxtextarea.parser.DefaultParserNotice;
import org.fife.ui.rsyntaxtextarea.parser.ParseResult;
import org.fife.ui.rsyntaxtextarea.parser.ParserNotice;
import org.fife.ui.rtextarea.RTextScrollPane;

/** A text editor for code, with everything around it: line numbers, search bar and problem marks. */
final class CodeArea extends JPanel {
    private final Editor editor = new Editor();
    private final RTextScrollPane scroll = new RTextScrollPane(editor);
    private final FindBar find = new FindBar(editor);
    private final Problems problems = new Problems();
    private final List<Object> occurrences = new ArrayList<>();
    private IntFunction<Symbol> symbols = offset -> null;
    private IntFunction<Symbol> links = offset -> null;
    private Consumer<Symbol> follow = symbol -> { };
    private IntConsumer zoomed = size -> { };

    CodeArea(String syntax, boolean editable) {
        super(new BorderLayout());
        editor.setSyntaxEditingStyle(syntax);
        editor.setEditable(editable);
        editor.setCodeFoldingEnabled(syntax.equals(SyntaxConstants.SYNTAX_STYLE_JAVA));
        editor.setTabSize(4);
        editor.setTabsEmulated(true);
        editor.setMarkOccurrences(false);
        editor.setBracketMatchingEnabled(true);
        editor.setPaintMatchedBracketPair(true);
        editor.setAnimateBracketMatching(false);
        editor.setAutoIndentEnabled(true);
        editor.setAntiAliasingEnabled(true);
        editor.setPopupMenu(null);
        editor.setMargin(new Insets(4, 8, 4, 8));
        editor.addParser(problems);
        editor.setHyperlinksEnabled(true);
        editor.setLinkScanningMask(Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx());
        editor.setLinkGenerator((area, offset) -> {
            Symbol symbol = links.apply(offset);
            return symbol == null ? null : new LinkGeneratorResult() {
                @Override
                public HyperlinkEvent execute() {
                    follow.accept(symbol);
                    return null;
                }

                @Override
                public int getSourceOffset() {
                    return symbol.start();
                }
            };
        });
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setLineNumbersEnabled(true);
        scroll.setFoldIndicatorEnabled(true);
        add(scroll, BorderLayout.CENTER);
        ErrorStrip strip = new ErrorStrip(editor);
        strip.setShowMarkedOccurrences(false);
        add(strip, BorderLayout.LINE_END);
        add(find, BorderLayout.PAGE_END);
        bind(KeyEvent.VK_F, "find", () -> find.open(editor.getSelectedText()));
        bind(KeyEvent.VK_EQUALS, "larger", () -> zoom(1));
        bind(KeyEvent.VK_PLUS, "larger2", () -> zoom(1));
        bind(KeyEvent.VK_ADD, "larger3", () -> zoom(1));
        bind(KeyEvent.VK_MINUS, "smaller", () -> zoom(-1));
        bind(KeyEvent.VK_SUBTRACT, "smaller2", () -> zoom(-1));
        scroll.addMouseWheelListener(e -> {
            if ((e.getModifiersEx() & Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()) != 0) {
                zoom(e.getWheelRotation() < 0 ? 1 : -1);
                e.consume();
            }
        });
        updateTheme();
    }

    /** RSTA's area with colours that depend on what a name stands for. */
    private final class Editor extends RSyntaxTextArea {
        @Override
        public Color getForegroundForToken(Token token) {
            if (token.getType() == Token.IDENTIFIER || token.getType() == Token.FUNCTION || token.getType() == Token.DATA_TYPE) {
                Symbol symbol = symbols.apply(token.getOffset());
                if (symbol != null) {
                    switch (symbol.kind()) {
                        case CLASS:
                            return Themes.color("syntax.type");
                        case METHOD:
                            return Themes.color(symbol.name().equals("<init>") ? "syntax.type" : "syntax.method");
                        case FIELD:
                            return Themes.color("syntax.field");
                        default:
                            return Themes.color("syntax.text");
                    }
                }
            }
            return super.getForegroundForToken(token);
        }

        @Override
        public void updateUI() {
            super.updateUI();
            if (problems != null) {
                SwingUtilities.invokeLater(CodeArea.this::updateTheme);
            }
        }
    }

    /** Shows problems found elsewhere, such as by the compiler. */
    private final class Problems extends AbstractParser {
        private final DefaultParseResult result = new DefaultParseResult(this);

        void show(List<Diagnostic> diagnostics) {
            result.clearNotices();
            for (Diagnostic problem : diagnostics) {
                int line = Math.clamp(problem.line() - 1, 0, Math.max(0, editor.getLineCount() - 1));
                int start = offset(problem.line(), problem.column());
                int length = Math.max(1, Math.min(problem.length(), lineEnd(line) - start));
                DefaultParserNotice notice = new DefaultParserNotice(this, problem.message() + (problem.hint() == null ? "" : "\n" + problem.hint()), line, start, length);
                notice.setLevel(problem.isError() ? ParserNotice.Level.ERROR : ParserNotice.Level.WARNING);
                notice.setColor(Themes.color(problem.isError() ? "bad" : "warning"));
                result.addNotice(notice);
            }
            editor.forceReparsing(this);
        }

        @Override
        public ParseResult parse(RSyntaxDocument document, String style) {
            return result;
        }
    }

    private void bind(int key, String name, Runnable action) {
        editor.getInputMap().put(KeyStroke.getKeyStroke(key, Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()), name);
        editor.getActionMap().put(name, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                action.run();
            }
        });
    }

    private void zoom(int difference) {
        Themes.setCodeSize(Themes.codeSize() + difference);
        updateTheme();
        zoomed.accept(Themes.codeSize());
    }

    void onZoom(IntConsumer listener) {
        zoomed = listener;
    }

    /** Applies colours and font size again. */
    void updateTheme() {
        Font font = Themes.code();
        int caret = editor.getCaretPosition();
        editor.setSyntaxScheme(Themes.scheme());
        editor.setFont(font);
        editor.setBackground(Themes.color("surface"));
        editor.setForeground(Themes.color("syntax.text"));
        editor.setCaretColor(Themes.color("good"));
        editor.setCurrentLineHighlightColor(Themes.color("editor.caretLine"));
        editor.setSelectionColor(Themes.color("editor.selection"));
        editor.setMatchedBracketBGColor(Themes.color("editor.bracket"));
        editor.setMatchedBracketBorderColor(null);
        editor.setHyperlinkForeground(Themes.color("good"));
        editor.setMarkAllHighlightColor(Themes.color("editor.found"));
        editor.setTabLineColor(Themes.color("editor.indent"));
        editor.setPaintTabLines(true);
        scroll.getGutter().setBackground(Themes.color("surface"));
        scroll.getGutter().setLineNumberColor(Themes.color("editor.gutter"));
        scroll.getGutter().setCurrentLineNumberColor(Themes.color("muted"));
        scroll.getGutter().setLineNumberFont(font.deriveFont(font.getSize2D() - 1));
        scroll.getGutter().setBorderColor(Themes.color("surface"));
        scroll.getGutter().setFoldBackground(Themes.color("surface"));
        scroll.getGutter().setArmedFoldBackground(Themes.color("surface"));
        scroll.getGutter().setFoldIndicatorForeground(Themes.color("editor.gutter"));
        scroll.getGutter().setFoldIndicatorArmedForeground(Themes.color("good"));
        if (caret <= editor.getDocument().getLength()) {
            editor.setCaretPosition(caret);
        }
        revalidate();
        repaint();
    }

    // ---- content

    RSyntaxTextArea editor() {
        return editor;
    }

    String text() {
        return editor.getText();
    }

    /** Replaces the text without leaving a trace in the undo history. */
    void setText(String text) {
        clearOccurrences();
        problems.show(List.of());
        editor.setText(text);
        editor.discardAllEdits();
        editor.setCaretPosition(0);
    }

    /**
     * @param symbols finds what is at an offset to give it a colour, or returns null. Called for every word on screen
     * @param links   finds what a click leads to, or returns null
     */
    void setSymbols(IntFunction<Symbol> symbols, IntFunction<Symbol> links, Consumer<Symbol> follow) {
        this.symbols = symbols;
        this.links = links;
        this.follow = follow;
        editor.repaint();
    }

    void show(List<Diagnostic> diagnostics) {
        problems.show(diagnostics);
    }

    private int lineEnd(int line) {
        try {
            return line + 1 >= editor.getLineCount() ? editor.getDocument().getLength() : editor.getLineEndOffset(line) - 1;
        } catch (BadLocationException e) {
            return editor.getDocument().getLength();
        }
    }

    /** @param line and column count from 1 */
    int offset(int line, int column) {
        try {
            int index = Math.clamp(line - 1, 0, Math.max(0, editor.getLineCount() - 1));
            return Math.min(editor.getLineStartOffset(index) + Math.max(0, column - 1), lineEnd(index));
        } catch (BadLocationException e) {
            return 0;
        }
    }

    /** Moves the caret, and brings the place to the upper part of the view. */
    void goTo(int offset) {
        int target = Math.clamp(offset, 0, editor.getDocument().getLength());
        editor.setCaretPosition(target);
        SwingUtilities.invokeLater(() -> {
            try {
                Rectangle2D place = editor.modelToView2D(Math.min(target, editor.getDocument().getLength()));
                if (place != null) {
                    int height = editor.getVisibleRect().height;
                    editor.scrollRectToVisible(new Rectangle(0, Math.max(0, (int) place.getY() - height / 4), 1, Math.max(1, height)));
                }
            } catch (BadLocationException e) {
                // The text changed in the meantime.
            }
        });
    }

    void goToLine(int line, int column) {
        goTo(offset(line, column));
    }

    // ---- marking the same name everywhere

    void clearOccurrences() {
        Highlighter highlighter = editor.getHighlighter();
        occurrences.forEach(highlighter::removeHighlight);
        occurrences.clear();
    }

    void markOccurrences(List<Symbol> places) {
        clearOccurrences();
        Highlighter.HighlightPainter painter = new DefaultHighlighter.DefaultHighlightPainter(Themes.color("editor.occurrence"));
        for (Symbol place : places) {
            try {
                occurrences.add(editor.getHighlighter().addHighlight(place.start(), place.end(), painter));
            } catch (BadLocationException e) {
                return;
            }
        }
    }

    /** Builds a menu for the clicked place each time it is needed. The caret moves there first, unless text is selected. */
    void setMenu(Consumer<JPopupMenu> fill) {
        editor.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                offer(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                offer(e);
            }

            private void offer(MouseEvent e) {
                if (!e.isPopupTrigger()) {
                    return;
                }
                int offset = editor.viewToModel2D(e.getPoint());
                if (offset < editor.getSelectionStart() || offset > editor.getSelectionEnd()) {
                    editor.setCaretPosition(offset);
                }
                JPopupMenu menu = new JPopupMenu();
                fill.accept(menu);
                if (menu.getComponentCount() > 0) {
                    menu.show(editor, e.getX(), e.getY());
                }
            }
        });
    }

    /** Adds a key that works while the editor has the focus. */
    void addKey(KeyStroke key, String name, Runnable action) {
        editor.getInputMap().put(key, name);
        editor.getActionMap().put(name, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                action.run();
            }
        });
    }

    static KeyStroke control(int key, int more) {
        return KeyStroke.getKeyStroke(key, Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx() | more);
    }

    static KeyStroke alt(int key) {
        return KeyStroke.getKeyStroke(key, InputEvent.ALT_DOWN_MASK);
    }

    @Override
    public boolean requestFocusInWindow() {
        return editor.requestFocusInWindow();
    }
}

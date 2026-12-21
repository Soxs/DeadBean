package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.Timer;

import dev.deadbean.asm.Diagnostic;
import dev.deadbean.workspace.Workspace;

/** A class as text that can be changed: loading, checking while typing, and putting changes back. */
abstract class CodeView extends JPanel {
    final Workbench bench;
    final ClassEditor editor;
    final CodeArea area;
    private final JPanel banner = new JPanel(new BorderLayout());
    private final Timer check;
    private String loaded = "";
    /** How much of the loaded text is unchanged at the beginning and at the end. */
    private int samePrefix;
    private int sameSuffix;
    private boolean dirty;
    private boolean replacing;
    private Tasks.Running loading;
    private Tasks.Running checking;
    private boolean stale = true;
    /** A member to show once the text is there. */
    private String[] wanted;

    CodeView(ClassEditor editor, String syntax, int checkDelay) {
        super(new BorderLayout());
        this.editor = editor;
        this.bench = editor.bench;
        this.area = new CodeArea(syntax, true);
        add(banner, BorderLayout.PAGE_START);
        add(area, BorderLayout.CENTER);
        banner.setVisible(false);
        area.onZoom(size -> bench.app.settings().set("ui.codeSize", size));
        check = new Timer(checkDelay, e -> check());
        check.setRepeats(false);
        area.editor().getDocument().addDocumentListener(Swing.onChange(this::textChanged));
    }

    Workspace workspace() {
        return editor.workspace;
    }

    // ---- loading

    /** Produces the text in the background, and passes it to {@link #loaded}. */
    abstract Tasks.Running startLoading();

    /** Marks the content as out of date. It is loaded again as soon as somebody looks. */
    void invalidate(boolean visibleNow) {
        stale = true;
        if (visibleNow) {
            ensureLoaded();
        }
    }

    final void ensureLoaded() {
        if (!stale || dirty) {
            return;
        }
        stale = false;
        if (loading != null) {
            loading.cancel();
        }
        loading = startLoading();
    }

    /** Shows new text. The caret stays where it was, as far as the text is the same. */
    final void loaded(String text) {
        loading = null;
        int caret = area.editor().getCaretPosition();
        String before = area.text();
        boolean first = loaded.isEmpty();
        int prefix = common(before, text, false);
        int position = caret <= prefix ? caret : Math.max(prefix, text.length() - (before.length() - caret));
        var visible = area.editor().getVisibleRect();
        replacing = true;
        loaded = text;
        area.setText(text);
        replacing = false;
        setDirty(false);
        samePrefix = text.length();
        sameSuffix = 0;
        if (wanted != null) {
            String[] target = wanted;
            wanted = null;
            reveal(target[0], target[1], target[2]);
        } else if (!first) {
            area.editor().setCaretPosition(Math.clamp(position, 0, text.length()));
            area.editor().scrollRectToVisible(visible);
        }
    }

    final void failed(String message) {
        loading = null;
        loaded("");
        showBanner(message, "bad");
    }

    final boolean isLoading() {
        // Text with unsaved changes is not replaced, so there is nothing to wait for.
        return loading != null || stale && !dirty;
    }

    // ---- editing

    private static int common(String a, String b, boolean fromEnd) {
        int limit = Math.min(a.length(), b.length());
        int count = 0;
        while (count < limit && (fromEnd ? a.charAt(a.length() - 1 - count) == b.charAt(b.length() - 1 - count) : a.charAt(count) == b.charAt(count))) {
            count++;
        }
        return count;
    }

    private void textChanged() {
        if (replacing) {
            return;
        }
        String text = area.text();
        samePrefix = common(loaded, text, false);
        sameSuffix = Math.min(common(loaded, text, true), Math.min(loaded.length(), text.length()) - samePrefix);
        setDirty(samePrefix < loaded.length() || text.length() != loaded.length());
        area.clearOccurrences();
        if (dirty) {
            check.restart();
        } else {
            check.stop();
            area.show(List.of());
        }
    }

    private void setDirty(boolean value) {
        if (dirty != value) {
            dirty = value;
            editor.dirtyChanged();
        }
        if (!value && checking != null) {
            checking.cancel();
            checking = null;
        }
    }

    final boolean isDirty() {
        return dirty;
    }

    /** Where a place in the current text was when it was loaded, or -1 when it is new. */
    final int original(int offset) {
        if (!dirty || offset < samePrefix) {
            return offset;
        }
        int fromEnd = area.editor().getDocument().getLength() - offset;
        return fromEnd <= sameSuffix ? loaded.length() - fromEnd : -1;
    }

    /** How far the unchanged part after the edits has moved. */
    final int shift(int originalOffset) {
        return dirty && originalOffset >= samePrefix ? area.editor().getDocument().getLength() - loaded.length() : 0;
    }

    /** Looks for problems without changing anything. */
    abstract List<Diagnostic> findProblems(String text, dev.deadbean.util.Work work) throws Exception;

    private void check() {
        if (!dirty) {
            return;
        }
        if (checking != null) {
            checking.cancel();
        }
        String text = area.text();
        checking = bench.tasks.quietly("Checking", work -> findProblems(text, work), problems -> {
            if (dirty && text.equals(area.text())) {
                area.show(problems);
            }
        }, problem -> { });
    }

    /** Puts the changes into the program. */
    abstract void save();

    /** Called when saving worked. The text will be loaded again as the program sees it now. */
    final void saved() {
        loaded = area.text();
        setDirty(false);
        area.show(List.of());
        hideBanner();
    }

    final void refused(List<Diagnostic> problems) {
        area.show(problems);
        List<Diagnostic> errors = problems.stream().filter(Diagnostic::isError).toList();
        if (!errors.isEmpty()) {
            Diagnostic first = errors.get(0);
            showBanner(errors.size() == 1 ? "Not saved: " + first.message() : "Not saved: " + errors.size() + " errors. The first one: " + first.message(), "bad",
                    Swing.button("Go to it", () -> {
                        area.goToLine(first.line(), first.column());
                        area.requestFocusInWindow();
                    }));
        }
    }

    final void discard() {
        setDirty(false);
        hideBanner();
        stale = true;
        ensureLoaded();
    }

    // ---- moving around

    /** Shows a member, now or when the text has been loaded. A null name stands for the class itself. */
    final void show(String owner, String name, String desc) {
        if (isLoading()) {
            wanted = new String[] {owner, name, desc};
        } else {
            reveal(owner, name, desc);
        }
    }

    abstract void reveal(String owner, String name, String desc);

    // ---- messages above the text

    final void showBanner(String text, String color, JButton... actions) {
        banner.removeAll();
        JLabel label = new JLabel("<html>" + text.replace("&", "&amp;").replace("<", "&lt;").replace("\n", "<br>") + "</html>");
        label.setBorder(BorderFactory.createEmptyBorder(7, 12, 7, 12));
        label.setForeground(Themes.color(color));
        JPanel right = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 4));
        right.setOpaque(false);
        for (JButton action : actions) {
            right.add(action);
        }
        JButton close = Swing.toolButton(Icons.CLOSE, "Hide", this::hideBanner);
        right.add(close);
        banner.setBackground(Themes.color("raised"));
        banner.add(label, BorderLayout.CENTER);
        banner.add(right, BorderLayout.EAST);
        banner.setVisible(true);
        banner.revalidate();
        banner.repaint();
    }

    final void hideBanner() {
        banner.setVisible(false);
    }

    @Override
    public boolean requestFocusInWindow() {
        return area.requestFocusInWindow();
    }
}

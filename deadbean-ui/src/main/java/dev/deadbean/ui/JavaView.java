package dev.deadbean.ui;

import java.awt.event.KeyEvent;
import java.util.List;

import javax.swing.JButton;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import javax.swing.Timer;

import dev.deadbean.asm.Diagnostic;
import dev.deadbean.compile.SourcePatcher;
import dev.deadbean.decompile.Decompilation;
import dev.deadbean.decompile.DecompileService;
import dev.deadbean.decompile.Decompiler;
import dev.deadbean.decompile.Symbol;
import dev.deadbean.util.Names;
import dev.deadbean.util.Work;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;

/** Decompiled source. Names lead somewhere, and edits are compiled back into the class. */
final class JavaView extends CodeView {
    private Decompilation source;
    private String engine;
    private final Timer caret;

    JavaView(ClassEditor editor) {
        super(editor, SyntaxConstants.SYNTAX_STYLE_JAVA, 900);
        engine = bench.app.settings().get("decompile.engine", DecompileService.AUTO);
        area.setSymbols(this::symbolAt, this::symbolAt, this::follow);
        area.setMenu(this::fillMenu);
        caret = new Timer(150, e -> caretMoved());
        caret.setRepeats(false);
        area.editor().addCaretListener(e -> caret.restart());
        area.addKey(KeyStroke.getKeyStroke(KeyEvent.VK_F12, 0), "declaration", () -> withSymbol(this::follow));
        area.addKey(CodeArea.control(KeyEvent.VK_B, 0), "declaration2", () -> withSymbol(this::follow));
    }

    String engine() {
        return engine;
    }

    void setEngine(String id) {
        engine = id;
        bench.app.settings().set("decompile.engine", id);
        invalidate(true);
    }

    @Override
    Tasks.Running startLoading() {
        String name = editor.outermost();
        return bench.tasks.quietly("Decompiling", work -> bench.app.decompilers().decompile(workspace(), name, engine, work), result -> {
            source = result;
            hideBanner();
            loaded(result.text());
            if (!result.warnings().isEmpty()) {
                showBanner(String.join("\n", result.warnings()), "warning", others(result.failures() > 0));
            }
            editor.sourceShown(result.engine());
        }, problem -> failed(problem.getMessage() == null ? problem.toString() : problem.getMessage()));
    }

    /** Ways out when a class did not decompile well. */
    private JButton[] others(boolean offer) {
        if (!offer) {
            return new JButton[0];
        }
        return new JButton[] {Swing.button("Show bytecode", () -> editor.select(ClassEditor.ASSEMBLY))};
    }

    // ---- names

    /** The symbol at an offset, with its position in the current text. */
    private Symbol symbolAt(int offset) {
        if (source == null) {
            return null;
        }
        int original = original(offset);
        Symbol symbol = original < 0 ? null : source.symbolAt(original);
        if (symbol == null || original(offset - (original - symbol.start())) < 0) {
            return null;
        }
        int shift = shift(original);
        return shift == 0 ? symbol : new Symbol(symbol.start() + shift, symbol.end() + shift, symbol.kind(), symbol.declaration(), symbol.owner(), symbol.name(), symbol.desc());
    }

    private void withSymbol(java.util.function.Consumer<Symbol> action) {
        Symbol symbol = symbolAt(area.editor().getCaretPosition());
        if (symbol != null) {
            action.accept(symbol);
        }
    }

    Symbol atCaret() {
        return symbolAt(area.editor().getCaretPosition());
    }

    private void follow(Symbol symbol) {
        if (symbol.kind() == Symbol.Kind.VARIABLE) {
            source.symbols().stream().filter(other -> other.declaration() && other.sameTarget(symbol)).findFirst().ifPresent(other -> area.goTo(other.start() + shift(other.start())));
            return;
        }
        if (symbol.declaration()) {
            // Already there, so the next question is who uses it.
            bench.actions.usages(workspace(), symbol.owner(), symbol.name(), symbol.desc());
            return;
        }
        bench.navigator.remember();
        bench.openDeclaration(workspace(), symbol.owner(), symbol.name(), symbol.desc());
    }

    private void caretMoved() {
        if (source == null || isLoading()) {
            return;
        }
        int offset = area.editor().getCaretPosition();
        Symbol symbol = symbolAt(offset);
        if (symbol == null || area.editor().getSelectionStart() != area.editor().getSelectionEnd()) {
            area.clearOccurrences();
        } else {
            area.markOccurrences(source.symbols().stream().filter(other -> other.sameTarget(symbol) && original(other.start() + shift(other.start())) >= 0)
                    .map(other -> new Symbol(other.start() + shift(other.start()), other.end() + shift(other.start()), other.kind(), other.declaration(), other.owner(), other.name(), other.desc())).toList());
        }
        // The member the caret is in: the last one declared before it.
        int original = original(offset);
        Symbol enclosing = null;
        if (original >= 0) {
            for (Symbol candidate : source.symbols()) {
                if (candidate.start() > original) {
                    break;
                }
                if (candidate.declaration() && candidate.kind() != Symbol.Kind.VARIABLE) {
                    enclosing = candidate;
                }
            }
        }
        editor.memberChanged(enclosing == null ? null : enclosing.owner(), enclosing == null || enclosing.kind() == Symbol.Kind.CLASS ? null : enclosing.name(),
                enclosing == null ? null : enclosing.desc());
    }

    @Override
    void reveal(String owner, String name, String desc) {
        if (source == null) {
            return;
        }
        Symbol declaration = source.declaration(owner, name, desc);
        if (declaration == null && name != null && name.equals("<init>")) {
            declaration = source.declaration(owner, null, null);
        }
        if (declaration != null) {
            area.goTo(declaration.start() + shift(declaration.start()));
        } else if (name != null) {
            showBanner("The decompiler leaves " + name + " out.", "warning", Swing.button("Show bytecode", () -> {
                editor.select(ClassEditor.ASSEMBLY);
                editor.show(owner, name, desc);
            }));
        }
    }

    /**
     * Moves to where something is used inside a member.
     *
     * @param usedOwner the class of what is used, or null to look for the text
     */
    void revealUse(String owner, String name, String desc, String usedOwner, String usedName, String text) {
        if (source == null) {
            return;
        }
        reveal(owner, name, desc);
        Symbol declaration = source.declaration(owner, name, desc);
        if (declaration == null) {
            return;
        }
        int end = source.text().length();
        for (Symbol candidate : source.symbols()) {
            if (candidate.start() > declaration.start() && candidate.declaration() && candidate.kind() != Symbol.Kind.VARIABLE) {
                end = candidate.start();
                break;
            }
        }
        if (usedOwner != null) {
            for (Symbol candidate : source.symbols()) {
                if (candidate.start() > declaration.end() && candidate.start() < end && candidate.owner() != null
                        && (usedName == null ? candidate.owner().equals(usedOwner) : usedName.equals(candidate.name()) || usedName.equals("<init>") && candidate.owner().equals(usedOwner))) {
                    area.goTo(candidate.start() + shift(candidate.start()));
                    return;
                }
            }
        } else if (text != null) {
            int found = source.text().indexOf(text, declaration.end());
            if (found >= 0 && found < end) {
                area.goTo(found + shift(found));
            }
        }
    }

    private void fillMenu(JPopupMenu menu) {
        Symbol symbol = atCaret();
        if (symbol != null && symbol.kind() != Symbol.Kind.VARIABLE) {
            bench.actions.fillMenu(menu, workspace(), symbol.owner(), symbol.name(), symbol.desc(), !symbol.declaration());
            menu.addSeparator();
        }
        menu.add(Swing.item("Copy", CodeArea.control(KeyEvent.VK_C, 0), () -> area.editor().copy()));
        menu.add(Swing.item("Select all", CodeArea.control(KeyEvent.VK_A, 0), () -> area.editor().selectAll()));
        if (isDirty()) {
            menu.addSeparator();
            menu.add(Swing.item("Save changes", CodeArea.control(KeyEvent.VK_S, 0), this::save));
            menu.add(Swing.item("Discard changes", null, this::discard));
        }
    }

    // ---- editing

    @Override
    List<Diagnostic> findProblems(String text, Work work) {
        Decompilation base = source;
        return base == null ? List.of() : bench.app.patcher().patch(workspace(), base, text, work).diagnostics();
    }

    @Override
    void save() {
        if (!isDirty() || source == null) {
            return;
        }
        Decompilation base = source;
        String text = area.text();
        String label = "Edit " + Names.dotted(base.className());
        bench.tasks.run("Compiling", work -> {
            SourcePatcher.Result result = bench.app.patcher().patch(workspace(), base, text, work);
            return result;
        }, result -> {
            if (!result.ok()) {
                refused(result.diagnostics());
                return;
            }
            saved();
            if (!result.isEmpty()) {
                result.apply(workspace(), result.changed().size() == 1 && !result.whole() ? "Edit " + Names.dotted(base.className()) + "." + result.changed().get(0) : label);
                bench.status(result.whole() ? "Compiled the whole class" : "Compiled " + Names.preview(result.changed(), 5));
            } else {
                invalidate(true);
            }
        });
    }

    /** All engines, for the selection box. */
    static List<String[]> engines(DecompileService service) {
        List<String[]> engines = new java.util.ArrayList<>();
        engines.add(new String[] {DecompileService.AUTO, "Automatic"});
        for (Decompiler engine : service.engines()) {
            engines.add(new String[] {engine.id(), engine.displayName()});
        }
        return engines;
    }
}

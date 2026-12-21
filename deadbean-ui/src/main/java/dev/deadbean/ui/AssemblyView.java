package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import javax.swing.Timer;
import javax.swing.text.BadLocationException;
import javax.swing.text.JTextComponent;

import dev.deadbean.asm.Assembler;
import dev.deadbean.asm.Diagnostic;
import dev.deadbean.asm.Disassembler;
import dev.deadbean.bytecode.MethodAnalysis;
import dev.deadbean.decompile.Symbol;
import dev.deadbean.util.Names;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Lookup;
import dev.deadbean.workspace.Workspace;
import org.fife.ui.autocomplete.AutoCompletion;
import org.fife.ui.autocomplete.BasicCompletion;
import org.fife.ui.autocomplete.Completion;
import org.fife.ui.autocomplete.DefaultCompletionProvider;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;

/** Bytecode as text. What is written here is what ends up in the class. */
final class AssemblyView extends CodeView {
    private static final Pattern REFERENCE = Pattern.compile("[\\w$<>`]+(?:[./][\\w$<>`]+)+(?:\\([^)]*\\)(?: : [\\w$.\\[\\]]+)?| : [\\w$.\\[\\]]+)?");
    private static final List<String> DIRECTIVES = List.of(".catch", ".line", ".var", ".signature", ".parameter", ".access", ".inner", ".enclosing", ".nest-host", ".nest-member", ".permits",
            ".component", ".source", ".version");

    private record Content(ClassEntry entry, ClassNode node, Disassembler.Listing listing) {
    }

    private Content content;
    /** Instructions with their method, by line. */
    private final Map<Integer, AbstractInsnNode> instructions = new HashMap<>();
    private final Map<AbstractInsnNode, MethodNode> methods = new IdentityHashMap<>();
    private final Map<MethodNode, MethodAnalysis> analyses = new IdentityHashMap<>();
    private final JLabel state = new JLabel(" ");
    private final JCheckBox debug = new JCheckBox("Debug information");
    private final Timer caret;

    AssemblyView(ClassEditor editor) {
        super(editor, AssemblyTokens.STYLE, 350);
        area.setSymbols(offset -> null, this::referenceAt, this::follow);
        area.setMenu(this::fillMenu);
        area.addKey(KeyStroke.getKeyStroke(KeyEvent.VK_F12, 0), "declaration", this::followCaret);
        area.addKey(CodeArea.control(KeyEvent.VK_B, 0), "declaration2", this::followCaret);
        state.setFont(Themes.code().deriveFont(Themes.codeSize() - 1f));
        state.setForeground(Themes.color("muted"));
        debug.setSelected(bench.app.settings().get("assembly.debug", false));
        debug.setToolTipText("Show line numbers and variable ranges");
        debug.addActionListener(e -> {
            bench.app.settings().set("assembly.debug", debug.isSelected());
            invalidate(true);
        });
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Themes.color("line")), BorderFactory.createEmptyBorder(3, 12, 3, 8)));
        bottom.add(state, BorderLayout.CENTER);
        bottom.add(debug, BorderLayout.EAST);
        add(bottom, BorderLayout.PAGE_END);
        caret = new Timer(80, e -> caretMoved());
        caret.setRepeats(false);
        area.editor().addCaretListener(e -> caret.restart());
        AutoCompletion completion = new AutoCompletion(new Completions());
        completion.setAutoActivationEnabled(true);
        completion.setAutoActivationDelay(150);
        completion.setAutoCompleteSingleChoices(false);
        completion.install(area.editor());
    }

    @Override
    Tasks.Running startLoading() {
        String name = editor.selectedClass();
        Disassembler.Options options = debug.isSelected() ? Disassembler.Options.DEFAULT : Disassembler.Options.COMPACT;
        return bench.tasks.quietly("Disassembling", work -> {
            Workspace.Location location = workspace().find(name);
            if (location == null || !location.entry().isReadable()) {
                throw new IllegalStateException(location == null ? "This class no longer exists" : "This class is too damaged to be disassembled. The structure view shows its bytes");
            }
            ClassNode node = location.entry().node();
            return new Content(location.entry(), node, Disassembler.disassemble(node, options, workspace().hierarchy()));
        }, result -> {
            content = result;
            index();
            hideBanner();
            loaded(result.listing().text());
        }, problem -> failed(String.valueOf(problem.getMessage())));
    }

    private void index() {
        instructions.clear();
        methods.clear();
        analyses.clear();
        for (MethodNode method : content.node().methods) {
            for (AbstractInsnNode insn : method.instructions) {
                int line = content.listing().lineOf(insn);
                if (insn.getOpcode() >= 0 && line > 0) {
                    instructions.put(line, insn);
                    methods.put(insn, method);
                }
            }
        }
    }

    /** Shows what is on the stack at the caret. */
    private void caretMoved() {
        if (content == null || isLoading()) {
            return;
        }
        int line = area.editor().getCaretLineNumber() + 1;
        AbstractInsnNode insn = isDirty() ? null : instructions.get(line);
        MethodNode method = insn == null ? null : methods.get(insn);
        if (method == null) {
            state.setText(isDirty() ? "Save to see the stack" : " ");
        } else {
            Frame<BasicValue> frame = analyses.computeIfAbsent(method, m -> MethodAnalysis.of(content.node(), m, workspace().hierarchy())).before(insn);
            state.setText(frame == null ? "This instruction can never run" : "Stack before: " + (frame.getStackSize() == 0 ? "empty"
                    : String.join("  |  ", MethodAnalysis.stack(frame).stream().map(AssemblyView::brief).toList())));
        }
        if (!isDirty()) {
            MethodNode enclosing = null;
            for (MethodNode candidate : content.node().methods) {
                int start = content.listing().lineOf(candidate);
                if (start > 0 && start <= line) {
                    enclosing = candidate;
                }
            }
            editor.memberChanged(content.entry().name(), enclosing == null ? null : enclosing.name, enclosing == null ? null : enclosing.desc);
        }
    }

    private static String brief(String type) {
        return type.substring(type.lastIndexOf('.') + 1);
    }

    // ---- names

    /** A class or member written at this offset. The parts are resolved when somebody follows it. */
    private Symbol referenceAt(int offset) {
        try {
            int line = area.editor().getLineOfOffset(offset);
            int start = area.editor().getLineStartOffset(line);
            String text = area.editor().getText(start, area.editor().getLineEndOffset(line) - start);
            Matcher matcher = REFERENCE.matcher(text);
            while (matcher.find()) {
                if (matcher.start() <= offset - start && matcher.end() > offset - start) {
                    return new Symbol(start + matcher.start(), start + matcher.end(), Symbol.Kind.CLASS, false, matcher.group(), null, null);
                }
            }
        } catch (BadLocationException e) {
            // The text changed in the meantime.
        }
        return null;
    }

    private void followCaret() {
        Symbol symbol = referenceAt(area.editor().getCaretPosition());
        if (symbol != null) {
            follow(symbol);
        }
    }

    private Lookup.Target resolve(Symbol symbol) {
        String text = symbol.owner().replace("`", "");
        try {
            return Lookup.find(workspace(), text, null);
        } catch (IllegalArgumentException e) {
            try {
                return Lookup.type(workspace(), text.replaceFirst("[.](?=[^.]*$).*", ""));
            } catch (IllegalArgumentException unknown) {
                return null;
            }
        }
    }

    private void follow(Symbol symbol) {
        Lookup.Target target = resolve(symbol);
        if (target == null) {
            bench.status(symbol.owner() + " is not part of the program");
            return;
        }
        bench.navigator.remember();
        bench.openDeclaration(workspace(), target.type().name(), target.member() == null ? null : target.member().name(), target.member() == null ? null : target.member().desc());
    }

    private void fillMenu(JPopupMenu menu) {
        Symbol symbol = referenceAt(area.editor().getCaretPosition());
        Lookup.Target target = symbol == null ? null : resolve(symbol);
        String[] here = editor.currentMember();
        if (target != null) {
            bench.actions.fillMenu(menu, workspace(), target.type().name(), target.member() == null ? null : target.member().name(), target.member() == null ? null : target.member().desc(), true);
            menu.addSeparator();
        } else if (here != null && here[1] != null) {
            bench.actions.fillMenu(menu, workspace(), here[0], here[1], here[2], false);
            menu.addSeparator();
        }
        menu.add(Swing.item("Cut", CodeArea.control(KeyEvent.VK_X, 0), () -> area.editor().cut()));
        menu.add(Swing.item("Copy", CodeArea.control(KeyEvent.VK_C, 0), () -> area.editor().copy()));
        menu.add(Swing.item("Paste", CodeArea.control(KeyEvent.VK_V, 0), () -> area.editor().paste()));
        if (isDirty()) {
            menu.addSeparator();
            menu.add(Swing.item("Save changes", CodeArea.control(KeyEvent.VK_S, 0), this::save));
            menu.add(Swing.item("Discard changes", null, this::discard));
        }
    }

    @Override
    void reveal(String owner, String name, String desc) {
        if (content == null || !content.entry().name().equals(owner) || name == null) {
            return;
        }
        int line = -1;
        for (MethodNode method : content.node().methods) {
            if (method.name.equals(name) && (desc == null || method.desc.equals(desc))) {
                line = content.listing().lineOf(method);
                break;
            }
        }
        if (line <= 0) {
            line = content.node().fields.stream().filter(field -> field.name.equals(name)).mapToInt(content.listing()::lineOf).findFirst().orElse(-1);
        }
        if (line > 0) {
            area.goToLine(line, 1);
        }
    }

    /** Moves to one instruction of a method, counted as search results do. */
    void revealInstruction(String name, String desc, int index) {
        if (content == null) {
            return;
        }
        for (MethodNode method : content.node().methods) {
            if (method.name.equals(name) && method.desc.equals(desc)) {
                int count = 0;
                for (AbstractInsnNode insn : method.instructions) {
                    if (insn.getOpcode() >= 0 && count++ == index) {
                        area.goToLine(content.listing().lineOf(insn), 1);
                        return;
                    }
                }
            }
        }
    }

    // ---- editing

    @Override
    List<Diagnostic> findProblems(String text, Work work) {
        Content base = content;
        return base == null ? List.of() : Assembler.assemble(text, base.entry().node(), workspace().hierarchy(), false).diagnostics();
    }

    @Override
    void save() {
        save(false);
    }

    private void save(boolean force) {
        if (!isDirty() || content == null) {
            return;
        }
        String text = area.text();
        ClassEntry entry = content.entry();
        bench.tasks.run("Assembling", work -> Assembler.assemble(text, entry.node(), workspace().hierarchy(), force), result -> {
            if (!result.ok()) {
                refused(result.diagnostics());
                return;
            }
            if (!result.node().name.equals(entry.name())) {
                refused(List.of(new Diagnostic(Diagnostic.Severity.ERROR, 1, 1, 1, "The class must keep its name", "use Rename instead")));
                return;
            }
            saved();
            if (result.changed().isEmpty()) {
                invalidate(true);
                return;
            }
            String what = result.changed().size() == 1 && !result.changed().get(0).equals("(class)") ? "." + result.changed().get(0) : "";
            workspace().edit("Assemble " + Names.dotted(entry.name()) + what, edit -> edit.putClass(result.bytes()));
            bench.status("Assembled " + Names.preview(result.changed(), 5));
        });
    }

    /** Instructions, directives, and the names of labels and variables in this text. */
    private final class Completions extends DefaultCompletionProvider {
        Completions() {
            setAutoActivationRules(true, ".");
        }

        @Override
        protected boolean isValidChar(char c) {
            return Character.isLetterOrDigit(c) || c == '_' || c == '.' || c == '-' || c == '$';
        }

        @Override
        protected List<Completion> getCompletionsImpl(JTextComponent component) {
            String typed = getAlreadyEnteredText(component);
            List<Completion> found = new ArrayList<>();
            if (typed == null || typed.isEmpty()) {
                return found;
            }
            String start = typed.toLowerCase(Locale.ROOT);
            TreeSet<String> words = new TreeSet<>();
            boolean firstWord;
            try {
                int offset = component.getCaretPosition() - typed.length();
                int line = area.editor().getLineOfOffset(offset);
                firstWord = area.editor().getText(area.editor().getLineStartOffset(line), offset - area.editor().getLineStartOffset(line)).isBlank();
            } catch (BadLocationException e) {
                return found;
            }
            if (firstWord) {
                AssemblyTokens.INSTRUCTIONS.stream().filter(name -> name.startsWith(start)).forEach(words::add);
                DIRECTIVES.stream().filter(name -> name.startsWith(start)).forEach(words::add);
            } else {
                Matcher labels = Pattern.compile("(?m)^\\s*([\\w$]+):|\\b[ailfd]store ([\\w$]+)").matcher(area.text());
                while (labels.find()) {
                    String name = labels.group(1) != null ? labels.group(1) : labels.group(2);
                    if (name.toLowerCase(Locale.ROOT).startsWith(start)) {
                        words.add(name);
                    }
                }
            }
            words.remove(typed);
            words.forEach(word -> found.add(new BasicCompletion(this, word)));
            return found;
        }
    }
}

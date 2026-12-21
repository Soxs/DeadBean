package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;

import dev.deadbean.asm.Diagnostic;
import dev.deadbean.workspace.Workspace;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;

/** Java that works on the open program. */
final class ScriptEditor extends JPanel implements Editor {
    private static final Map<String, String> EXAMPLES = new LinkedHashMap<>();

    static {
        EXAMPLES.put("Examples", "");
        EXAMPLES.put("List the largest methods", """
                // The methods with the most code
                record Found(String name, int size) { }
                List<Found> all = new ArrayList<>();
                for (ClassEntry entry : ctx.workspace().classes(false)) {
                    for (MemberInfo method : entry.info().methods()) {
                        all.add(new Found(Names.dotted(entry.name()) + "." + method.name(), method.codeLength()));
                    }
                }
                all.sort(Comparator.comparingInt(Found::size).reversed());
                all.stream().limit(20).forEach(found -> ctx.print(found.size() + "  " + found.name()));
                """);
        EXAMPLES.put("Find where a class is created", """
                // Change the name to the class you are interested in
                BeanQuery.parse("methods where news = 'java.io.File'")
                        .run(ctx.workspace(), SearchService.Scope.ALL, 200, ctx.work())
                        .hits().forEach(ctx::print);
                """);
        EXAMPLES.put("Print every method call at run time", """
                // Adds a line of output to the beginning of every method. Undo takes it back.
                ctx.workspace().edit("Trace methods", edit -> {
                    for (ClassEntry entry : ctx.workspace().classes(false)) {
                        ClassNode node = entry.node();
                        if ((node.access & Opcodes.ACC_INTERFACE) != 0) {
                            continue;
                        }
                        for (MethodNode method : node.methods) {
                            if (method.instructions.size() == 0 || method.name.startsWith("<")) {
                                continue;
                            }
                            InsnList code = new InsnList();
                            code.add(new FieldInsnNode(Opcodes.GETSTATIC, "java/lang/System", "out", "Ljava/io/PrintStream;"));
                            code.add(new LdcInsnNode(Names.dotted(entry.name()) + "." + method.name));
                            code.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/io/PrintStream", "println", "(Ljava/lang/String;)V", false));
                            method.instructions.insert(code);
                        }
                        edit.putClass(ClassNodes.write(node, ctx.workspace().hierarchy()));
                    }
                });
                """);
    }

    private final Workbench bench;
    private final CodeArea code = new CodeArea(SyntaxConstants.SYNTAX_STYLE_JAVA, true);
    private final JTextArea output = new JTextArea();
    private Path file;
    private String saved = "";

    ScriptEditor(Workbench bench, Path file) {
        super(new BorderLayout());
        this.bench = bench;
        this.file = file;
        JButton run = Swing.button("Run", this::run);
        run.setIcon(Icons.RUN);
        run.setToolTipText("Run the script on the active program (F5)");
        JComboBox<String> examples = new JComboBox<>(EXAMPLES.keySet().toArray(String[]::new));
        examples.addActionListener(e -> {
            String text = EXAMPLES.get((String) examples.getSelectedItem());
            if (!text.isEmpty()) {
                code.setText(text);
                bench.editors.refresh(this);
            }
        });
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 6));
        top.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Themes.color("line")));
        top.add(run);
        top.add(Swing.button("Save...", this::saveFile));
        top.add(examples);
        top.add(Swing.button("Guide", () -> bench.showGuide("scripts")));
        top.add(Swing.hint("Scripts have full access to this computer"));
        add(top, BorderLayout.PAGE_START);
        output.setEditable(false);
        output.setFont(Themes.code());
        output.setBackground(Themes.color("surface"));
        output.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, code, Swing.scroll(output));
        split.setResizeWeight(0.7);
        split.setDividerLocation(360);
        split.setBorder(BorderFactory.createEmptyBorder());
        add(split, BorderLayout.CENTER);
        code.addKey(javax.swing.KeyStroke.getKeyStroke(KeyEvent.VK_F5, 0), "run", this::run);
        code.addKey(CodeArea.control(KeyEvent.VK_ENTER, 0), "run2", this::run);
        String text = "// ctx.workspace() is the open program, ctx.print(...) adds a line to the output below\nctx.print(ctx.workspace().classes(false).size() + \" classes\");\n";
        if (file != null) {
            try {
                text = Files.readString(file);
            } catch (IOException e) {
                bench.fail("Open script", e);
            }
        }
        saved = text;
        code.setText(text);
        code.editor().getDocument().addDocumentListener(Swing.onChange(() -> bench.editors.refresh(this)));
    }

    private void run() {
        Workspace workspace = bench.app.active();
        String source = code.text();
        output.setText("Running...");
        code.show(List.of());
        bench.tasks.run("Running the script", work -> bench.app.scripts().run(source, workspace, List.of(), work), result -> {
            output.setText(result.describe());
            output.setForeground(result.ok() ? Themes.color("syntax.text") : Themes.color("bad"));
            output.setCaretPosition(0);
            code.show(result.diagnostics().stream().filter(Diagnostic::isError).toList());
        });
    }

    private void saveFile() {
        Path target = file != null ? file : bench.dialogs.saveAs("Save script", "script.java");
        if (target == null) {
            return;
        }
        try {
            Files.writeString(target, code.text());
            file = target;
            saved = code.text();
            bench.editors.refresh(this);
        } catch (IOException e) {
            bench.fail("Save script", e);
        }
    }

    String output() {
        return output.getText();
    }

    void runText(String source) {
        code.setText(source);
        run();
    }

    @Override
    public JComponent component() {
        return this;
    }

    @Override
    public String title() {
        return file == null ? "Script" : file.getFileName().toString();
    }

    @Override
    public Icon icon() {
        return Icons.TERMINAL;
    }

    @Override
    public String explanation() {
        return file == null ? "A script that has not been saved" : file.toString();
    }

    /** Only scripts that came from a file are worth asking about. */
    @Override
    public boolean isDirty() {
        return file != null && !code.text().equals(saved);
    }

    @Override
    public void save() {
        saveFile();
    }

    @Override
    public boolean requestFocusInWindow() {
        return code.requestFocusInWindow();
    }
}

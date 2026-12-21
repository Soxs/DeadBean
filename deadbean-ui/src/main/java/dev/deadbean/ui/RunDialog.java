package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;

import dev.deadbean.Reports;
import dev.deadbean.asm.Disassembler;
import dev.deadbean.bytecode.ClassNodes;
import dev.deadbean.emulate.Emulator;
import dev.deadbean.emulate.Values;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Describe;
import dev.deadbean.workspace.MemberInfo;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.MethodNode;

/** Calls one method in the emulator. */
final class RunDialog {
    // Not a subclass of JDialog, whose own Type would get in the way of ASM's.
    private final JDialog dialog;
    private final Workbench bench;
    private final Workspace workspace;
    private final String owner;
    private final MemberInfo method;
    private final List<JTextField> arguments = new ArrayList<>();
    private final JComboBox<Object> constructor = new JComboBox<>();
    private final JPanel constructorFields = new JPanel(new GridBagLayout());
    private final List<JTextField> constructorArguments = new ArrayList<>();
    private final JSpinner trace = new JSpinner(new SpinnerNumberModel(0, 0, 100_000, 100));
    private final JTextArea output = new JTextArea();

    RunDialog(Workbench bench, Workspace workspace, String owner, String name, String desc) {
        this.dialog = new JDialog(bench.frame, "Run " + Names.simple(owner) + "." + Describe.member(name + desc), false);
        this.bench = bench;
        this.workspace = workspace;
        this.owner = owner;
        ClassEntry entry = workspace.resolve(owner);
        this.method = entry.info().method(name, desc);
        JPanel form = new JPanel(new GridBagLayout());
        int row = 0;
        if (!method.isStatic()) {
            entry.info().methods().stream().filter(member -> member.name().equals("<init>")).forEach(constructor::addItem);
            constructor.addItem("An empty object, without running a constructor");
            constructor.setRenderer(new DefaultListCellRenderer() {
                @Override
                public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focused) {
                    return super.getListCellRendererComponent(list, value instanceof MemberInfo member ? "new " + Describe.signature(entry.info(), member, false) : value, index, selected, focused);
                }
            });
            constructor.addActionListener(e -> fillConstructor());
            field(form, row++, "Object", constructor);
            GridBagConstraints wide = constraints(1, row++);
            form.add(constructorFields, wide);
            fillConstructor();
        }
        Type[] types = Type.getArgumentTypes(desc);
        MethodNode node = ClassNodes.method(entry.node(), name, desc);
        List<String> names = Disassembler.parameterNames(node);
        for (int i = 0; i < types.length; i++) {
            JTextField text = input(types[i]);
            arguments.add(text);
            field(form, row++, (i < names.size() ? names.get(i) : "Argument " + (i + 1)), text);
        }
        field(form, row, "Trace instructions", Swing.row(trace));
        output.setEditable(false);
        output.setFont(Themes.code());
        output.setLineWrap(true);
        output.setBackground(Themes.color("surface"));
        output.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        JPanel content = new JPanel(new BorderLayout(0, 12));
        content.setBorder(BorderFactory.createEmptyBorder(16, 18, 14, 18));
        JPanel top = new JPanel(new BorderLayout(0, 10));
        top.add(Swing.paragraph("The method runs in an emulator. It cannot reach files, the network or other programs.", 460), BorderLayout.PAGE_START);
        top.add(form, BorderLayout.CENTER);
        content.add(top, BorderLayout.PAGE_START);
        var scroll = Swing.scroll(output);
        scroll.setPreferredSize(new Dimension(620, 200));
        content.add(scroll, BorderLayout.CENTER);
        JButton run = Swing.button("Run", this::run);
        content.add(Swing.buttons(null, run, Swing.button("Close", dialog::dispose)), BorderLayout.PAGE_END);
        dialog.setContentPane(content);
        Swing.finish(dialog, run);
    }

    void open() {
        dialog.setVisible(true);
    }

    JDialog window() {
        return dialog;
    }

    private static GridBagConstraints constraints(int column, int row) {
        return new GridBagConstraints(column, row, 1, 1, column == 1 ? 1 : 0, 0, GridBagConstraints.LINE_START, GridBagConstraints.HORIZONTAL, new Insets(3, 0, 3, 10), 0, 0);
    }

    private static void field(JPanel form, int row, String label, Component component) {
        form.add(new JLabel(label), constraints(0, row));
        form.add(component, constraints(1, row));
    }

    /** A field that shows what is expected. */
    private static JTextField input(Type type) {
        JTextField text = new JTextField(30);
        text.setFont(Themes.code());
        String example = switch (type.getSort()) {
            case Type.BOOLEAN -> "true or false";
            case Type.CHAR -> "'x'";
            case Type.INT, Type.SHORT, Type.BYTE, Type.LONG -> "42 or 0x2A";
            case Type.FLOAT, Type.DOUBLE -> "1.5";
            case Type.ARRAY -> type.getDescriptor().equals("[B") ? "hex:cafe, base64:yv4= or {1, 2}" : "{ ... }";
            default -> type.getInternalName().equals("java/lang/String") ? "text" : "null";
        };
        text.putClientProperty("JTextField.placeholderText", Describe.type(type, false) + ", such as " + example);
        if (type.getSort() == Type.OBJECT && !type.getInternalName().startsWith("java/lang/")) {
            text.setText("null");
        }
        return text;
    }

    private void fillConstructor() {
        constructorFields.removeAll();
        constructorArguments.clear();
        if (constructor.getSelectedItem() instanceof MemberInfo member) {
            int row = 0;
            for (Type type : Type.getArgumentTypes(member.desc())) {
                JTextField text = input(type);
                constructorArguments.add(text);
                field(constructorFields, row++, "with", text);
            }
        }
        constructorFields.revalidate();
        if (dialog.isShowing()) {
            dialog.pack();
        }
    }

    private static List<Object> values(String desc, List<JTextField> fields) {
        Type[] types = Type.getArgumentTypes(desc);
        List<Object> values = new ArrayList<>();
        for (int i = 0; i < types.length; i++) {
            fields.get(i).putClientProperty("JComponent.outline", null);
            try {
                values.add(Values.parse(fields.get(i).getText(), types[i]));
            } catch (IllegalArgumentException e) {
                fields.get(i).putClientProperty("JComponent.outline", "error");
                throw e;
            }
        }
        return values;
    }

    private void run() {
        List<Object> given;
        List<Object> forConstructor;
        MemberInfo init = constructor.getSelectedItem() instanceof MemberInfo member ? member : null;
        try {
            given = values(method.desc(), arguments);
            forConstructor = init == null ? List.of() : values(init.desc(), constructorArguments);
        } catch (IllegalArgumentException e) {
            show(e.getMessage(), true);
            return;
        }
        int steps = (Integer) trace.getValue();
        output.setText("Running...");
        bench.tasks.run("Running " + method.name(), work -> {
            Emulator emulator = new Emulator(workspace, Emulator.Limits.DEFAULT);
            Object receiver = null;
            if (init != null) {
                Emulator.Outcome made = emulator.construct(owner, init.desc(), forConstructor);
                if (!made.returned()) {
                    return "The object could not be created. " + Reports.outcome(made, init.desc(), 4_000);
                }
                receiver = made.value();
            }
            emulator.setTraceLimit(steps);
            return Reports.outcome(emulator.call(owner, method.name(), method.desc(), receiver, given), method.desc(), 100_000);
        }, text -> show(text, !text.startsWith("It returned") && !text.startsWith("It finished")));
    }

    private void show(String text, boolean problem) {
        output.setForeground(Themes.color(problem ? "bad" : "syntax.text"));
        output.setText(text);
        output.setCaretPosition(0);
    }

    /** Fills in the arguments and runs, for tests. */
    void runWith(String... texts) {
        for (int i = 0; i < texts.length; i++) {
            arguments.get(i).setText(texts[i]);
        }
        run();
    }

    String output() {
        return output.getText();
    }
}

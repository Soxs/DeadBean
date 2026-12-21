package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

import dev.deadbean.Reports;
import dev.deadbean.search.SearchService;
import dev.deadbean.transform.TransformService;
import dev.deadbean.transform.Transformer;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Workspace;

/** Chooses deobfuscation passes, and shows what they would do before anything changes. */
final class DeobfuscateDialog extends JDialog {
    private final Workbench bench;
    private final Workspace workspace;
    private final Map<Transformer, JCheckBox> passes = new LinkedHashMap<>();
    private final JTextField scope = new JTextField();

    DeobfuscateDialog(Workbench bench, String packages) {
        super(bench.frame, "Deobfuscate", false);
        this.bench = bench;
        this.workspace = bench.app.active();
        JPanel list = new JPanel();
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        list.setBorder(BorderFactory.createEmptyBorder(6, 10, 10, 10));
        List<String> off = bench.app.settings().list("deobfuscate.off");
        Transformer.Category category = null;
        for (Transformer.Category wanted : Transformer.Category.values()) {
            for (Transformer pass : bench.app.transformers().all()) {
                if (pass.category() != wanted) {
                    continue;
                }
                if (category != wanted) {
                    category = wanted;
                    JLabel heading = new JLabel(switch (wanted) {
                        case CLEANUP -> "Clean up";
                        case CONSTANTS -> "Work out values";
                        case FLOW -> "Straighten the control flow";
                        case SECRETS -> "Reveal what is hidden";
                    });
                    heading.setFont(Themes.text(0, true));
                    heading.setBorder(BorderFactory.createEmptyBorder(10, 0, 4, 0));
                    list.add(heading);
                }
                JCheckBox box = new JCheckBox("<html><body style='width:410px'>" + pass.displayName() + "<br><span style='color:#" + String.format("%06x", Themes.color("muted").getRGB() & 0xFFFFFF) + "'>"
                        + pass.description() + "</span></body></html>", pass.recommended() && !off.contains(pass.id()));
                box.setToolTipText(pass.id());
                box.setBorder(BorderFactory.createEmptyBorder(3, 2, 3, 0));
                passes.put(pass, box);
                list.add(box);
            }
        }
        scope.setText(packages == null ? "" : packages);
        scope.putClientProperty("JTextField.placeholderText", "The whole program, or a package such as com.example.**");
        JButton run = Swing.button("Deobfuscate", () -> run(false));
        JButton preview = Swing.button("Preview", () -> run(true));
        preview.setToolTipText("Show the differences first, and decide then");
        JPanel content = new JPanel(new BorderLayout(0, 10));
        content.setBorder(BorderFactory.createEmptyBorder(16, 18, 14, 18));
        content.add(Swing.paragraph("The passes help each other, so they are repeated until nothing changes any more. Code that is fine already stays as it is, and you can undo everything.", 460), BorderLayout.PAGE_START);
        JScrollPane scroll = new JScrollPane(list);
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setPreferredSize(new Dimension(600, 420));
        content.add(scroll, BorderLayout.CENTER);
        JPanel bottom = new JPanel(new BorderLayout(8, 0));
        bottom.add(new JLabel("Where"), BorderLayout.WEST);
        bottom.add(scope, BorderLayout.CENTER);
        bottom.add(Swing.buttons(Swing.row(Swing.button("All", () -> passes.values().forEach(box -> box.setSelected(true))), Swing.button("None", () -> passes.values().forEach(box -> box.setSelected(false)))),
                run, preview, Swing.button("Cancel", this::dispose)), BorderLayout.PAGE_END);
        content.add(bottom, BorderLayout.PAGE_END);
        setContentPane(content);
        Swing.finish(this, run);
        SwingUtilities.invokeLater(() -> scroll.getVerticalScrollBar().setValue(0));
    }

    private void run(boolean preview) {
        List<Transformer> chosen = new ArrayList<>();
        List<String> off = new ArrayList<>();
        passes.forEach((pass, box) -> {
            if (box.isSelected()) {
                chosen.add(pass);
            } else {
                off.add(pass.id());
            }
        });
        if (chosen.isEmpty()) {
            return;
        }
        bench.app.settings().set("deobfuscate.off", off);
        SearchService.Scope where = new SearchService.Scope(scope.getText().isBlank() ? null : scope.getText(), true);
        dispose();
        start(bench, workspace, chosen, where, preview);
    }

    static void start(Workbench bench, Workspace workspace, List<Transformer> chosen, SearchService.Scope where, boolean preview) {
        bench.tasks.run("Deobfuscating", work -> {
            TransformService.Result result = bench.app.transformers().run(workspace, chosen, where, work);
            if (!preview && !result.changes().isEmpty()) {
                result.apply(workspace);
            }
            return result;
        }, result -> {
            String report = Reports.transforms(result, chosen).strip();
            if (result.changes().isEmpty()) {
                bench.dialogs.message("Deobfuscate", report);
            } else if (preview) {
                preview(bench, workspace, result, report);
            } else {
                bench.editors.open(TextEditor.markdown("Deobfuscated", "# Deobfuscated " + workspace.name() + "\n\n" + report.lines().findFirst().orElse("") + "\n\n"
                        + String.join("\n", report.lines().skip(1).map(line -> "- " + line.strip()).toList()) + "\n\nUndo takes everything back at once.", workspace, code -> null, link -> { }));
            }
        });
    }

    /** Shows the result next to the current program, without touching it. */
    private static void preview(Workbench bench, Workspace workspace, TransformService.Result result, String report) {
        Container current = workspace.primary();
        Workspace after = new Workspace(new Container(current.id(), current.name(), current.role(), current.origin(), null, current.entries().values(), List.of()), workspace.embedded());
        workspace.libraries().forEach(after::addLibrary);
        result.apply(after);
        CompareEditor[] editor = new CompareEditor[1];
        JButton apply = new JButton("Apply");
        apply.setToolTipText(report);
        apply.addActionListener(e -> {
            result.apply(workspace);
            bench.editors.close(editor[0]);
            bench.status(report.lines().findFirst().orElse(""));
        });
        editor[0] = new CompareEditor(bench, "Preview: " + workspace.name(), workspace, after, apply);
        bench.editors.open(editor[0]);
    }
}

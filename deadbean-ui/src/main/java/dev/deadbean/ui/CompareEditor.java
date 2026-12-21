package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JToggleButton;
import javax.swing.ListSelectionModel;

import dev.deadbean.Reports;
import dev.deadbean.analysis.Compare;
import dev.deadbean.asm.Disassembler;
import dev.deadbean.decompile.DecompileService;
import dev.deadbean.util.Names;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Workspace;
import dev.deadbean.workspace.WorkspaceEvent;

/** Everything that differs between two programs, with the changed lines of each class. */
final class CompareEditor extends JPanel implements Editor {
    /** One line of the list on the left. */
    private record Item(String name, Compare.Status status, boolean type, int members) {
    }

    private final Workbench bench;
    private final String title;
    private final Workspace before;
    private final Workspace after;
    private final DefaultListModel<Item> model = new DefaultListModel<>();
    private final JList<Item> list = new JList<>(model);
    private final DiffArea diff = new DiffArea();
    private final JToggleButton assembly = new JToggleButton("Compare bytecode");
    private final JLabel summary = Swing.hint("");
    private Tasks.Running loading;

    /** @param actions buttons that decide what happens with the changes */
    CompareEditor(Workbench bench, String title, Workspace before, Workspace after, JButton... actions) {
        super(new BorderLayout());
        this.bench = bench;
        this.title = title;
        this.before = before;
        this.after = after;
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> owner, Object value, int index, boolean selected, boolean focused) {
                Item item = (Item) value;
                String name = item.type() ? Names.simple(item.name()) : item.name();
                String place = item.type() ? Names.dotted(Names.packageOf(item.name())) : "";
                super.getListCellRendererComponent(owner, "<html>" + name.replace("<", "&lt;") + " <span style='color:#" + String.format("%06x", Themes.color("muted").getRGB() & 0xFFFFFF) + "'>"
                        + place + (item.members() > 0 ? (place.isEmpty() ? "" : ", ") + item.members() + (item.members() == 1 ? " change" : " changes") : "") + "</span></html>", index, selected, focused);
                setIcon(mark(item.status()));
                return this;
            }
        });
        list.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                showSelected();
            }
        });
        assembly.addActionListener(e -> showSelected());
        assembly.setFocusable(false);
        JPanel top = new JPanel(new BorderLayout());
        top.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Themes.color("line")), BorderFactory.createEmptyBorder(6, 12, 6, 8)));
        top.add(summary, BorderLayout.WEST);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 0));
        right.add(assembly);
        for (JButton action : actions) {
            right.add(action);
        }
        top.add(right, BorderLayout.EAST);
        add(top, BorderLayout.PAGE_START);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, Swing.scroll(list), diff);
        split.setDividerLocation(330);
        split.setBorder(BorderFactory.createEmptyBorder());
        add(split, BorderLayout.CENTER);
        load();
    }

    private static Icon mark(Compare.Status status) {
        return switch (status) {
            case ADDED -> new Badge("+", "good");
            case REMOVED -> new Badge("−", "bad");
            case CHANGED -> new Badge("~", "warning");
        };
    }

    private void load() {
        bench.tasks.run("Comparing", work -> Compare.containers(before.primary(), after.primary()), difference -> {
            model.clear();
            difference.classes().forEach(type -> model.addElement(new Item(type.name(), type.status(), true, type.members().size())));
            difference.files().forEach((path, status) -> model.addElement(new Item(path, status, false, 0)));
            summary.setText(difference.isEmpty() ? "No differences" : Reports.count(difference.classes().size(), "class", "classes")
                    + (difference.files().isEmpty() ? "" : " and " + Reports.count(difference.files().size(), "other file", "other files")) + (model.size() == 1 ? " differs" : " differ"));
            if (!model.isEmpty()) {
                list.setSelectedIndex(0);
            }
        });
    }

    private void showSelected() {
        Item item = list.getSelectedValue();
        if (item == null) {
            return;
        }
        if (loading != null) {
            loading.cancel();
        }
        boolean bytecode = assembly.isSelected();
        loading = bench.tasks.quietly("Comparing", work -> {
            Function<Workspace, String> text = side -> item.type() ? source(side, item.name(), bytecode, work) : file(side, item.name());
            return Compare.unified(text.apply(before), text.apply(after), "before", "after", 4);
        }, unified -> diff.show(unified.isEmpty() ? "The text is the same. The difference is only visible in the bytecode." : unified), problem -> diff.show(String.valueOf(problem.getMessage())));
    }

    private String source(Workspace side, String name, boolean bytecode, Work work) {
        Workspace.Location location = side.find(name);
        if (location == null) {
            return "";
        }
        ClassEntry entry = location.entry();
        return bytecode ? Disassembler.disassemble(entry.node(), Disassembler.Options.COMPACT, null).text()
                : bench.app.decompilers().decompile(side, name, DecompileService.AUTO, work).text();
    }

    private static String file(Workspace side, String path) {
        if (!(side.primary().entry(path) instanceof FileEntry file)) {
            return "";
        }
        return file.text() == null ? "(" + file.bytes().length + " bytes of binary data)\n" : file.text().replace("\r\n", "\n");
    }

    List<String> names() {
        return Collections.list(model.elements()).stream().map(Item::name).toList();
    }

    @Override
    public JComponent component() {
        return this;
    }

    @Override
    public String title() {
        return title;
    }

    @Override
    public Icon icon() {
        return Icons.COMPARE;
    }

    @Override
    public String explanation() {
        return before.name() + " compared with " + after.name();
    }

    @Override
    public Workspace workspace() {
        return after;
    }

    @Override
    public boolean changed(WorkspaceEvent event) {
        return event.kind() != WorkspaceEvent.Kind.CLOSED || event.workspace() != after && event.workspace() != before;
    }
}

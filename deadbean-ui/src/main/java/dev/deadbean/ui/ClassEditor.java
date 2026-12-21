package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.DefaultListCellRenderer;
import javax.swing.Icon;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import javax.swing.Timer;

import dev.deadbean.decompile.DecompileService;
import dev.deadbean.decompile.Symbol;
import dev.deadbean.mapping.Mappings;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Notes;
import dev.deadbean.workspace.Workspace;
import dev.deadbean.workspace.WorkspaceEvent;

/** One source file worth of classes, as Java, assembly, structure or graph. */
final class ClassEditor extends JPanel implements Editor {
    static final String JAVA = "Java";
    static final String ASSEMBLY = "Assembly";
    static final String GRAPH = "Graph";
    static final String STRUCTURE = "Structure";
    static final List<String> VIEWS = List.of(JAVA, ASSEMBLY, GRAPH, STRUCTURE);

    final Workbench bench;
    final Workspace workspace;
    private String outermost;
    private String selected;
    private String view = "";
    private final CardLayout cards = new CardLayout();
    private final JPanel center = new JPanel(cards);
    private final ButtonGroup group = new ButtonGroup();
    private final List<JToggleButton> toggles = new ArrayList<>();
    private final JComboBox<String> family = new JComboBox<>();
    private final JComboBox<String[]> engine = new JComboBox<>();
    private final JLabel used = Swing.hint("");
    private final JLabel note = new JLabel();
    private final JavaView java;
    private final AssemblyView assembly;
    private final StructureView structure;
    private final GraphView graph;
    private boolean filling;
    private String[] member;

    ClassEditor(Workbench bench, Workspace workspace, String className) {
        super(new BorderLayout());
        this.bench = bench;
        this.workspace = workspace;
        this.outermost = DecompileService.outermost(workspace, className);
        this.selected = className;
        java = new JavaView(this);
        assembly = new AssemblyView(this);
        structure = new StructureView(this);
        graph = new GraphView(this);
        center.add(java, JAVA);
        center.add(assembly, ASSEMBLY);
        center.add(graph, GRAPH);
        center.add(structure, STRUCTURE);
        add(header(), BorderLayout.PAGE_START);
        add(center, BorderLayout.CENTER);
        fillFamily();
        noteChanged();
        select(entry(className) != null && entry(className).isReadable() ? bench.app.settings().get("editor.view", JAVA) : STRUCTURE);
    }

    private JComponent header() {
        JPanel header = new JPanel(new BorderLayout());
        header.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Themes.color("line")), BorderFactory.createEmptyBorder(4, 8, 4, 8)));
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEADING, 2, 0));
        for (String name : VIEWS) {
            JToggleButton button = new JToggleButton(name);
            button.putClientProperty("JButton.buttonType", "toolBarButton");
            button.putClientProperty("FlatLaf.style", "toolbar.margin: 3,10,3,10");
            button.setFocusable(false);
            button.setToolTipText(switch (name) {
                case JAVA -> "Decompiled source, which can be edited (Ctrl+1)";
                case ASSEMBLY -> "Bytecode as text, which can be edited (Ctrl+2)";
                case GRAPH -> "The paths through a method (Ctrl+3)";
                default -> "The parts of the class file and its bytes (Ctrl+4)";
            });
            button.addActionListener(e -> {
                select(name);
                bench.app.settings().set("editor.view", name);
            });
            group.add(button);
            toggles.add(button);
            left.add(button);
        }
        family.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean chosen, boolean focused) {
                super.getListCellRendererComponent(list, value, index, chosen, focused);
                setText(value == null ? "" : value.equals(outermost) ? Names.simple(outermost) : Names.simple(value.toString()).substring(Math.min(Names.simple(value.toString()).length() - 1,
                        value.toString().startsWith(outermost + "$") ? Names.simple(outermost).length() : 0)));
                return this;
            }
        });
        family.setToolTipText("Class to show. Nested classes are files of their own");
        family.addActionListener(e -> {
            if (!filling && family.getSelectedItem() != null) {
                selected = (String) family.getSelectedItem();
                refresh(false);
                show(selected, null, null);
            }
        });
        left.add(family);
        header.add(left, BorderLayout.WEST);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 0));
        note.setIcon(Icons.NOTE);
        note.setVisible(false);
        right.add(note);
        right.add(used);
        engine.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean chosen, boolean focused) {
                return super.getListCellRendererComponent(list, value instanceof String[] item ? item[1] : value, index, chosen, focused);
            }
        });
        engine.setToolTipText("The decompiler. Another one may do better when a class looks wrong");
        fillEngines();
        engine.addActionListener(e -> {
            if (!filling && engine.getSelectedItem() instanceof String[] choice) {
                java.setEngine(choice[0]);
            }
        });
        right.add(engine);
        header.add(right, BorderLayout.EAST);
        return header;
    }

    private void fillEngines() {
        filling = true;
        engine.removeAllItems();
        for (String[] item : JavaView.engines(bench.app.decompilers())) {
            engine.addItem(item);
            if (java != null && item[0].equals(java.engine())) {
                engine.setSelectedItem(item);
            }
        }
        filling = false;
    }

    private void fillFamily() {
        filling = true;
        family.removeAllItems();
        for (String name : DecompileService.family(workspace, outermost)) {
            family.addItem(name);
        }
        family.setSelectedItem(selected);
        if (family.getSelectedIndex() < 0) {
            selected = outermost;
            family.setSelectedItem(outermost);
        }
        family.setVisible(family.getItemCount() > 1 && !view.equals(JAVA));
        filling = false;
    }

    private ClassEntry entry(String name) {
        Workspace.Location location = workspace.find(name);
        return location == null ? null : location.entry();
    }

    String outermost() {
        return outermost;
    }

    String selectedClass() {
        return selected;
    }

    /** Whether this editor shows the source file a class belongs to. */
    boolean covers(Workspace other, String className) {
        return other == workspace && DecompileService.outermost(workspace, className).equals(outermost);
    }

    String view() {
        return view;
    }

    void select(String name) {
        view = VIEWS.contains(name) ? name : JAVA;
        toggles.get(VIEWS.indexOf(view)).setSelected(true);
        cards.show(center, view);
        engine.setVisible(view.equals(JAVA));
        used.setVisible(view.equals(JAVA));
        family.setVisible(family.getItemCount() > 1 && !view.equals(JAVA));
        load();
        if (member != null) {
            show(member[0], member[1], member[2]);
        }
        requestFocusInWindow();
    }

    private void load() {
        switch (view) {
            case JAVA -> java.ensureLoaded();
            case ASSEMBLY -> assembly.ensureLoaded();
            case GRAPH -> graph.ensureLoaded();
            default -> structure.ensureLoaded();
        }
    }

    /** Shows everything again, because the program changed or another class was chosen. */
    private void refresh(boolean withJava) {
        if (withJava) {
            java.invalidate(false);
        }
        assembly.invalidate(false);
        load();
    }

    /** Moves to a class or member. */
    void show(String owner, String name, String desc) {
        member = new String[] {owner, name, desc};
        if (!owner.equals(selected) && entry(owner) != null) {
            selected = owner;
            fillFamily();
            assembly.invalidate(view.equals(ASSEMBLY));
        }
        load();
        switch (view) {
            case JAVA -> java.show(owner, name, desc);
            case ASSEMBLY -> assembly.show(owner, name, desc);
            case GRAPH -> graph.reveal(name, desc);
            default -> { }
        }
        noteChanged();
    }

    void showUse(String owner, String name, String desc, String usedOwner, String usedName, String text) {
        select(JAVA);
        java.revealUse(owner, name, desc, usedOwner, usedName, text);
    }

    void showInstruction(String owner, String name, String desc, int index) {
        member = new String[] {owner, name, desc};
        select(ASSEMBLY);
        // The listing may still be on its way.
        waitFor(assembly, () -> assembly.revealInstruction(name, desc, index));
    }

    /** Runs something once a view has its text. */
    private void waitFor(CodeView target, Runnable action) {
        if (!target.isLoading()) {
            action.run();
            return;
        }
        Timer timer = new Timer(40, null);
        timer.addActionListener(e -> {
            if (!target.isLoading()) {
                timer.stop();
                action.run();
            }
        });
        timer.start();
    }

    void whenJavaIsShown(Runnable action) {
        waitFor(java, action);
    }

    // ---- where the caret is

    int caret() {
        return visible() == null ? 0 : visible().area.editor().getCaretPosition();
    }

    private CodeView visible() {
        return view.equals(JAVA) ? java : view.equals(ASSEMBLY) ? assembly : null;
    }

    String selectedText() {
        return visible() == null ? null : visible().area.editor().getSelectedText();
    }

    /** Owner, name and descriptor of the name under the caret, or null. */
    String[] symbolAtCaret() {
        Symbol symbol = view.equals(JAVA) ? java.atCaret() : null;
        return symbol == null || symbol.kind() == Symbol.Kind.VARIABLE ? null : new String[] {symbol.owner(), symbol.name(), symbol.desc()};
    }

    /** Goes back to a place that was visited before. */
    void restore(String wantedView, int offset) {
        member = null;
        select(wantedView);
        if (visible() != null) {
            CodeView target = visible();
            waitFor(target, () -> target.area.goTo(offset));
        }
    }

    JavaView java() {
        return java;
    }

    AssemblyView assembly() {
        return assembly;
    }

    StructureView structure() {
        return structure;
    }

    // ---- told by the views

    void memberChanged(String owner, String name, String desc) {
        member = owner == null ? null : new String[] {owner, name, desc};
        if (owner != null && !owner.equals(selected) && entry(owner) != null) {
            selected = owner;
            filling = true;
            family.setSelectedItem(owner);
            filling = false;
            assembly.invalidate(false);
        }
        noteChanged();
        bench.memberChanged(this, owner, name, desc);
    }

    /** Owner, name and descriptor of what the caret is in, or null. */
    String[] currentMember() {
        return member;
    }

    void dirtyChanged() {
        bench.editors.refresh(this);
    }

    void sourceShown(String engineId) {
        used.setText(java.engine().equals(DecompileService.AUTO) ? bench.app.decompilers().engine(engineId).displayName() : "");
    }

    private void noteChanged() {
        String key = member == null ? outermost : Notes.key(member[0], member[1] == null ? null : member[2] != null && member[2].startsWith("(") ? member[1] + member[2] : member[1]);
        String text = workspace.notes().get(key);
        note.setVisible(text != null);
        if (text != null) {
            String line = text.lines().findFirst().orElse("");
            note.setText(line.length() > 60 ? line.substring(0, 60) + "…" : line);
            note.setToolTipText("<html>" + text.replace("&", "&amp;").replace("<", "&lt;").replace("\n", "<br>") + "</html>");
        }
    }

    // ---- being an editor

    @Override
    public JComponent component() {
        return this;
    }

    @Override
    public Workspace workspace() {
        return workspace;
    }

    @Override
    public String title() {
        return Names.simple(outermost);
    }

    @Override
    public Icon icon() {
        ClassEntry entry = entry(outermost);
        return entry == null ? Icons.FILE : Icons.of(entry.info());
    }

    @Override
    public String explanation() {
        return Names.dotted(outermost) + " in " + workspace.name();
    }

    @Override
    public boolean isDirty() {
        return java.isDirty() || assembly.isDirty();
    }

    @Override
    public void save() {
        // Both could have been edited. The visible one goes first, and the other is then told that the class changed.
        if (view.equals(ASSEMBLY) && assembly.isDirty() || !java.isDirty()) {
            assembly.save();
        } else {
            java.save();
        }
    }

    @Override
    public void shown() {
        load();
    }

    @Override
    public boolean changed(WorkspaceEvent event) {
        if (event.workspace() != workspace) {
            return true;
        }
        if (event.kind() == WorkspaceEvent.Kind.CLOSED) {
            return false;
        }
        if (event.kind() == WorkspaceEvent.Kind.NOTES_CHANGED) {
            noteChanged();
            return true;
        }
        if (event.kind() != WorkspaceEvent.Kind.EDITED && event.kind() != WorkspaceEvent.Kind.LIBRARIES_CHANGED) {
            return true;
        }
        if (event.change() != null && event.change().renames() != null) {
            follow(event.change().renames());
        }
        if (entry(outermost) == null) {
            return false;
        }
        boolean concerned = event.change() == null || event.change().classNames().stream().anyMatch(name -> name.equals(outermost) || name.startsWith(outermost + "$")
                || name.equals(selected));
        if (concerned) {
            outermost = DecompileService.outermost(workspace, outermost);
            fillFamily();
            for (CodeView edited : List.of(java, assembly)) {
                if (edited.isDirty()) {
                    edited.showBanner("The class was changed elsewhere (" + (event.change() == null ? "" : event.change().label()) + "). Your text is still the old version with your edits.",
                            "warning", Swing.button("Load the new version", edited::discard));
                }
            }
            java.invalidate(isShowing() && view.equals(JAVA));
            assembly.invalidate(isShowing() && view.equals(ASSEMBLY));
            if (isShowing()) {
                load();
            }
        }
        return true;
    }

    /** Stays with the class when it gets another name. */
    private void follow(Mappings renames) {
        for (Mappings direction : List.of(renames, renames.reversed())) {
            String now = direction.mapClass(outermost);
            if (entry(outermost) == null && entry(now) != null) {
                selected = direction.mapClass(selected);
                outermost = now;
                member = null;
                return;
            }
        }
    }

    @Override
    public boolean requestFocusInWindow() {
        return switch (view) {
            case JAVA -> java.requestFocusInWindow();
            case ASSEMBLY -> assembly.requestFocusInWindow();
            default -> super.requestFocusInWindow();
        };
    }
}

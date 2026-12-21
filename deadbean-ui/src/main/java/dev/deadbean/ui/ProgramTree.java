package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.Timer;
import javax.swing.ToolTipManager;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;

import dev.deadbean.mapping.Mappings;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Workspace;

/** Everything that is open: programs with their packages, classes and files. */
final class ProgramTree extends JPanel {
    enum Kind { PROGRAM, ARCHIVE, PACKAGE, CLASS, FOLDER, FILE, LIBRARIES, LIBRARY }

    /** @param name internal class or package name, path of a file, or name of an archive */
    record Item(Kind kind, Workspace workspace, Container container, String name, String label, Icon icon, boolean changed) {
        String key() {
            return (workspace == null ? "" : workspace.id()) + '|' + (container == null ? "" : container.id()) + '|' + kind + '|' + name;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private static final int MOST_EXPANDED = 3_000;

    private final Workbench bench;
    private final DefaultTreeModel model = new DefaultTreeModel(new DefaultMutableTreeNode());
    private final JTree tree = new JTree(model);
    private final JTextField filter = new JTextField();
    private final Timer refresh;
    private Tasks.Running building;
    private boolean wasFiltered;
    private Set<String> expandedBeforeFilter = Set.of();
    private String selectLater;

    ProgramTree(Workbench bench) {
        super(new BorderLayout());
        this.bench = bench;
        filter.putClientProperty("JTextField.placeholderText", "Filter");
        filter.putClientProperty("JTextField.leadingIcon", Icons.SEARCH);
        filter.putClientProperty("JTextField.showClearButton", true);
        JPanel top = Swing.padded(filter, 8, 8, 6, 8);
        add(top, BorderLayout.PAGE_START);
        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.setLargeModel(true);
        tree.setBorder(BorderFactory.createEmptyBorder(2, 0, 8, 0));
        tree.setCellRenderer(new Renderer());
        ToolTipManager.sharedInstance().registerComponent(tree);
        add(Swing.scroll(tree), BorderLayout.CENTER);
        refresh = new Timer(120, e -> build());
        refresh.setRepeats(false);
        filter.getDocument().addDocumentListener(Swing.onChange(refresh::restart));
        filter.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), "toTree");
        filter.getActionMap().put("toTree", Swing.action(() -> {
            tree.requestFocusInWindow();
            if (tree.isSelectionEmpty()) {
                tree.setSelectionRow(0);
            }
        }));
        filter.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "clear");
        filter.getActionMap().put("clear", Swing.action(() -> filter.setText("")));
        Swing.onDoubleClick(tree, this::openSelected);
        Swing.onEnter(tree, this::openSelected);
        tree.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "delete");
        tree.getActionMap().put("delete", Swing.action(() -> bench.actions.delete(selected())));
        tree.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_F2, 0), "rename");
        tree.getActionMap().put("rename", Swing.action(() -> bench.actions.rename(selected())));
        Swing.onMenu(tree, e -> bench.actions.menuFor(selected()).show(tree, e.getX(), e.getY()));
        tree.addTreeSelectionListener(e -> {
            Item item = selected();
            if (item != null) {
                bench.app.setActive(item.workspace());
                bench.activeChanged();
            }
        });
    }

    private static final class Renderer extends DefaultTreeCellRenderer {
        @Override
        public Component getTreeCellRendererComponent(JTree owner, Object value, boolean selected, boolean expanded, boolean leaf, int row, boolean focused) {
            super.getTreeCellRendererComponent(owner, value, selected, expanded, leaf, row, focused);
            setToolTipText(null);
            if (((DefaultMutableTreeNode) value).getUserObject() instanceof Item item) {
                setIcon(item.icon());
                setText(item.label());
                if (item.changed() && !selected) {
                    setForeground(Themes.color("changed"));
                }
                if (item.kind() == Kind.CLASS) {
                    setToolTipText(Names.dotted(item.name()));
                } else if (item.kind() == Kind.PROGRAM && item.container().origin() != null) {
                    setToolTipText(item.container().origin().toString());
                }
            }
            return this;
        }
    }

    Item selected() {
        return tree.getLastSelectedPathComponent() instanceof DefaultMutableTreeNode node && node.getUserObject() instanceof Item item ? item : null;
    }

    private void openSelected() {
        Item item = selected();
        if (item == null) {
            return;
        }
        switch (item.kind()) {
            case CLASS -> bench.openClass(item.workspace(), item.name(), null, null);
            case FILE -> bench.openFile(item.workspace(), item.container(), item.name());
            case LIBRARY, LIBRARIES, PROGRAM, ARCHIVE, PACKAGE, FOLDER -> { }
        }
    }

    void focusFilter() {
        filter.requestFocusInWindow();
        filter.selectAll();
    }

    /** Builds the tree again soon, because something was opened, closed, added, removed or renamed. */
    void refresh() {
        refresh.restart();
    }

    private void build() {
        if (building != null) {
            building.cancel();
        }
        String text = filter.getText().strip().toLowerCase(Locale.ROOT);
        List<Workspace> workspaces = List.copyOf(bench.app.workspaces());
        building = bench.tasks.quietly("Listing", work -> {
            DefaultMutableTreeNode root = new DefaultMutableTreeNode();
            for (Workspace workspace : workspaces) {
                DefaultMutableTreeNode node = program(workspace, text);
                if (text.isEmpty() || node.getChildCount() > 0) {
                    root.add(node);
                }
                work.check();
            }
            return root;
        }, root -> show(root, !text.isEmpty()), problem -> bench.app.log("The program tree could not be built: " + problem));
    }

    private void show(DefaultMutableTreeNode root, boolean filtered) {
        Set<String> expanded = expandedKeys();
        String chosen = selected() == null ? null : selected().key();
        if (filtered && !wasFiltered) {
            expandedBeforeFilter = expanded;
        }
        boolean first = model.getRoot() instanceof DefaultMutableTreeNode old && old.getChildCount() < root.getChildCount();
        model.setRoot(root);
        if (filtered) {
            Swing.expandAll(tree, MOST_EXPANDED);
        } else {
            Set<String> wanted = wasFiltered ? expandedBeforeFilter : expanded;
            expand(root, wanted);
            if (first) {
                // A freshly opened program shows its first packages.
                DefaultMutableTreeNode newest = (DefaultMutableTreeNode) root.getChildAt(root.getChildCount() - 1);
                open(newest);
            }
        }
        wasFiltered = filtered;
        if (selectLater != null) {
            chosen = selectLater;
            selectLater = null;
        }
        if (chosen != null) {
            select(root, chosen);
        }
    }

    /** Opens a program, and single packages in it as long as there is no choice. */
    private void open(DefaultMutableTreeNode node) {
        DefaultMutableTreeNode current = node;
        while (current != null) {
            tree.expandPath(new TreePath(current.getPath()));
            DefaultMutableTreeNode next = null;
            for (Object child : Collections.list(current.children())) {
                if (((DefaultMutableTreeNode) child).getUserObject() instanceof Item item && item.kind() == Kind.PACKAGE) {
                    if (next != null) {
                        return;
                    }
                    next = (DefaultMutableTreeNode) child;
                }
            }
            current = next;
        }
    }

    private Set<String> expandedKeys() {
        Set<String> keys = new HashSet<>();
        Enumeration<TreePath> paths = tree.getExpandedDescendants(new TreePath(model.getRoot()));
        while (paths != null && paths.hasMoreElements()) {
            if (((DefaultMutableTreeNode) paths.nextElement().getLastPathComponent()).getUserObject() instanceof Item item) {
                keys.add(item.key());
            }
        }
        return keys;
    }

    private void expand(DefaultMutableTreeNode node, Set<String> keys) {
        for (Object child : Collections.list(node.children())) {
            DefaultMutableTreeNode next = (DefaultMutableTreeNode) child;
            if (next.getUserObject() instanceof Item item && keys.contains(item.key())) {
                tree.expandPath(new TreePath(next.getPath()));
                expand(next, keys);
            }
        }
    }

    private boolean select(DefaultMutableTreeNode root, String key) {
        Enumeration<?> all = root.preorderEnumeration();
        while (all.hasMoreElements()) {
            DefaultMutableTreeNode node = (DefaultMutableTreeNode) all.nextElement();
            if (node.getUserObject() instanceof Item item && item.key().equals(key)) {
                TreePath path = new TreePath(node.getPath());
                tree.setSelectionPath(path);
                tree.scrollPathToVisible(path);
                return true;
            }
        }
        return false;
    }

    /** Selects a class in the tree. */
    void reveal(Workspace workspace, String className) {
        Workspace.Location location = workspace.find(className);
        if (location == null) {
            return;
        }
        String key = new Item(Kind.CLASS, workspace, location.container(), className, "", null, false).key();
        if (!filter.getText().isEmpty()) {
            filter.setText("");
            selectLater = key;
        } else if (!select((DefaultMutableTreeNode) model.getRoot(), key)) {
            selectLater = key;
        }
    }

    /** Keeps a class selected when it gets another name. */
    void follow(Workspace workspace, Mappings renames) {
        Item item = selected();
        if (item == null || item.kind() != Kind.CLASS || item.workspace() != workspace || workspace.find(item.name()) != null) {
            return;
        }
        for (Mappings direction : List.of(renames, renames.reversed())) {
            Workspace.Location location = workspace.find(direction.mapClass(item.name()));
            if (location != null) {
                selectLater = new Item(Kind.CLASS, workspace, location.container(), location.entry().name(), "", null, false).key();
                return;
            }
        }
    }

    /** Labels of all visible rows, for tests. */
    List<String> rows() {
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < tree.getRowCount(); i++) {
            rows.add(String.valueOf(tree.getPathForRow(i).getLastPathComponent()));
        }
        return rows;
    }

    // ---- building

    private static DefaultMutableTreeNode program(Workspace workspace, String filter) {
        Map<Container, Set<String>> changed = new HashMap<>();
        workspace.originals().forEach((container, entries) -> changed.put(container, entries.keySet()));
        DefaultMutableTreeNode node = node(new Item(Kind.PROGRAM, workspace, workspace.primary(), workspace.name(), workspace.name(), Icons.JAR, workspace.isModified()));
        fill(node, workspace, workspace.primary(), changed.getOrDefault(workspace.primary(), Set.of()), filter);
        for (Container inner : workspace.embedded()) {
            DefaultMutableTreeNode archive = node(new Item(Kind.ARCHIVE, workspace, inner, inner.id(), inner.id().substring(inner.id().lastIndexOf('/') + 1), Icons.JAR, changed.containsKey(inner)));
            fill(archive, workspace, inner, changed.getOrDefault(inner, Set.of()), filter);
            if (filter.isEmpty() || archive.getChildCount() > 0) {
                node.add(archive);
            }
        }
        if (!workspace.libraries().isEmpty() && filter.isEmpty()) {
            DefaultMutableTreeNode libraries = node(new Item(Kind.LIBRARIES, workspace, null, "", "Libraries", Icons.PACKAGE, false));
            workspace.libraries().forEach(library -> libraries.add(node(new Item(Kind.LIBRARY, workspace, library, library.name(), library.name(), Icons.JAR, false))));
            node.add(libraries);
        }
        return node;
    }

    private static DefaultMutableTreeNode node(Item item) {
        return new DefaultMutableTreeNode(item);
    }

    /** A package or folder with what is in it. */
    private static final class Branch {
        final Map<String, Branch> branches = new TreeMap<>(String.CASE_INSENSITIVE_ORDER.thenComparing(Comparator.naturalOrder()));
        final List<DefaultMutableTreeNode> leaves = new ArrayList<>();
    }

    private static void fill(DefaultMutableTreeNode parent, Workspace workspace, Container container, Set<String> changed, String filter) {
        Branch packages = new Branch();
        Map<String, DefaultMutableTreeNode> types = new HashMap<>();
        List<ClassEntry> classes = container.classes().values().stream().sorted(Comparator.comparing(ClassEntry::name)).toList();
        for (ClassEntry entry : classes) {
            types.put(entry.name(), node(new Item(Kind.CLASS, workspace, container, entry.name(), label(entry), Icons.of(entry.info()), changed.contains(entry.path()))));
        }
        for (ClassEntry entry : classes) {
            if (!filter.isEmpty() && !Names.dotted(entry.name()).toLowerCase(Locale.ROOT).contains(filter)) {
                continue;
            }
            DefaultMutableTreeNode node = types.get(entry.name());
            String outer = entry.info().outer();
            DefaultMutableTreeNode owner = outer == null || outer.equals(entry.name()) ? null : types.get(outer);
            if (owner != null && !node.isNodeDescendant(owner)) {
                owner.add(node);
                // While filtering, the enclosing class may itself not match, but has to be there.
                if (filter.isEmpty() || owner.getParent() != null) {
                    continue;
                }
                node = owner;
            }
            Branch branch = packages;
            String pack = Names.packageOf(((Item) node.getUserObject()).name());
            for (String part : pack.isEmpty() ? new String[0] : pack.split("/")) {
                branch = branch.branches.computeIfAbsent(part, k -> new Branch());
            }
            if (!branch.leaves.contains(node)) {
                branch.leaves.add(node);
            }
        }
        attach(parent, packages, "", Kind.PACKAGE, workspace, container);

        Branch folders = new Branch();
        for (FileEntry file : container.files()) {
            if (!filter.isEmpty() && !file.path().toLowerCase(Locale.ROOT).contains(filter)) {
                continue;
            }
            String[] parts = file.path().split("/");
            Branch branch = folders;
            for (int i = 0; i < parts.length - 1; i++) {
                branch = branch.branches.computeIfAbsent(parts[i], k -> new Branch());
            }
            branch.leaves.add(node(new Item(Kind.FILE, workspace, container, file.path(), parts[parts.length - 1], Icons.FILE, changed.contains(file.path()))));
        }
        if (!folders.branches.isEmpty() || !folders.leaves.isEmpty()) {
            DefaultMutableTreeNode files = node(new Item(Kind.FOLDER, workspace, container, "", "Files", Icons.PACKAGE, false));
            attach(files, folders, "", Kind.FOLDER, workspace, container);
            parent.add(files);
        }
    }

    /** The last part of the name. Compiler-made names of nested classes keep their number. */
    private static String label(ClassEntry entry) {
        String simple = Names.simple(entry.name());
        String outer = entry.info().outer();
        if (outer != null && simple.startsWith(Names.simple(outer) + "$") && simple.length() > Names.simple(outer).length() + 1) {
            return simple.substring(Names.simple(outer).length() + 1);
        }
        return simple;
    }

    private static void attach(DefaultMutableTreeNode parent, Branch branch, String path, Kind kind, Workspace workspace, Container container) {
        branch.branches.forEach((name, child) -> {
            String label = name;
            String full = path.isEmpty() ? name : path + "/" + name;
            Branch last = child;
            // Packages that only lead to one other package share a line.
            while (last.leaves.isEmpty() && last.branches.size() == 1) {
                Map.Entry<String, Branch> only = last.branches.entrySet().iterator().next();
                label += (kind == Kind.PACKAGE ? "." : "/") + only.getKey();
                full += "/" + only.getKey();
                last = only.getValue();
            }
            DefaultMutableTreeNode node = node(new Item(kind, workspace, container, full, label, Icons.PACKAGE, false));
            attach(node, last, full, kind, workspace, container);
            parent.add(node);
        });
        branch.leaves.stream().sorted(Comparator.comparing(node -> node.toString().toLowerCase(Locale.ROOT))).forEach(parent::add);
    }
}

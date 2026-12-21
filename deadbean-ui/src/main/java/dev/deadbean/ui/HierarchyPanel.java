package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.JTree;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;

import dev.deadbean.util.Names;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Hierarchy;
import dev.deadbean.workspace.Workspace;

/** What a class is built on, and what is built on it. */
final class HierarchyPanel extends JPanel {
    private static final int MOST = 5_000;

    HierarchyPanel(Workbench bench, Workspace workspace, String className) {
        super(new BorderLayout());
        Hierarchy hierarchy = workspace.hierarchy();
        List<String> line = new ArrayList<>();
        for (String name = className; name != null && !line.contains(name) && line.size() < 100; name = hierarchy.superOf(name)) {
            line.add(0, name);
        }
        ClassEntry entry = workspace.resolve(className);
        if (entry != null && entry.info().isInterface()) {
            line = List.of(className);
        }
        DefaultMutableTreeNode root = new DefaultMutableTreeNode();
        DefaultMutableTreeNode at = root;
        for (String name : line) {
            DefaultMutableTreeNode next = new DefaultMutableTreeNode(name);
            at.add(next);
            at = next;
        }
        addSubtypes(hierarchy, at, className, new HashSet<>());
        Set<String> interfaces = new TreeSet<>();
        hierarchy.ancestors(className).stream().filter(hierarchy::isInterface).forEach(interfaces::add);
        JTree tree = new JTree(root);
        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.setBorder(BorderFactory.createEmptyBorder(4, 0, 4, 0));
        tree.setCellRenderer(new DefaultTreeCellRenderer() {
            @Override
            public Component getTreeCellRendererComponent(JTree owner, Object value, boolean selected, boolean expanded, boolean leaf, int row, boolean focused) {
                super.getTreeCellRendererComponent(owner, value, selected, expanded, leaf, row, focused);
                if (((DefaultMutableTreeNode) value).getUserObject() instanceof String name) {
                    ClassEntry type = workspace.resolve(name);
                    setIcon(type == null ? Icons.FILE : Icons.of(type.info()));
                    setText("<html>" + (name.equals(className) ? "<b>" : "") + Names.simple(name) + (name.equals(className) ? "</b>" : "") + " <span style='color:#"
                            + String.format("%06x", Themes.color("muted").getRGB() & 0xFFFFFF) + "'>" + Names.dotted(Names.packageOf(name)) + (type == null ? ", not available" : "") + "</span></html>");
                }
                return this;
            }
        });
        Runnable open = () -> {
            if (tree.getLastSelectedPathComponent() instanceof DefaultMutableTreeNode node && node.getUserObject() instanceof String name) {
                bench.navigator.remember();
                bench.openDeclaration(workspace, name, null, null);
            }
        };
        Swing.onDoubleClick(tree, open);
        Swing.onEnter(tree, open);
        Swing.expandAll(tree, 500);
        if (!interfaces.isEmpty()) {
            JPanel top = Swing.padded(Swing.hint("Implements " + Names.preview(interfaces.stream().map(Names::dotted).toList(), 12)), 6, 12, 4, 12);
            add(top, BorderLayout.PAGE_START);
        }
        add(Swing.scroll(tree), BorderLayout.CENTER);
    }

    private static void addSubtypes(Hierarchy hierarchy, DefaultMutableTreeNode parent, String name, Set<String> seen) {
        if (!seen.add(name) || seen.size() > MOST) {
            return;
        }
        for (String sub : new TreeSet<>(hierarchy.directSubtypes(name))) {
            DefaultMutableTreeNode node = new DefaultMutableTreeNode(sub);
            parent.add(node);
            addSubtypes(hierarchy, node, sub, seen);
        }
    }
}

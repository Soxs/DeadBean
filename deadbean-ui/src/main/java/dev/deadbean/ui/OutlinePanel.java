package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.stream.Stream;

import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;

import dev.deadbean.decompile.DecompileService;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Describe;
import dev.deadbean.workspace.MemberInfo;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.Type;

/** The fields and methods of the class in the current tab. */
final class OutlinePanel extends JPanel {
    /** @param member null for the class itself */
    private record Item(ClassEntry owner, MemberInfo member) {
        @Override
        public String toString() {
            String simple = Names.simple(owner.name()).substring(Names.simple(owner.name()).lastIndexOf('$') + 1);
            if (member == null) {
                return simple;
            }
            if (!member.method()) {
                return member.name();
            }
            return member.name().equals("<clinit>") ? "static" : member.name().equals("<init>") ? simple + parameters() : member.name() + parameters();
        }

        private String parameters() {
            return "(" + String.join(", ", Stream.of(Type.getArgumentTypes(member.desc())).map(type -> Describe.type(type, false)).toList()) + ")";
        }

        /** Quieter text after the name. */
        String type() {
            if (member == null || member.name().startsWith("<")) {
                return "";
            }
            return Describe.type(member.method() ? Type.getReturnType(member.desc()) : Type.getType(member.desc()), false);
        }
    }

    private final Workbench bench;
    private final JTree tree = new JTree(new DefaultMutableTreeNode());
    private Workspace workspace;
    private String outermost;
    private long version = -1;
    private boolean following;

    OutlinePanel(Workbench bench) {
        super(new BorderLayout());
        this.bench = bench;
        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.setBorder(BorderFactory.createEmptyBorder(6, 0, 8, 0));
        tree.setCellRenderer(new DefaultTreeCellRenderer() {
            @Override
            public Component getTreeCellRendererComponent(JTree owner, Object value, boolean selected, boolean expanded, boolean leaf, int row, boolean focused) {
                super.getTreeCellRendererComponent(owner, value, selected, expanded, leaf, row, focused);
                if (((DefaultMutableTreeNode) value).getUserObject() instanceof Item item) {
                    setIcon(item.member() == null ? Icons.of(item.owner().info()) : Icons.of(item.member()));
                    setText("<html>" + item.toString().replace("<", "&lt;") + "  <span style='color:#" + String.format("%06x", Themes.color("muted").getRGB() & 0xFFFFFF) + "'>"
                            + item.type().replace("<", "&lt;") + "</span></html>");
                    if (item.member() != null && item.member().isSynthetic() && !selected) {
                        setForeground(Themes.color("muted"));
                    }
                }
                return this;
            }
        });
        tree.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e) && tree.getPathForLocation(e.getX(), e.getY()) != null) {
                    follow();
                }
            }
        });
        Swing.onEnter(tree, this::follow);
        Swing.onMenu(tree, e -> {
            if (selected() instanceof Item item) {
                javax.swing.JPopupMenu menu = new javax.swing.JPopupMenu();
                bench.actions.fillMenu(menu, workspace, item.owner().name(), item.member() == null ? null : item.member().name(), item.member() == null ? null : item.member().desc(), false);
                menu.show(tree, e.getX(), e.getY());
            }
        });
        add(Swing.scroll(tree));
    }

    private Item selected() {
        return tree.getLastSelectedPathComponent() instanceof DefaultMutableTreeNode node && node.getUserObject() instanceof Item item ? item : null;
    }

    private void follow() {
        Item item = selected();
        if (item != null) {
            bench.navigator.remember();
            bench.openClass(workspace, item.owner().name(), item.member() == null ? null : item.member().name(), item.member() == null ? null : item.member().desc());
        }
    }

    /** Shows the class of an editor, or nothing. */
    void show(ClassEditor editor) {
        if (editor == null) {
            workspace = null;
            outermost = null;
            tree.setModel(new DefaultTreeModel(new DefaultMutableTreeNode()));
            return;
        }
        if (editor.workspace == workspace && editor.outermost().equals(outermost) && workspace.version() == version) {
            return;
        }
        workspace = editor.workspace;
        outermost = editor.outermost();
        version = workspace.version();
        DefaultMutableTreeNode root = new DefaultMutableTreeNode();
        ClassEntry entry = workspace.resolve(outermost);
        if (entry != null) {
            root.add(node(entry, List.copyOf(DecompileService.family(workspace, outermost)), 0));
        }
        tree.setModel(new DefaultTreeModel(root));
        Swing.expandAll(tree, 60);
    }

    private DefaultMutableTreeNode node(ClassEntry entry, List<String> family, int depth) {
        DefaultMutableTreeNode node = new DefaultMutableTreeNode(new Item(entry, null));
        entry.info().fields().forEach(field -> node.add(new DefaultMutableTreeNode(new Item(entry, field))));
        entry.info().methods().forEach(method -> node.add(new DefaultMutableTreeNode(new Item(entry, method))));
        for (String name : family) {
            ClassEntry nested = workspace.resolve(name);
            if (nested != null && nested != entry && entry.name().equals(nested.info().outer()) && depth < 20) {
                node.add(node(nested, family, depth + 1));
            }
        }
        return node;
    }

    /** Selects the member the caret is in. */
    void follow(String owner, String name, String desc) {
        if (owner == null || !(tree.getModel().getRoot() instanceof DefaultMutableTreeNode root)) {
            return;
        }
        for (Object candidate : java.util.Collections.list(root.preorderEnumeration())) {
            DefaultMutableTreeNode node = (DefaultMutableTreeNode) candidate;
            if (node.getUserObject() instanceof Item item && item.owner().name().equals(owner) && (name == null ? item.member() == null
                    : item.member() != null && item.member().name().equals(name) && (desc == null || item.member().desc().equals(desc)))) {
                TreePath path = new TreePath(node.getPath());
                tree.setSelectionPath(path);
                tree.scrollPathToVisible(path);
                return;
            }
        }
    }
}

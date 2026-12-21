package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.util.Collections;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTree;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;

import dev.deadbean.classfile.RawClass;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Workspace;

/** The class file itself: every part it consists of, next to its bytes. */
final class StructureView extends JPanel {
    private final ClassEditor editor;
    private final JTree tree = new JTree(new DefaultMutableTreeNode());
    private final HexPane hex = new HexPane();
    private ClassEntry shown;

    StructureView(ClassEditor editor) {
        super(new BorderLayout());
        this.editor = editor;
        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
        tree.setCellRenderer(new DefaultTreeCellRenderer() {
            @Override
            public Component getTreeCellRendererComponent(JTree owner, Object value, boolean selected, boolean expanded, boolean leaf, int row, boolean focused) {
                super.getTreeCellRendererComponent(owner, value, selected, expanded, leaf, row, focused);
                setIcon(null);
                if (((DefaultMutableTreeNode) value).getUserObject() instanceof RawClass.Region region) {
                    String detail = region.detail() == null || region.detail().isEmpty() ? "" : "  <span style='color:#" + hexColor(selected ? "good" : "muted") + "'>"
                            + escape(region.detail().length() > 160 ? region.detail().substring(0, 160) + "…" : region.detail()) + "</span>";
                    setText("<html>" + escape(region.label()) + detail + "</html>");
                }
                return this;
            }
        });
        tree.addTreeSelectionListener(e -> {
            if (tree.getLastSelectedPathComponent() instanceof DefaultMutableTreeNode node && node.getUserObject() instanceof RawClass.Region region) {
                hex.mark(region.offset(), region.length());
            }
        });
        hex.onClick(this::selectAt);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, Swing.scroll(tree), Swing.scroll(hex));
        split.setResizeWeight(1);
        // The bytes need a certain width; the tree gets the rest.
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                split.setDividerLocation(Math.max(260, getWidth() - hex.getPreferredSize().width - 24));
            }
        });
        split.setBorder(BorderFactory.createEmptyBorder());
        add(split);
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;");
    }

    private static String hexColor(String key) {
        return String.format("%06x", Themes.color(key).getRGB() & 0xFFFFFF);
    }

    void ensureLoaded() {
        Workspace.Location location = editor.workspace.find(editor.selectedClass());
        ClassEntry entry = location == null ? null : location.entry();
        if (entry == shown || entry == null) {
            return;
        }
        shown = entry;
        hex.show(entry.bytes());
        DefaultMutableTreeNode root = new DefaultMutableTreeNode();
        RawClass raw = entry.raw();
        if (raw != null) {
            root = node(raw.layout());
        }
        tree.setModel(new DefaultTreeModel(root));
    }

    private static DefaultMutableTreeNode node(RawClass.Region region) {
        DefaultMutableTreeNode node = new DefaultMutableTreeNode(region);
        region.children().forEach(child -> node.add(node(child)));
        return node;
    }

    /** Selects the smallest part that contains a byte. */
    private void selectAt(int offset) {
        DefaultMutableTreeNode node = (DefaultMutableTreeNode) tree.getModel().getRoot();
        DefaultMutableTreeNode found = null;
        boolean deeper = true;
        while (deeper) {
            deeper = false;
            for (Object child : Collections.list(node.children())) {
                RawClass.Region region = (RawClass.Region) ((DefaultMutableTreeNode) child).getUserObject();
                if (offset >= region.offset() && offset < region.offset() + region.length()) {
                    node = (DefaultMutableTreeNode) child;
                    found = node;
                    deeper = true;
                    break;
                }
            }
        }
        if (found != null) {
            TreePath path = new TreePath(found.getPath());
            tree.setSelectionPath(path);
            tree.scrollPathToVisible(path);
        } else {
            hex.mark(offset, 1);
        }
    }

    /** The parts of the class file, for tests. */
    List<String> sections() {
        DefaultMutableTreeNode root = (DefaultMutableTreeNode) tree.getModel().getRoot();
        return Collections.list(root.children()).stream().map(child -> ((RawClass.Region) ((DefaultMutableTreeNode) child).getUserObject()).label()).toList();
    }
}

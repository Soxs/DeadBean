package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTree;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;

import dev.deadbean.search.Hit;
import dev.deadbean.search.SearchService;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Describe;
import dev.deadbean.workspace.Workspace;

/** What a search found, grouped by class. */
final class ResultsPanel extends JPanel {
    /** The line for a class or file. */
    private record Group(String name, Icon icon, int count) {
    }

    private final Workbench bench;
    private final Workspace workspace;
    private final JTree tree = new JTree(new DefaultMutableTreeNode());
    private final JLabel summary = Swing.hint("");

    ResultsPanel(Workbench bench, Workspace workspace) {
        super(new BorderLayout());
        this.bench = bench;
        this.workspace = workspace;
        summary.setBorder(BorderFactory.createEmptyBorder(6, 12, 4, 12));
        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.setCellRenderer(new DefaultTreeCellRenderer() {
            @Override
            public Component getTreeCellRendererComponent(JTree owner, Object value, boolean selected, boolean expanded, boolean leaf, int row, boolean focused) {
                super.getTreeCellRendererComponent(owner, value, selected, expanded, leaf, row, focused);
                Object content = ((DefaultMutableTreeNode) value).getUserObject();
                String muted = String.format("%06x", Themes.color(selected ? "good" : "muted").getRGB() & 0xFFFFFF);
                if (content instanceof Group group) {
                    setIcon(group.icon());
                    setText("<html>" + escape(group.name()) + " <span style='color:#" + muted + "'>" + group.count() + "</span></html>");
                } else if (content instanceof Hit hit) {
                    setIcon(null);
                    String text = hit.text();
                    String own = Names.dotted(hit.className()) + ".";
                    boolean declaration = hit.kind().equals("method") || hit.kind().equals("field");
                    if (declaration && text.startsWith(own)) {
                        text = text.substring(own.length());
                    }
                    text = text.length() > 220 ? text.substring(0, 220) + "…" : text;
                    setText("<html><span style='color:#" + muted + "'>" + escape(hit.kind()) + (hit.member() == null || declaration ? hit.line() > 0 ? " in line " + hit.line() : ""
                            : " in " + escape(Describe.member(hit.member()))) + "</span>  " + escape(text) + "</html>");
                }
                return this;
            }
        });
        Swing.onDoubleClick(tree, this::openSelected);
        Swing.onEnter(tree, this::openSelected);
        add(summary, BorderLayout.PAGE_START);
        add(Swing.scroll(tree), BorderLayout.CENTER);
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;");
    }

    void show(SearchService.Results results) {
        show(List.of(results));
    }

    void show(List<SearchService.Results> all) {
        List<Hit> hits = all.stream().flatMap(results -> results.hits().stream()).toList();
        int total = all.stream().mapToInt(SearchService.Results::total).sum();
        summary.setText(total == 0 ? "Nothing found" : total > hits.size() ? String.format("The first %,d of %,d matches", hits.size(), total) : total == 1 ? "1 match" : String.format("%,d matches", total));
        DefaultMutableTreeNode root = new DefaultMutableTreeNode();
        java.util.Map<String, List<Hit>> groups = new java.util.LinkedHashMap<>();
        hits.forEach(hit -> groups.computeIfAbsent((hit.kind().equals("text") ? "file:" : "") + hit.className(), k -> new java.util.ArrayList<>()).add(hit));
        groups.forEach((key, members) -> {
            boolean file = key.startsWith("file:");
            String name = members.get(0).className();
            Workspace.Location location = file ? null : workspace.find(name);
            DefaultMutableTreeNode group = new DefaultMutableTreeNode(new Group(file ? name : Names.dotted(name), location == null ? Icons.FILE : Icons.of(location.entry().info()), members.size()));
            members.forEach(hit -> group.add(new DefaultMutableTreeNode(hit)));
            root.add(group);
        });
        tree.setModel(new DefaultTreeModel(root));
        Swing.expandAll(tree, 400);
    }

    private void openSelected() {
        if (!(tree.getLastSelectedPathComponent() instanceof DefaultMutableTreeNode node)) {
            return;
        }
        Hit hit = node.getUserObject() instanceof Hit direct ? direct : node.getUserObject() instanceof Group && node.getChildCount() > 0
                ? (Hit) ((DefaultMutableTreeNode) node.getChildAt(0)).getUserObject() : null;
        if (hit != null) {
            open(bench, workspace, hit, node.getUserObject() instanceof Group);
        }
    }

    /** Opens the place of a search result, as exactly as the view allows. */
    static void open(Workbench bench, Workspace workspace, Hit hit, boolean onlyClass) {
        bench.navigator.remember();
        if (hit.kind().equals("text")) {
            String path = hit.className();
            int separator = path.lastIndexOf("!/");
            Container container = separator < 0 ? workspace.primary() : workspace.embedded().stream().filter(inner -> inner.id().equals(path.substring(0, separator))).findFirst().orElse(workspace.primary());
            bench.openFile(workspace, container, separator < 0 ? path : path.substring(separator + 2), hit.line());
            return;
        }
        String member = onlyClass ? null : hit.member();
        int open = member == null ? -1 : member.indexOf('(');
        String name = member == null ? null : open < 0 ? member : member.substring(0, open);
        String desc = open < 0 ? null : member.substring(open);
        ClassEditor editor = bench.openClass(workspace, hit.className(), name, desc);
        if (editor == null || name == null || hit.instruction() < 0) {
            return;
        }
        if (!editor.view().equals(ClassEditor.JAVA)) {
            editor.showInstruction(hit.className(), name, desc, hit.instruction());
            return;
        }
        String text = hit.text();
        boolean literal = hit.kind().equals("string") || hit.kind().equals("number");
        String used = literal ? null : text.replaceFirst("\\(.*", "").replaceFirst(" : .*", "").replaceFirst("\\s.*", "");
        int dot = used == null ? -1 : used.lastIndexOf('.');
        boolean isMember = hit.kind().matches("call|handle|read|write");
        String usedOwner = used == null ? null : Names.internal(isMember && dot > 0 ? used.substring(0, dot) : used);
        String usedName = isMember && dot > 0 ? used.substring(dot + 1) : null;
        editor.whenJavaIsShown(() -> editor.showUse(hit.className(), name, desc, usedOwner, usedName, literal ? text : null));
    }

    /** Number of rows, for tests. */
    int rows() {
        return tree.getRowCount();
    }
}

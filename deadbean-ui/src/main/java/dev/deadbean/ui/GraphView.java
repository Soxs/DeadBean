package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JPanel;

import dev.deadbean.analysis.ControlFlow;
import dev.deadbean.workspace.Describe;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

/** The paths through one method, as a picture. */
final class GraphView extends JPanel {
    private static final int MOST_LINES = 24;

    private final ClassEditor editor;
    private final GraphPane graph = new GraphPane();
    private final JComboBox<MethodNode> chooser = new JComboBox<>();
    private byte[] shown;
    private ClassNode node;
    private boolean filling;
    private String mermaid = "";

    GraphView(ClassEditor editor) {
        super(new BorderLayout());
        this.editor = editor;
        chooser.setMaximumRowCount(24);
        chooser.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focused) {
                super.getListCellRendererComponent(list, value, index, selected, focused);
                setText(value instanceof MethodNode method ? Describe.member(method.name + method.desc) : "No methods with code");
                return this;
            }
        });
        chooser.addActionListener(e -> {
            if (!filling) {
                draw();
            }
        });
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 6));
        top.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Themes.color("line")));
        top.add(chooser);
        top.add(Swing.button("Fit", graph::fit));
        top.add(Swing.button("Copy as Mermaid", () -> {
            Swing.copy(mermaid);
            editor.bench.status("Copied. Many chat clients and GitHub draw this text as a diagram");
        }));
        top.add(Swing.button("Save picture...", () -> editor.bench.dialogs.savePicture(graph.image(), "graph.png")));
        add(top, BorderLayout.PAGE_START);
        add(graph, BorderLayout.CENTER);
        graph.setToolTipText("Drag to move, turn the wheel to zoom, double-click a block to see its code");
        graph.onOpen(value -> {
            if (value instanceof ControlFlow.Block block && !block.nodes().isEmpty()) {
                MethodNode method = (MethodNode) chooser.getSelectedItem();
                int index = 0;
                for (var insn : method.instructions) {
                    if (insn == block.nodes().get(0)) {
                        break;
                    }
                    index += insn.getOpcode() >= 0 ? 1 : 0;
                }
                editor.showInstruction(editor.selectedClass(), method.name, method.desc, index);
            }
        });
    }

    void ensureLoaded() {
        Workspace.Location location = editor.workspace.find(editor.selectedClass());
        if (location == null || !location.entry().isReadable()) {
            graph.show(List.of(), List.of());
            return;
        }
        if (location.entry().bytes() == shown) {
            return;
        }
        shown = location.entry().bytes();
        MethodNode before = (MethodNode) chooser.getSelectedItem();
        node = location.entry().node();
        filling = true;
        chooser.removeAllItems();
        node.methods.stream().filter(method -> method.instructions.size() > 0).forEach(chooser::addItem);
        if (before != null) {
            pick(before.name, before.desc);
        }
        filling = false;
        draw();
    }

    private boolean pick(String name, String desc) {
        for (int i = 0; i < chooser.getItemCount(); i++) {
            MethodNode method = chooser.getItemAt(i);
            if (method.name.equals(name) && (desc == null || method.desc.equals(desc))) {
                if (chooser.getSelectedIndex() == i) {
                    return false;
                }
                chooser.setSelectedIndex(i);
                return true;
            }
        }
        return false;
    }

    void reveal(String name, String desc) {
        ensureLoaded();
        if (name != null) {
            pick(name, desc);
        }
    }

    private void draw() {
        if (!(chooser.getSelectedItem() instanceof MethodNode method)) {
            graph.show(List.of(), List.of());
            return;
        }
        ControlFlow flow = ControlFlow.of(node, method);
        mermaid = flow.toMermaid();
        List<GraphPane.Node> nodes = new ArrayList<>();
        for (ControlFlow.Block block : flow.blocks()) {
            List<String> lines = block.instructions();
            if (lines.size() > MOST_LINES) {
                List<String> cut = new ArrayList<>(lines.subList(0, MOST_LINES - 3));
                cut.add("... " + (lines.size() - MOST_LINES + 1) + " more");
                cut.addAll(lines.subList(lines.size() - 2, lines.size()));
                lines = cut;
            }
            nodes.add(new GraphPane.Node("B" + block.id() + (block.line() > 0 ? "   line " + block.line() : ""), lines, "muted", block));
        }
        List<GraphPane.Edge> edges = new ArrayList<>();
        for (ControlFlow.Edge edge : flow.edges()) {
            edges.add(switch (edge.kind()) {
                case TRUE -> new GraphPane.Edge(edge.from(), edge.to(), "true", "good", false);
                case FALSE -> new GraphPane.Edge(edge.from(), edge.to(), "false", "bad", false);
                case CASE -> new GraphPane.Edge(edge.from(), edge.to(), edge.label(), "warning", false);
                case EXCEPTION -> new GraphPane.Edge(edge.from(), edge.to(), edge.label(), "muted", true);
                default -> new GraphPane.Edge(edge.from(), edge.to(), "", "muted", false);
            });
        }
        graph.show(nodes, edges);
    }
}

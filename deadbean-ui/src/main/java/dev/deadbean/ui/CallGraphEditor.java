package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;

import dev.deadbean.analysis.CallGraph;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.Describe;
import dev.deadbean.workspace.Workspace;

/** Who calls a method, or what it calls, over several steps. */
final class CallGraphEditor extends JPanel implements Editor {
    private static final int MOST = 120;

    private final Workbench bench;
    private final Workspace workspace;
    private final CallGraph.Method start;
    private final GraphPane pane = new GraphPane();
    private final JComboBox<String> direction = new JComboBox<>(new String[] {"Who calls it", "What it calls"});
    private final JSpinner depth = new JSpinner(new SpinnerNumberModel(2, 1, 12, 1));

    CallGraphEditor(Workbench bench, Workspace workspace, String owner, String name, String desc) {
        super(new BorderLayout());
        this.bench = bench;
        this.workspace = workspace;
        this.start = new CallGraph.Method(owner, name, desc);
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 6));
        top.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Themes.color("line")));
        top.add(direction);
        top.add(Swing.hint("Steps"));
        top.add(depth);
        top.add(Swing.button("Fit", pane::fit));
        top.add(Swing.button("Save picture...", () -> bench.dialogs.savePicture(pane.image(), "calls.png")));
        add(top, BorderLayout.PAGE_START);
        add(pane, BorderLayout.CENTER);
        direction.addActionListener(e -> load());
        depth.addChangeListener(e -> load());
        pane.setToolTipText("Drag to move, turn the wheel to zoom, double-click a method to open it");
        pane.onOpen(value -> {
            CallGraph.Method method = (CallGraph.Method) value;
            bench.navigator.remember();
            bench.openDeclaration(workspace, method.owner(), method.name(), method.desc());
        });
        load();
    }

    private void load() {
        boolean incoming = direction.getSelectedIndex() == 0;
        int steps = (Integer) depth.getValue();
        bench.tasks.run("Following calls", work -> {
            CallGraph graph = CallGraph.build(workspace, true, work);
            Map<CallGraph.Method, Integer> index = new LinkedHashMap<>();
            List<GraphPane.Edge> edges = new ArrayList<>();
            index.put(start, 0);
            List<CallGraph.Method> level = List.of(start);
            boolean cut = false;
            for (int i = 0; i < steps && !level.isEmpty(); i++) {
                List<CallGraph.Method> next = new ArrayList<>();
                for (CallGraph.Method method : level) {
                    for (CallGraph.Method other : incoming ? graph.callers(method) : graph.callees(method)) {
                        if (!index.containsKey(other)) {
                            if (index.size() >= MOST) {
                                cut = true;
                                continue;
                            }
                            index.put(other, index.size());
                            next.add(other);
                        }
                        int here = index.get(method);
                        int there = index.get(other);
                        edges.add(incoming ? new GraphPane.Edge(there, here, "", "muted", false) : new GraphPane.Edge(here, there, "", "muted", false));
                    }
                }
                level = next;
            }
            List<GraphPane.Node> nodes = new ArrayList<>();
            for (CallGraph.Method method : index.keySet()) {
                boolean own = workspace.find(method.owner()) != null;
                nodes.add(new GraphPane.Node(Names.simple(method.owner()) + "." + Describe.member(method.name() + method.desc()), List.of(), method.equals(start) ? "good" : own ? "syntax.method" : "muted", method));
            }
            boolean incomplete = cut;
            return (Runnable) () -> {
                pane.show(nodes, edges);
                if (incomplete) {
                    bench.status("Only the first " + MOST + " methods are shown");
                }
            };
        }, Runnable::run);
    }

    @Override
    public JComponent component() {
        return this;
    }

    @Override
    public String title() {
        return "Calls: " + (start.name().equals("<init>") ? Names.simple(start.owner()) : start.name());
    }

    @Override
    public Icon icon() {
        return Icons.GRAPH;
    }

    @Override
    public String explanation() {
        return start.toString();
    }

    @Override
    public Workspace workspace() {
        return workspace;
    }
}

package dev.deadbean.analysis;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import dev.deadbean.asm.Disassembler;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;

/** A method as basic blocks with the jumps between them. */
public final class ControlFlow {
    public enum EdgeKind { NEXT, JUMP, TRUE, FALSE, CASE, EXCEPTION }

    /** @param label the case value or exception type, otherwise empty */
    public record Edge(int from, int to, EdgeKind kind, String label) {
    }

    /**
     * @param line         first source line, or -1
     * @param instructions the code, one instruction per entry
     */
    public record Block(int id, int line, List<AbstractInsnNode> nodes, List<String> instructions) {
    }

    private final List<Block> blocks = new ArrayList<>();
    private final List<Edge> edges = new ArrayList<>();

    private ControlFlow() {
    }

    public List<Block> blocks() {
        return blocks;
    }

    public List<Edge> edges() {
        return edges;
    }

    public static ControlFlow of(ClassNode owner, MethodNode method) {
        ControlFlow graph = new ControlFlow();
        AbstractInsnNode[] code = method.instructions.toArray();
        TreeSet<Integer> starts = new TreeSet<>();
        Map<AbstractInsnNode, Integer> index = new IdentityHashMap<>();
        for (int i = 0; i < code.length; i++) {
            index.put(code[i], i);
        }
        starts.add(0);
        for (int i = 0; i < code.length; i++) {
            boolean ends = false;
            switch (code[i]) {
                case JumpInsnNode jump -> {
                    starts.add(index.get(jump.label));
                    ends = true;
                }
                case TableSwitchInsnNode table -> {
                    starts.add(index.get(table.dflt));
                    table.labels.forEach(label -> starts.add(index.get(label)));
                    ends = true;
                }
                case LookupSwitchInsnNode lookup -> {
                    starts.add(index.get(lookup.dflt));
                    lookup.labels.forEach(label -> starts.add(index.get(label)));
                    ends = true;
                }
                default -> ends = isExit(code[i].getOpcode());
            }
            if (ends && i + 1 < code.length) {
                starts.add(i + 1);
            }
        }
        for (TryCatchBlockNode block : method.tryCatchBlocks) {
            starts.add(index.get(block.start));
            starts.add(index.get(block.end));
            starts.add(index.get(block.handler));
        }
        // Blocks that only hold labels merge into whatever follows.
        int[] blockAt = new int[code.length + 1];
        List<Integer> order = new ArrayList<>(starts);
        List<int[]> ranges = new ArrayList<>();
        for (int i = 0; i < order.size(); i++) {
            int from = order.get(i);
            int to = i + 1 < order.size() ? order.get(i + 1) : code.length;
            boolean hasCode = false;
            for (int j = from; j < to; j++) {
                hasCode |= code[j].getOpcode() >= 0;
                blockAt[j] = ranges.size();
            }
            if (hasCode) {
                ranges.add(new int[] {from, to});
            }
        }
        int previousLine = -1;
        for (int[] range : ranges) {
            List<AbstractInsnNode> nodes = new ArrayList<>();
            List<String> text = new ArrayList<>();
            int line = -1;
            for (int j = range[0]; j < range[1]; j++) {
                if (code[j] instanceof LineNumberNode number) {
                    line = line < 0 ? number.line : line;
                    previousLine = number.line;
                } else if (code[j].getOpcode() >= 0) {
                    nodes.add(code[j]);
                    text.add(Disassembler.instruction(owner, method, code[j]));
                }
            }
            graph.blocks.add(new Block(graph.blocks.size(), line < 0 ? previousLine : line, nodes, text));
        }
        for (int id = 0; id < ranges.size(); id++) {
            graph.link(id, blockAt, index);
        }
        for (TryCatchBlockNode block : method.tryCatchBlocks) {
            int handler = blockAt[index.get(block.handler)];
            for (int id = 0; id < ranges.size(); id++) {
                boolean covered = ranges.get(id)[0] < index.get(block.end) && ranges.get(id)[1] > index.get(block.start);
                if (covered) {
                    graph.edges.add(new Edge(id, handler, EdgeKind.EXCEPTION, block.type == null ? "any" : block.type.replace('/', '.')));
                }
            }
        }
        return graph;
    }

    private static boolean isExit(int opcode) {
        return opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN || opcode == Opcodes.ATHROW || opcode == Opcodes.RET;
    }

    private void link(int id, int[] blockAt, Map<AbstractInsnNode, Integer> index) {
        List<AbstractInsnNode> nodes = blocks.get(id).nodes();
        AbstractInsnNode last = nodes.get(nodes.size() - 1);
        switch (last) {
            case JumpInsnNode jump -> {
                int target = target(jump.label, blockAt, index);
                boolean always = jump.getOpcode() == Opcodes.GOTO;
                add(id, target, always ? EdgeKind.JUMP : EdgeKind.TRUE, "");
                if (!always && id + 1 < blocks.size()) {
                    add(id, id + 1, EdgeKind.FALSE, "");
                }
            }
            case TableSwitchInsnNode table -> {
                for (int i = 0; i < table.labels.size(); i++) {
                    if (table.labels.get(i) != table.dflt) {
                        add(id, target(table.labels.get(i), blockAt, index), EdgeKind.CASE, String.valueOf(table.min + i));
                    }
                }
                add(id, target(table.dflt, blockAt, index), EdgeKind.CASE, "default");
            }
            case LookupSwitchInsnNode lookup -> {
                for (int i = 0; i < lookup.labels.size(); i++) {
                    add(id, target(lookup.labels.get(i), blockAt, index), EdgeKind.CASE, String.valueOf(lookup.keys.get(i)));
                }
                add(id, target(lookup.dflt, blockAt, index), EdgeKind.CASE, "default");
            }
            default -> {
                if (!isExit(last.getOpcode()) && id + 1 < blocks.size()) {
                    add(id, id + 1, EdgeKind.NEXT, "");
                }
            }
        }
    }

    private static int target(LabelNode label, int[] blockAt, Map<AbstractInsnNode, Integer> index) {
        return blockAt[index.get(label)];
    }

    private void add(int from, int to, EdgeKind kind, String label) {
        // A label at the very end of a method has no block.
        if (to < blocks.size()) {
            edges.add(new Edge(from, to, kind, label));
        }
    }

    private static String edgeText(Edge edge) {
        return switch (edge.kind()) {
            case TRUE -> "true";
            case FALSE -> "false";
            case CASE -> edge.label();
            case EXCEPTION -> "catch " + edge.label();
            default -> "";
        };
    }

    /** The graph as a Mermaid flowchart, which many chat clients and GitHub draw. */
    public String toMermaid() {
        StringBuilder text = new StringBuilder("flowchart TD\n");
        for (Block block : blocks) {
            text.append("    B").append(block.id()).append("[\"").append("B").append(block.id()).append("<br/>")
                    .append(String.join("<br/>", block.instructions().stream().map(ControlFlow::mermaid).toList())).append("\"]\n");
        }
        for (Edge edge : edges) {
            String label = edgeText(edge);
            String arrow = edge.kind() == EdgeKind.EXCEPTION ? "-.->" : "-->";
            text.append("    B").append(edge.from()).append(' ').append(arrow)
                    .append(label.isEmpty() ? " " : "|\"" + mermaid(label) + "\"| ").append('B').append(edge.to()).append('\n');
        }
        return text.toString();
    }

    private static String mermaid(String text) {
        String shown = text.length() > 90 ? text.substring(0, 90) + "…" : text;
        return shown.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;").replace("#", "&#35;");
    }

    /** The graph for Graphviz. */
    public String toDot() {
        StringBuilder text = new StringBuilder("digraph method {\n    node [shape=box, fontname=\"monospace\"];\n");
        for (Block block : blocks) {
            text.append("    B").append(block.id()).append(" [label=\"B").append(block.id()).append("\\l")
                    .append(String.join("\\l", block.instructions().stream().map(ControlFlow::dot).toList())).append("\\l\"];\n");
        }
        for (Edge edge : edges) {
            text.append("    B").append(edge.from()).append(" -> B").append(edge.to()).append(" [label=\"").append(dot(edgeText(edge)))
                    .append(edge.kind() == EdgeKind.EXCEPTION ? "\", style=dashed];\n" : "\"];\n");
        }
        return text.append("}\n").toString();
    }

    private static String dot(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /** The graph as indented text, compact enough to paste anywhere. */
    public String toText() {
        StringBuilder text = new StringBuilder();
        for (Block block : blocks) {
            text.append('B').append(block.id()).append(block.line() > 0 ? " (line " + block.line() + ")" : "").append(":\n");
            block.instructions().forEach(insn -> text.append("    ").append(insn).append('\n'));
            for (Edge edge : edges) {
                if (edge.from() == block.id()) {
                    String label = edgeText(edge);
                    text.append("    -> B").append(edge.to()).append(label.isEmpty() ? "" : " [" + label + "]").append('\n');
                }
            }
        }
        return text.toString();
    }
}

package dev.deadbean.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.deadbean.bytecode.ClassNodes;
import dev.deadbean.samples.Shop;
import dev.deadbean.support.TestClasses;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.tree.ClassNode;

class GraphTest {
    private static final String SHOP = "dev/deadbean/samples/Shop";

    @Test
    void callGraphFollowsLambdasAndOverrides() throws Exception {
        Workspace workspace = TestClasses.of(Shop.class, Shop.Item.class, Shop.Size.class, Shop.Visitor.class, Class.forName("dev.deadbean.samples.Shop$1"));
        CallGraph graph = CallGraph.build(workspace, true, Work.NONE);
        CallGraph.Method accept = new CallGraph.Method(SHOP, "accept", "(L" + SHOP + "$Visitor;)V");
        CallGraph.Method describe = new CallGraph.Method(SHOP, "describe", "(L" + SHOP + "$Size;)Ljava/lang/String;");
        assertTrue(graph.callers(accept).contains(describe));
        CallGraph.Method implementation = new CallGraph.Method(SHOP + "$1", "visit", "(L" + SHOP + "$Item;)V");
        assertTrue(graph.callees(accept).contains(implementation), "The interface call can reach the anonymous class: " + graph.callees(accept));
        assertEquals(3, graph.path(describe, implementation).size());
        assertFalse(graph.tree(describe, false, 3, 100).children().isEmpty());
    }

    @Test
    void controlFlowCoversEveryInstruction() {
        for (ClassEntry entry : TestClasses.jdk("java.base", "java/util/regex")) {
            ClassNode node = entry.node();
            node.methods.stream().filter(m -> m.instructions.size() > 0).forEach(method -> {
                ControlFlow graph = ControlFlow.of(node, method);
                long expected = 0;
                for (var insn : method.instructions) {
                    expected += insn.getOpcode() >= 0 ? 1 : 0;
                }
                assertEquals(expected, graph.blocks().stream().mapToLong(b -> b.nodes().size()).sum(), entry.name() + "." + method.name);
                graph.edges().forEach(edge -> assertTrue(edge.to() < graph.blocks().size() && edge.from() < graph.blocks().size()));
            });
        }
    }

    @Test
    void controlFlowShowsBranchesAndHandlers() {
        ClassNode node = TestClasses.entry(Shop.class).node();
        ControlFlow graph = ControlFlow.of(node, ClassNodes.method(node, "parse", null));
        assertTrue(graph.edges().stream().anyMatch(e -> e.kind() == ControlFlow.EdgeKind.EXCEPTION && e.label().equals("java.lang.NumberFormatException")));
        assertTrue(graph.toMermaid().startsWith("flowchart TD\n    B0["));
        assertTrue(graph.toText().contains("[catch java.lang.NumberFormatException]"));
        ControlFlow add = ControlFlow.of(node, ClassNodes.method(node, "add", null));
        assertTrue(add.edges().stream().anyMatch(e -> e.kind() == ControlFlow.EdgeKind.TRUE));
        assertTrue(add.edges().stream().anyMatch(e -> e.kind() == ControlFlow.EdgeKind.FALSE));
    }
}

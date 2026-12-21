package dev.deadbean.transform;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.deadbean.bytecode.ClassNodes;
import dev.deadbean.transform.Constants.Nullness;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;

/** Transformers that undo tangled control flow. */
final class FlowPasses {
    private FlowPasses() {
    }

    /** Runs a change on every method that has code without subroutines. */
    private abstract static class MethodTransformer implements Transformer {
        @Override
        public Category category() {
            return Category.FLOW;
        }

        @Override
        public final int transform(ClassNode node, TransformContext context) {
            int count = 0;
            for (MethodNode method : node.methods) {
                if (method.instructions.size() == 0 || ClassNodes.hasSubroutines(method)) {
                    continue;
                }
                int changes = transform(node, method, context);
                if (changes > 0) {
                    context.changed(method);
                    count += changes;
                }
            }
            return count;
        }

        abstract int transform(ClassNode node, MethodNode method, TransformContext context);
    }

    static final class FoldPredicates extends MethodTransformer {
        @Override
        public String id() {
            return "fold-predicates";
        }

        @Override
        public String displayName() {
            return "Remove fake conditions";
        }

        @Override
        public String description() {
            return "Resolves branches and switches that always go the same way";
        }

        @Override
        int transform(ClassNode node, MethodNode method, TransformContext context) {
            Frame<BasicValue>[] frames = Constants.analyze(node.name, method, context.emulator());
            if (frames == null) {
                return 0;
            }
            AbstractInsnNode[] code = method.instructions.toArray();
            int count = 0;
            for (int i = 0; i < code.length; i++) {
                if (frames[i] == null) {
                    continue;
                }
                Outcome outcome = decide(code[i], frames[i]);
                if (outcome == null) {
                    continue;
                }
                InsnList replacement = new InsnList();
                for (int j = 0; j < outcome.operands(); j++) {
                    replacement.add(Insns.pop(1));
                }
                if (outcome.target() != null) {
                    replacement.add(new JumpInsnNode(Opcodes.GOTO, outcome.target()));
                }
                method.instructions.insert(code[i], replacement);
                method.instructions.remove(code[i]);
                count++;
            }
            return count;
        }
    }

    /** @param target where the branch always goes, or null for the next instruction */
    private record Outcome(int operands, LabelNode target) {
    }

    /** Where a branch goes for the values in a frame, or null when it depends. */
    private static Outcome decide(AbstractInsnNode insn, Frame<BasicValue> frame) {
        int opcode = insn.getOpcode();
        switch (insn) {
            case JumpInsnNode jump -> {
                int operands = Insns.jumpOperands(opcode);
                if (operands == 0) {
                    return null;
                }
                Boolean taken = null;
                if (opcode == Opcodes.IFNULL || opcode == Opcodes.IFNONNULL) {
                    Nullness nullness = Constants.nullness(frame.getStack(frame.getStackSize() - 1));
                    taken = nullness == Nullness.UNKNOWN ? null : (nullness == Nullness.NULL) == (opcode == Opcodes.IFNULL);
                } else if (opcode == Opcodes.IF_ACMPEQ || opcode == Opcodes.IF_ACMPNE) {
                    Nullness a = Constants.nullness(frame.getStack(frame.getStackSize() - 1));
                    Nullness b = Constants.nullness(frame.getStack(frame.getStackSize() - 2));
                    if (a == Nullness.NULL && b == Nullness.NULL) {
                        taken = opcode == Opcodes.IF_ACMPEQ;
                    } else if (a == Nullness.NULL && b == Nullness.NOT_NULL || a == Nullness.NOT_NULL && b == Nullness.NULL) {
                        taken = opcode == Opcodes.IF_ACMPNE;
                    }
                } else {
                    Object top = Constants.fromTop(frame, 0);
                    Object below = operands == 2 ? Constants.fromTop(frame, 1) : Integer.valueOf(0);
                    if (top instanceof Integer b && below instanceof Integer a) {
                        taken = operands == 2 ? Insns.compare(opcode, a, b) : Insns.compare(opcode, b, 0);
                    }
                }
                return taken == null ? null : new Outcome(operands, taken ? jump.label : null);
            }
            case TableSwitchInsnNode table -> {
                if (!(Constants.fromTop(frame, 0) instanceof Integer key)) {
                    return null;
                }
                return new Outcome(1, key >= table.min && key <= table.max ? table.labels.get(key - table.min) : table.dflt);
            }
            case LookupSwitchInsnNode lookup -> {
                if (!(Constants.fromTop(frame, 0) instanceof Integer key)) {
                    return null;
                }
                int index = lookup.keys.indexOf(key);
                return new Outcome(1, index >= 0 ? lookup.labels.get(index) : lookup.dflt);
            }
            default -> {
                return null;
            }
        }
    }

    /**
     * Rebuilds code that was cut into pieces and hidden behind a dispatcher, as in
     * {@code while (true) switch (state) { case 7: ...; state = 3; ... }}. When a jump leads to a block that only
     * decides where to go next, and the values it looks at are known, the jump can go straight to its goal.
     */
    static final class Unflatten extends MethodTransformer {
        private static final int LONGEST_CHAIN = 200;

        @Override
        public String id() {
            return "unflatten";
        }

        @Override
        public String displayName() {
            return "Undo flattened control flow";
        }

        @Override
        public String description() {
            return "Connects code blocks directly that were hidden behind a central switch or a chain of checks";
        }

        @Override
        int transform(ClassNode node, MethodNode method, TransformContext context) {
            Set<Integer> states = stateVariables(method);
            Frame<BasicValue>[] frames = states.isEmpty() ? null : Constants.analyze(node.name, method, context.emulator());
            if (frames == null) {
                return 0;
            }
            Constants.Interpreter interpreter = new Constants.Interpreter(context.emulator());
            AbstractInsnNode[] code = method.instructions.toArray();
            Set<LabelNode> used = Insns.usedLabels(method);
            int count = 0;
            for (int i = 0; i < code.length; i++) {
                if (frames[i] == null || code[i].getOpcode() < 0) {
                    continue;
                }
                if (code[i] instanceof JumpInsnNode jump) {
                    Frame<BasicValue> state = new Frame<>(frames[i]);
                    for (int j = 0; j < Insns.jumpOperands(jump.getOpcode()); j++) {
                        state.pop();
                    }
                    LabelNode goal = follow(jump.label, state, states, interpreter);
                    if (goal != null && goal != jump.label && sameHandlers(method, jump.label, goal)) {
                        jump.label = goal;
                        count++;
                    }
                } else if (!Insns.endsBlock(code[i])) {
                    // Falling into a dispatcher works the same way, but needs a jump to skip it.
                    LabelNode next = nextUsedLabel(code[i], used);
                    if (next == null) {
                        continue;
                    }
                    Frame<BasicValue> state = new Frame<>(frames[i]);
                    try {
                        state.execute(code[i], interpreter);
                    } catch (AnalyzerException | RuntimeException e) {
                        continue;
                    }
                    LabelNode goal = follow(next, state, states, interpreter);
                    if (goal != null && goal != next && sameHandlers(method, next, goal)) {
                        method.instructions.insert(code[i], new JumpInsnNode(Opcodes.GOTO, goal));
                        count++;
                    }
                }
            }
            if (count > 0) {
                context.dispatchers(method).addAll(states);
            }
            return count;
        }

        /**
         * Variables that only ever hold constants, and at least three different ones. That is how a dispatcher
         * remembers where to go; loop counters and flags in ordinary code look different.
         */
        private static Set<Integer> stateVariables(MethodNode method) {
            Map<Integer, Set<Object>> values = new HashMap<>();
            Set<Integer> excluded = new HashSet<>();
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof IincInsnNode iinc) {
                    excluded.add(iinc.var);
                } else if (insn instanceof VarInsnNode store && store.getOpcode() >= Opcodes.ISTORE && store.getOpcode() <= Opcodes.ASTORE) {
                    AbstractInsnNode before = store.getPrevious();
                    while (before != null && before.getOpcode() < 0) {
                        before = before.getPrevious();
                    }
                    Object constant = before == null ? null : Constants.pushed(before);
                    if (constant instanceof Integer && store.getOpcode() == Opcodes.ISTORE) {
                        values.computeIfAbsent(store.var, k -> new HashSet<>()).add(constant);
                    } else {
                        excluded.add(store.var);
                    }
                }
            }
            values.keySet().removeAll(excluded);
            values.entrySet().removeIf(entry -> entry.getValue().size() < 3 || !choosesItsOwnFuture(method, entry.getKey()));
            return values.keySet();
        }

        /**
         * Whether reading the variable leads to several places that set it again. Compilers use a similar variable
         * for switches on strings, but there the value is always reset first, in one place.
         */
        private static boolean choosesItsOwnFuture(MethodNode method, int variable) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn.getOpcode() != Opcodes.ILOAD || ((VarInsnNode) insn).var != variable) {
                    continue;
                }
                Set<AbstractInsnNode> next = Collections.newSetFromMap(new IdentityHashMap<>());
                Set<AbstractInsnNode> seen = Collections.newSetFromMap(new IdentityHashMap<>());
                Deque<AbstractInsnNode> queue = new ArrayDeque<>(List.of(insn));
                while (!queue.isEmpty()) {
                    AbstractInsnNode current = queue.poll();
                    if (!seen.add(current)) {
                        continue;
                    }
                    if (current.getOpcode() == Opcodes.ISTORE && ((VarInsnNode) current).var == variable) {
                        next.add(current);
                        continue;
                    }
                    switch (current) {
                        case JumpInsnNode jump -> queue.add(jump.label);
                        case TableSwitchInsnNode table -> {
                            queue.add(table.dflt);
                            queue.addAll(table.labels);
                        }
                        case LookupSwitchInsnNode lookup -> {
                            queue.add(lookup.dflt);
                            queue.addAll(lookup.labels);
                        }
                        default -> {
                        }
                    }
                    if (!Insns.endsBlock(current) && current.getNext() != null) {
                        queue.add(current.getNext());
                    }
                }
                if (next.size() >= 2) {
                    return true;
                }
            }
            return false;
        }

        private static LabelNode nextUsedLabel(AbstractInsnNode insn, Set<LabelNode> used) {
            for (AbstractInsnNode next = insn.getNext(); next != null && next.getOpcode() < 0; next = next.getNext()) {
                if (next instanceof LabelNode label && used.contains(label)) {
                    return label;
                }
            }
            return null;
        }

        /** Runs decision-only blocks with the known values. Returns the first place with real work, or null. */
        private static LabelNode follow(LabelNode start, Frame<BasicValue> state, Set<Integer> states, Constants.Interpreter interpreter) {
            LabelNode reached = null;
            boolean readsState = false;
            LabelNode current = start;
            Set<LabelNode> seen = new HashSet<>();
            for (int blocks = 0; blocks < LONGEST_CHAIN && seen.add(current); blocks++) {
                Frame<BasicValue> inside = new Frame<>(state);
                int height = inside.getStackSize();
                AbstractInsnNode insn = Insns.nextReal(current);
                LabelNode next = null;
                while (insn != null) {
                    if (insn instanceof JumpInsnNode || insn instanceof TableSwitchInsnNode || insn instanceof LookupSwitchInsnNode) {
                        if (insn.getOpcode() == Opcodes.GOTO) {
                            next = ((JumpInsnNode) insn).label;
                            break;
                        }
                        Outcome outcome = decide(insn, inside);
                        if (outcome == null) {
                            break;
                        }
                        for (int i = 0; i < outcome.operands(); i++) {
                            inside.pop();
                        }
                        if (outcome.target() != null) {
                            next = outcome.target();
                            break;
                        }
                        insn = Insns.nextReal(insn);
                        continue;
                    }
                    if (!isDecision(insn)) {
                        break;
                    }
                    readsState |= insn.getOpcode() == Opcodes.ILOAD && states.contains(((VarInsnNode) insn).var);
                    try {
                        inside.execute(insn, interpreter);
                    } catch (AnalyzerException | RuntimeException e) {
                        break;
                    }
                    insn = Insns.nextReal(insn);
                }
                // The skipped code must leave the stack as it was, or the goal would find too much on it.
                if (next == null || inside.getStackSize() != height) {
                    break;
                }
                reached = readsState ? next : null;
                current = next;
            }
            return reached;
        }

        /** Loads and calculations that nothing but the decision depends on. */
        private static boolean isDecision(AbstractInsnNode insn) {
            int opcode = insn.getOpcode();
            return Insns.harmlessPush(insn) > 0 || opcode == Opcodes.NOP || opcode >= Opcodes.POP && opcode <= Opcodes.SWAP
                    || !Insns.canThrow(insn) && (opcode >= Opcodes.IADD && opcode <= Opcodes.LXOR || opcode >= Opcodes.I2L && opcode <= Opcodes.DCMPG);
        }

        /** Jumping across the border of a try block would change which handler is responsible. */
        private static boolean sameHandlers(MethodNode method, LabelNode a, LabelNode b) {
            if (method.tryCatchBlocks == null || method.tryCatchBlocks.isEmpty()) {
                return true;
            }
            int first = method.instructions.indexOf(a);
            int second = method.instructions.indexOf(b);
            for (TryCatchBlockNode block : method.tryCatchBlocks) {
                int start = method.instructions.indexOf(block.start);
                int end = method.instructions.indexOf(block.end);
                if ((first >= start && first < end) != (second >= start && second < end)) {
                    return false;
                }
            }
            return true;
        }
    }

    static final class SimplifyFlow extends MethodTransformer {
        @Override
        public String id() {
            return "simplify-flow";
        }

        @Override
        public String displayName() {
            return "Simplify jumps";
        }

        @Override
        public String description() {
            return "Removes detours and puts code that was moved around back in reading order";
        }

        @Override
        int transform(ClassNode node, MethodNode method, TransformContext context) {
            int count = 0;
            for (AbstractInsnNode insn : method.instructions.toArray()) {
                switch (insn) {
                    case JumpInsnNode jump -> {
                        LabelNode direct = skipGotos(jump.label);
                        if (direct != jump.label) {
                            jump.label = direct;
                            count++;
                        }
                        // A jump to the instruction that comes next anyway.
                        if (Insns.nextReal(jump) != null && Insns.nextReal(jump) == Insns.nextReal(jump.label) && isAhead(jump, jump.label)) {
                            for (int i = 0; i < Insns.jumpOperands(jump.getOpcode()); i++) {
                                method.instructions.insertBefore(jump, Insns.pop(1));
                            }
                            method.instructions.remove(jump);
                            count++;
                        }
                    }
                    case TableSwitchInsnNode table -> {
                        count += skipGotos(table.labels) + (skipGotos(table.dflt) == table.dflt ? 0 : 1);
                        table.dflt = skipGotos(table.dflt);
                    }
                    case LookupSwitchInsnNode lookup -> {
                        count += skipGotos(lookup.labels) + (skipGotos(lookup.dflt) == lookup.dflt ? 0 : 1);
                        lookup.dflt = skipGotos(lookup.dflt);
                    }
                    default -> {
                    }
                }
            }
            return count + inlineBlocks(method);
        }

        private static boolean isAhead(AbstractInsnNode insn, LabelNode label) {
            for (AbstractInsnNode next = insn.getNext(); next != null && next.getOpcode() < 0; next = next.getNext()) {
                if (next == label) {
                    return true;
                }
            }
            return false;
        }

        /** Moves a block that only one goto leads to into the place of that goto. */
        private static int inlineBlocks(MethodNode method) {
            // With debug information the code comes from an ordinary compiler, and moving it would only blur the ranges.
            if (method.localVariables != null && !method.localVariables.isEmpty()) {
                return 0;
            }
            int count = 0;
            boolean again = true;
            while (again && count < 10_000) {
                again = false;
                Map<LabelNode, Integer> references = references(method);
                for (AbstractInsnNode insn : method.instructions.toArray()) {
                    if (insn.getOpcode() == Opcodes.GOTO && insn instanceof JumpInsnNode jump && references.getOrDefault(jump.label, 0) == 1
                            && inline(method, jump, references)) {
                        count++;
                        again = true;
                        break;
                    }
                }
            }
            return count;
        }

        private static Map<LabelNode, Integer> references(MethodNode method) {
            Map<LabelNode, Integer> references = new IdentityHashMap<>();
            for (AbstractInsnNode insn : method.instructions) {
                switch (insn) {
                    case JumpInsnNode jump -> references.merge(jump.label, 1, Integer::sum);
                    case TableSwitchInsnNode table -> {
                        references.merge(table.dflt, 1, Integer::sum);
                        table.labels.forEach(label -> references.merge(label, 1, Integer::sum));
                    }
                    case LookupSwitchInsnNode lookup -> {
                        references.merge(lookup.dflt, 1, Integer::sum);
                        lookup.labels.forEach(label -> references.merge(label, 1, Integer::sum));
                    }
                    default -> {
                    }
                }
            }
            for (TryCatchBlockNode block : method.tryCatchBlocks) {
                references.merge(block.start, 1000, Integer::sum);
                references.merge(block.end, 1000, Integer::sum);
                references.merge(block.handler, 1000, Integer::sum);
            }
            return references;
        }

        private static boolean inline(MethodNode method, JumpInsnNode jump, Map<LabelNode, Integer> references) {
            // Nothing may run into the block from above, not even through other labels right in front of it.
            AbstractInsnNode first = jump.label;
            while (first.getPrevious() != null && first.getPrevious().getOpcode() < 0) {
                first = first.getPrevious();
                if (first instanceof LabelNode label && references.containsKey(label)) {
                    return false;
                }
            }
            AbstractInsnNode before = first.getPrevious();
            if (before == null || !Insns.endsBlock(before)) {
                return false;
            }
            List<AbstractInsnNode> block = new ArrayList<>();
            AbstractInsnNode insn = jump.label;
            while (insn != null) {
                if (insn == jump || insn != jump.label && insn instanceof LabelNode label && references.getOrDefault(label, 0) >= 1000) {
                    return false;
                }
                block.add(insn);
                if (insn.getOpcode() >= 0 && Insns.endsBlock(insn)) {
                    break;
                }
                insn = insn.getNext();
            }
            if (insn == null || !Unflatten.sameHandlers(method, jump.label, labelBefore(method, jump))) {
                return false;
            }
            AbstractInsnNode position = jump;
            for (AbstractInsnNode moved : block) {
                method.instructions.remove(moved);
                method.instructions.insert(position, moved);
                position = moved;
            }
            method.instructions.remove(jump);
            return true;
        }

        private static LabelNode labelBefore(MethodNode method, AbstractInsnNode insn) {
            LabelNode marker = new LabelNode();
            method.instructions.insertBefore(insn, marker);
            return marker;
        }
    }

    private static int skipGotos(List<LabelNode> labels) {
        int count = 0;
        for (int i = 0; i < labels.size(); i++) {
            LabelNode direct = skipGotos(labels.get(i));
            if (direct != labels.get(i)) {
                labels.set(i, direct);
                count++;
            }
        }
        return count;
    }

    private static LabelNode skipGotos(LabelNode label) {
        LabelNode current = label;
        Set<LabelNode> seen = new HashSet<>();
        while (seen.add(current)) {
            AbstractInsnNode first = Insns.nextReal(current);
            if (first == null || first.getOpcode() != Opcodes.GOTO) {
                return current;
            }
            current = ((JumpInsnNode) first).label;
        }
        // Gotos in a circle are an endless loop; leave it as it is.
        return label;
    }

    static final class RemoveDeadCode extends MethodTransformer {
        @Override
        public String id() {
            return "remove-dead-code";
        }

        @Override
        public String displayName() {
            return "Remove unreachable code";
        }

        @Override
        public String description() {
            return "Deletes instructions that can never run, and try blocks that are left with nothing in them";
        }

        @Override
        int transform(ClassNode node, MethodNode method, TransformContext context) {
            Frame<BasicValue>[] frames = Constants.analyze(node.name, method, context.emulator());
            if (frames == null) {
                return 0;
            }
            AbstractInsnNode[] code = method.instructions.toArray();
            int count = 0;
            for (int i = 0; i < code.length; i++) {
                if (frames[i] == null && !(code[i] instanceof LabelNode)) {
                    method.instructions.remove(code[i]);
                    count += code[i].getOpcode() >= 0 ? 1 : 0;
                }
            }
            count += removeEmptyRanges(method);
            return count;
        }

        static int removeEmptyRanges(MethodNode method) {
            int before = method.tryCatchBlocks.size();
            method.tryCatchBlocks.removeIf(block -> isEmpty(method, block.start, block.end));
            if (method.localVariables != null) {
                method.localVariables.removeIf(variable -> isEmpty(method, variable.start, variable.end));
            }
            return before - method.tryCatchBlocks.size();
        }

        private static boolean isEmpty(MethodNode method, LabelNode start, LabelNode end) {
            for (AbstractInsnNode insn = start; insn != null; insn = insn.getNext()) {
                if (insn == end) {
                    return true;
                }
                if (insn.getOpcode() >= 0) {
                    return false;
                }
            }
            return true;
        }
    }

    static final class RemoveFakeCatches extends MethodTransformer {
        @Override
        public String id() {
            return "remove-fake-catches";
        }

        @Override
        public String displayName() {
            return "Remove fake exception handlers";
        }

        @Override
        public String description() {
            return "Deletes handlers that only throw the same exception again, or that guard code which cannot fail";
        }

        @Override
        int transform(ClassNode node, MethodNode method, TransformContext context) {
            int before = method.tryCatchBlocks.size();
            Set<LabelNode> realHandlers = new HashSet<>();
            for (TryCatchBlockNode block : method.tryCatchBlocks) {
                if (canFail(block)) {
                    realHandlers.add(block.handler);
                }
            }
            List<TryCatchBlockNode> kept = new ArrayList<>();
            for (TryCatchBlockNode block : method.tryCatchBlocks) {
                boolean repeated = kept.stream().anyMatch(other -> other.start == block.start && other.end == block.end
                        && (other.type == null || other.type.equals(block.type)));
                if (!repeated && !(onlyRethrows(block.handler) && isLastResort(method, block))
                        && realHandlers.contains(block.handler)) {
                    kept.add(block);
                }
            }
            method.tryCatchBlocks = kept;
            return before - kept.size();
        }

        /** {@code athrow}, possibly after storing the exception and loading it again. */
        private static boolean onlyRethrows(LabelNode handler) {
            AbstractInsnNode first = Insns.nextReal(handler);
            if (first instanceof VarInsnNode store && store.getOpcode() == Opcodes.ASTORE
                    && Insns.nextReal(first) instanceof VarInsnNode load && load.getOpcode() == Opcodes.ALOAD && load.var == store.var) {
                first = Insns.nextReal(Insns.nextReal(first));
            }
            return first != null && first.getOpcode() == Opcodes.ATHROW;
        }

        /** Rethrowing matters when a later, broader handler for the same code would otherwise catch the exception. */
        private static boolean isLastResort(MethodNode method, TryCatchBlockNode block) {
            int index = method.tryCatchBlocks.indexOf(block);
            int start = method.instructions.indexOf(block.start);
            int end = method.instructions.indexOf(block.end);
            int handler = method.instructions.indexOf(block.handler);
            for (TryCatchBlockNode other : method.tryCatchBlocks) {
                // What the handler throws would land in a handler of its own.
                if (method.instructions.indexOf(other.start) <= handler && method.instructions.indexOf(other.end) > handler) {
                    return false;
                }
            }
            for (int i = index + 1; i < method.tryCatchBlocks.size(); i++) {
                TryCatchBlockNode later = method.tryCatchBlocks.get(i);
                if (method.instructions.indexOf(later.start) < end && method.instructions.indexOf(later.end) > start && !onlyRethrows(later.handler)) {
                    return false;
                }
            }
            return true;
        }

        private static boolean canFail(TryCatchBlockNode block) {
            for (AbstractInsnNode insn = block.start; insn != null && insn != block.end; insn = insn.getNext()) {
                if (Insns.canThrow(insn)) {
                    return true;
                }
            }
            return false;
        }
    }

    static final class RemoveDeadStores extends MethodTransformer {
        @Override
        public String id() {
            return "remove-dead-stores";
        }

        @Override
        public String displayName() {
            return "Remove unused variables";
        }

        @Override
        public String description() {
            return "Deletes constants that are stored in variables nobody reads, such as leftover state of flattened code";
        }

        @Override
        int transform(ClassNode node, MethodNode method, TransformContext context) {
            // Named variables tell the reader something even when they are not used, unless they only steered flattened code.
            boolean named = method.localVariables != null && !method.localVariables.isEmpty();
            Set<Integer> dispatchers = context.dispatchers(method);
            if (named && dispatchers.isEmpty()) {
                return 0;
            }
            Set<Integer> read = new HashSet<>();
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof VarInsnNode var && (var.getOpcode() < Opcodes.ISTORE || var.getOpcode() == Opcodes.RET)) {
                    read.add(var.var);
                    if (var.getOpcode() == Opcodes.LLOAD || var.getOpcode() == Opcodes.DLOAD) {
                        read.add(var.var + 1);
                    }
                }
            }
            Set<LabelNode> used = Insns.usedLabels(method);
            Set<AbstractInsnNode> remove = Collections.newSetFromMap(new IdentityHashMap<>());
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof IincInsnNode iinc && !read.contains(iinc.var) && !named) {
                    remove.add(insn);
                }
                boolean constant = Constants.pushed(insn) != null || insn.getOpcode() == Opcodes.ACONST_NULL;
                if (constant && Insns.nextInBlock(insn, used) instanceof VarInsnNode store && store.getOpcode() >= Opcodes.ISTORE
                        && store.getOpcode() <= Opcodes.ASTORE && !read.contains(store.var) && (!named || dispatchers.contains(store.var))) {
                    remove.add(insn);
                    remove.add(store);
                }
            }
            remove.forEach(method.instructions::remove);
            if (named && !remove.isEmpty()) {
                int firstLocal = Type.getArgumentsAndReturnSizes(method.desc) >> 2;
                int parameters = (method.access & Opcodes.ACC_STATIC) == 0 ? firstLocal : firstLocal - 1;
                method.localVariables.removeIf(variable -> variable.index >= parameters && dispatchers.contains(variable.index) && !read.contains(variable.index));
            }
            return remove.size();
        }
    }
}

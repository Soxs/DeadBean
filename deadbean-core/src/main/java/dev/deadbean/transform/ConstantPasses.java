package dev.deadbean.transform;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import dev.deadbean.analysis.ClassFacts;
import dev.deadbean.bytecode.ClassNodes;
import dev.deadbean.mapping.NameGenerator;
import dev.deadbean.util.Parallel;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Hierarchy;
import dev.deadbean.workspace.MemberInfo;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;

/** Transformers that work out values which never change. */
final class ConstantPasses {
    private ConstantPasses() {
    }

    static final class FoldConstants implements Transformer {
        @Override
        public String id() {
            return "fold-constants";
        }

        @Override
        public String displayName() {
            return "Fold constants";
        }

        @Override
        public String description() {
            return "Replaces calculations on known values with their result";
        }

        @Override
        public Category category() {
            return Category.CONSTANTS;
        }

        @Override
        public int transform(ClassNode node, TransformContext context) {
            int count = 0;
            for (MethodNode method : node.methods) {
                int folded = ClassNodes.hasSubroutines(method) ? 0 : fold(node, method, context);
                if (folded > 0) {
                    context.changed(method);
                    count += folded;
                }
            }
            return count;
        }

        private static int fold(ClassNode node, MethodNode method, TransformContext context) {
            Frame<BasicValue>[] frames = Constants.analyze(node.name, method, context.emulator());
            if (frames == null) {
                return 0;
            }
            Constants.Interpreter interpreter = new Constants.Interpreter(context.emulator());
            AbstractInsnNode[] code = method.instructions.toArray();
            int count = 0;
            for (int i = 0; i < code.length; i++) {
                int operands = operands(code[i]);
                if (operands < 0 || frames[i] == null) {
                    continue;
                }
                Frame<BasicValue> after = new Frame<>(frames[i]);
                try {
                    after.execute(code[i], interpreter);
                } catch (AnalyzerException | RuntimeException e) {
                    continue;
                }
                Object result = after.getStackSize() == 0 ? null : Constants.fromTop(after, 0);
                if (result == null) {
                    continue;
                }
                InsnList replacement = new InsnList();
                for (int j = 0; j < operands; j++) {
                    replacement.add(Insns.pop(frames[i].getStack(frames[i].getStackSize() - 1 - j).getSize()));
                }
                replacement.add(Constants.push(result));
                method.instructions.insert(code[i], replacement);
                method.instructions.remove(code[i]);
                count++;
            }
            return count;
        }

        /** Number of values a calculation consumes, or -1 for instructions that are not calculations. */
        private static int operands(AbstractInsnNode insn) {
            int opcode = insn.getOpcode();
            if (opcode >= Opcodes.INEG && opcode <= Opcodes.DNEG || opcode >= Opcodes.I2L && opcode <= Opcodes.I2S) {
                return 1;
            }
            if (opcode >= Opcodes.IADD && opcode <= Opcodes.LXOR || opcode >= Opcodes.LCMP && opcode <= Opcodes.DCMPG) {
                return 2;
            }
            if (insn instanceof MethodInsnNode call && call.owner.startsWith("java/lang/")) {
                return Type.getArgumentTypes(call.desc).length + (opcode == Opcodes.INVOKESTATIC ? 0 : 1);
            }
            return -1;
        }
    }

    static final class TidyStack implements Transformer {
        @Override
        public String id() {
            return "tidy-stack";
        }

        @Override
        public String displayName() {
            return "Tidy the stack";
        }

        @Override
        public String description() {
            return "Removes values that are loaded only to be thrown away, and arithmetic that changes nothing";
        }

        @Override
        public Category category() {
            return Category.CONSTANTS;
        }

        @Override
        public int transform(ClassNode node, TransformContext context) {
            int count = 0;
            for (MethodNode method : node.methods) {
                int before = count;
                boolean again = method.instructions.size() > 0;
                while (again) {
                    int removed = tidy(method);
                    count += removed;
                    again = removed > 0;
                }
                if (count > before) {
                    context.changed(method);
                }
            }
            return count;
        }

        private static int tidy(MethodNode method) {
            Set<LabelNode> used = Insns.usedLabels(method);
            InsnList code = method.instructions;
            int count = 0;
            for (AbstractInsnNode insn = code.getFirst(); insn != null; ) {
                AbstractInsnNode following = insn.getNext();
                AbstractInsnNode second = insn.getOpcode() < 0 ? null : Insns.nextInBlock(insn, used);
                if (insn.getOpcode() == Opcodes.NOP) {
                    code.remove(insn);
                    count++;
                } else if (second != null) {
                    AbstractInsnNode third = Insns.nextInBlock(second, used);
                    if (discards(insn, second)) {
                        following = second.getNext();
                        code.remove(insn);
                        code.remove(second);
                        count++;
                    } else if (third != null && third.getOpcode() == Opcodes.POP2 && Insns.harmlessPush(insn) == 1 && Insns.harmlessPush(second) == 1) {
                        following = third.getNext();
                        code.remove(insn);
                        code.remove(second);
                        code.remove(third);
                        count++;
                    } else if (third != null && third.getOpcode() == Opcodes.SWAP && isPlainPush(insn) && isPlainPush(second)) {
                        code.remove(insn);
                        code.insert(second, insn);
                        code.remove(third);
                        count++;
                    } else if (changesNothing(insn, second)) {
                        following = second.getNext();
                        code.remove(insn);
                        code.remove(second);
                        count++;
                    } else if (third != null) {
                        AbstractInsnNode previous = insn.getPrevious();
                        if (mergeArithmetic(code, insn, second, third, Insns.nextInBlock(third, used))) {
                            // Look again from here, because the result may combine with what follows.
                            following = previous == null ? code.getFirst() : previous;
                            count++;
                        }
                    }
                }
                insn = following;
            }
            return count;
        }

        /** A value pushed and immediately dropped, or stored back where it came from. */
        private static boolean discards(AbstractInsnNode first, AbstractInsnNode second) {
            int size = Insns.harmlessPush(first);
            if (size == 1 && second.getOpcode() == Opcodes.POP || size == 2 && second.getOpcode() == Opcodes.POP2) {
                return true;
            }
            if (first.getOpcode() == Opcodes.DUP2 && second.getOpcode() == Opcodes.POP2 || first.getOpcode() == Opcodes.SWAP && second.getOpcode() == Opcodes.SWAP) {
                return true;
            }
            return first instanceof VarInsnNode load && second instanceof VarInsnNode store && load.var == store.var
                    && store.getOpcode() - load.getOpcode() == Opcodes.ISTORE - Opcodes.ILOAD;
        }

        private static boolean isPlainPush(AbstractInsnNode insn) {
            return Insns.harmlessPush(insn) == 1 && insn.getOpcode() != Opcodes.DUP;
        }

        /** {@code x + 0}, {@code x ^ 0}, {@code x * 1} and so on. */
        private static boolean changesNothing(AbstractInsnNode push, AbstractInsnNode operation) {
            Object value = Constants.pushed(push);
            if (!(value instanceof Integer) && !(value instanceof Long)) {
                return push.getOpcode() == Opcodes.INEG && operation.getOpcode() == Opcodes.INEG
                        || push.getOpcode() == Opcodes.LNEG && operation.getOpcode() == Opcodes.LNEG;
            }
            long number = ((Number) value).longValue();
            return switch (operation.getOpcode()) {
                case Opcodes.IADD, Opcodes.LADD, Opcodes.ISUB, Opcodes.LSUB, Opcodes.IXOR, Opcodes.LXOR, Opcodes.IOR, Opcodes.LOR,
                     Opcodes.ISHL, Opcodes.LSHL, Opcodes.ISHR, Opcodes.LSHR, Opcodes.IUSHR, Opcodes.LUSHR -> number == 0;
                case Opcodes.IMUL, Opcodes.LMUL, Opcodes.IDIV, Opcodes.LDIV -> number == 1;
                case Opcodes.IAND, Opcodes.LAND -> number == -1;
                default -> false;
            };
        }

        /** Turns {@code (x ^ 5) ^ 3} into {@code x ^ 6}. */
        private static boolean mergeArithmetic(InsnList code, AbstractInsnNode push1, AbstractInsnNode op1, AbstractInsnNode push2, AbstractInsnNode op2) {
            Object a = Constants.pushed(push1);
            Object b = Constants.pushed(push2);
            if (op2 == null || a == null || b == null || a.getClass() != b.getClass() || a instanceof String) {
                return false;
            }
            int first = op1.getOpcode();
            int second = op2.getOpcode();
            Object merged = null;
            int operation = first;
            if (first == second && (first == Opcodes.IXOR || first == Opcodes.LXOR || first == Opcodes.IAND || first == Opcodes.LAND
                    || first == Opcodes.IOR || first == Opcodes.LOR || first == Opcodes.IADD || first == Opcodes.LADD || first == Opcodes.IMUL || first == Opcodes.LMUL)) {
                merged = Constants.binary(first, a, b);
            } else if ((first == Opcodes.IADD || first == Opcodes.ISUB) && (second == Opcodes.IADD || second == Opcodes.ISUB)) {
                int left = first == Opcodes.IADD ? (Integer) a : -(Integer) a;
                merged = second == Opcodes.IADD ? left + (Integer) b : left - (Integer) b;
                operation = Opcodes.IADD;
            } else if ((first == Opcodes.LADD || first == Opcodes.LSUB) && (second == Opcodes.LADD || second == Opcodes.LSUB)) {
                long left = first == Opcodes.LADD ? (Long) a : -(Long) a;
                merged = second == Opcodes.LADD ? left + (Long) b : left - (Long) b;
                operation = Opcodes.LADD;
            }
            if (merged == null) {
                return false;
            }
            code.set(push2, Constants.push(merged));
            code.set(op2, new InsnNode(operation));
            code.remove(push1);
            code.remove(op1);
            return true;
        }
    }

    static final class InlineStaticConstants implements Transformer {
        @Override
        public String id() {
            return "inline-constants";
        }

        @Override
        public String displayName() {
            return "Inline constant fields";
        }

        @Override
        public String description() {
            return "Shows the value of numbers and texts that are set once at start-up instead of the field that holds them";
        }

        @Override
        public Category category() {
            return Category.CONSTANTS;
        }

        @Override
        public int transform(ClassNode node, TransformContext context) {
            Set<String> written = context.shared("inline-constants.written", () -> writtenElsewhere(context));
            Map<String, Object> values = context.shared("inline-constants.values", ConcurrentHashMap::new);
            int count = 0;
            for (MethodNode method : node.methods) {
                if (method.name.equals("<clinit>")) {
                    continue;
                }
                List<FieldInsnNode> reads = new ArrayList<>();
                for (AbstractInsnNode insn : method.instructions) {
                    if (insn.getOpcode() == Opcodes.GETSTATIC && isSimple(((FieldInsnNode) insn).desc)) {
                        reads.add((FieldInsnNode) insn);
                    }
                }
                boolean changed = false;
                for (FieldInsnNode read : reads) {
                    Object value = value(read, written, values, context);
                    if (value != null) {
                        method.instructions.set(read, Constants.push(value));
                        changed = true;
                        count++;
                    }
                }
                if (changed) {
                    context.changed(method);
                }
            }
            return count;
        }

        private static boolean isSimple(String desc) {
            return desc.length() == 1 || desc.equals("Ljava/lang/String;");
        }

        private static String key(String owner, String name, String desc) {
            return owner + '.' + name + ' ' + desc;
        }

        private static Object value(FieldInsnNode read, Set<String> written, Map<String, Object> values, TransformContext context) {
            Hierarchy.Declaration declaration = context.hierarchy().findField(read.owner, read.name, read.desc);
            if (declaration == null || context.workspace().find(declaration.owner().name()) == null) {
                return null;
            }
            String owner = declaration.owner().name();
            MemberInfo field = declaration.member();
            // Readable names are better than bare values, so constants of ordinary code stay as they are.
            boolean readable = !NameGenerator.isObfuscated(field.name());
            String key = key(owner, field.name(), field.desc());
            if (readable || written.contains(key)) {
                return null;
            }
            Object missing = InlineStaticConstants.class;
            Object value = values.computeIfAbsent(key, k -> {
                try {
                    Object found = context.emulator().staticFields(owner).get(field.name() + ' ' + field.desc());
                    // When start-up code was cut short, a zero may only mean "not reached yet".
                    boolean usable = context.emulator().isFullyInitialized(owner)
                            && (found instanceof Number || found instanceof String text && text.length() < 65535 / 3);
                    return usable ? found : missing;
                } catch (RuntimeException e) {
                    return missing;
                }
            });
            return value == missing ? null : value;
        }

        /** Static fields that are assigned anywhere but in their own class's initializer. */
        private static Set<String> writtenElsewhere(TransformContext context) {
            Set<String> written = ConcurrentHashMap.newKeySet();
            Hierarchy hierarchy = context.hierarchy();
            Parallel.map(context.workspace().classes(true), Work.NONE, "", entry -> {
                for (ClassFacts.Body body : ClassFacts.of(entry).bodies()) {
                    boolean initializer = body.member() != null && body.member().name().equals("<clinit>");
                    for (ClassFacts.Fact fact : body.facts()) {
                        if (fact.kind() == ClassFacts.Kind.WRITE && !(initializer && fact.owner().equals(entry.name()))) {
                            Hierarchy.Declaration declaration = hierarchy.findField(fact.owner(), fact.name(), fact.desc());
                            written.add(key(declaration == null ? fact.owner() : declaration.owner().name(), fact.name(), fact.desc()));
                        }
                    }
                }
                return null;
            });
            return written;
        }
    }
}

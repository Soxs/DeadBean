package dev.deadbean.transform;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;

/** Small questions about instructions that several transformers ask. */
final class Insns {
    private Insns() {
    }

    /** Labels that something jumps to, or that mark an exception range. */
    static Set<LabelNode> usedLabels(MethodNode method) {
        Set<LabelNode> used = Collections.newSetFromMap(new IdentityHashMap<>());
        for (AbstractInsnNode insn : method.instructions) {
            switch (insn) {
                case JumpInsnNode jump -> used.add(jump.label);
                case TableSwitchInsnNode table -> {
                    used.add(table.dflt);
                    used.addAll(table.labels);
                }
                case LookupSwitchInsnNode lookup -> {
                    used.add(lookup.dflt);
                    used.addAll(lookup.labels);
                }
                default -> {
                }
            }
        }
        if (method.tryCatchBlocks != null) {
            for (TryCatchBlockNode block : method.tryCatchBlocks) {
                used.add(block.start);
                used.add(block.end);
                used.add(block.handler);
            }
        }
        return used;
    }

    /** The next instruction that does something, passing labels, lines and frames. */
    static AbstractInsnNode nextReal(AbstractInsnNode insn) {
        AbstractInsnNode next = insn.getNext();
        while (next != null && next.getOpcode() < 0) {
            next = next.getNext();
        }
        return next;
    }

    /** The next instruction, unless a used label in between means that other code can arrive there. */
    static AbstractInsnNode nextInBlock(AbstractInsnNode insn, Set<LabelNode> used) {
        AbstractInsnNode next = insn.getNext();
        while (next != null && next.getOpcode() < 0) {
            if (next instanceof LabelNode label && used.contains(label)) {
                return null;
            }
            next = next.getNext();
        }
        return next;
    }

    static boolean isMarker(AbstractInsnNode insn) {
        return insn instanceof LabelNode || insn instanceof LineNumberNode || insn instanceof FrameNode;
    }

    /** Whether execution never continues with the instruction after this one. */
    static boolean endsBlock(AbstractInsnNode insn) {
        int opcode = insn.getOpcode();
        return opcode == Opcodes.GOTO || opcode == Opcodes.ATHROW || opcode == Opcodes.RET || opcode == Opcodes.TABLESWITCH
                || opcode == Opcodes.LOOKUPSWITCH || opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN;
    }

    /** Stack places an instruction adds, if all it does is load something harmless; otherwise 0. */
    static int harmlessPush(AbstractInsnNode insn) {
        int opcode = insn.getOpcode();
        if (opcode == Opcodes.ACONST_NULL || opcode >= Opcodes.ICONST_M1 && opcode <= Opcodes.ICONST_5
                || opcode >= Opcodes.FCONST_0 && opcode <= Opcodes.FCONST_2 || opcode == Opcodes.BIPUSH || opcode == Opcodes.SIPUSH
                || opcode == Opcodes.ILOAD || opcode == Opcodes.FLOAD || opcode == Opcodes.ALOAD || opcode == Opcodes.DUP) {
            return 1;
        }
        if (opcode == Opcodes.LCONST_0 || opcode == Opcodes.LCONST_1 || opcode == Opcodes.DCONST_0 || opcode == Opcodes.DCONST_1
                || opcode == Opcodes.LLOAD || opcode == Opcodes.DLOAD) {
            return 2;
        }
        if (insn instanceof LdcInsnNode constant) {
            return constant.cst instanceof Long || constant.cst instanceof Double ? 2
                    : constant.cst instanceof Integer || constant.cst instanceof Float || constant.cst instanceof String ? 1 : 0;
        }
        return 0;
    }

    static InsnNode pop(int size) {
        return new InsnNode(size == 2 ? Opcodes.POP2 : Opcodes.POP);
    }

    static InsnNode pop(Type type) {
        return pop(type.getSize());
    }

    /** Operands a jump takes from the stack. */
    static int jumpOperands(int opcode) {
        if (opcode == Opcodes.GOTO || opcode == Opcodes.JSR) {
            return 0;
        }
        return opcode >= Opcodes.IF_ICMPEQ && opcode <= Opcodes.IF_ACMPNE ? 2 : 1;
    }

    static boolean compare(int opcode, int a, int b) {
        return switch (opcode) {
            case Opcodes.IFEQ, Opcodes.IF_ICMPEQ -> a == b;
            case Opcodes.IFNE, Opcodes.IF_ICMPNE -> a != b;
            case Opcodes.IFLT, Opcodes.IF_ICMPLT -> a < b;
            case Opcodes.IFGE, Opcodes.IF_ICMPGE -> a >= b;
            case Opcodes.IFGT, Opcodes.IF_ICMPGT -> a > b;
            default -> a <= b;
        };
    }

    /** Whether the instruction could make an exception handler run. */
    static boolean canThrow(AbstractInsnNode insn) {
        int opcode = insn.getOpcode();
        if (opcode < 0 || opcode <= Opcodes.SIPUSH || opcode >= Opcodes.ILOAD && opcode <= Opcodes.ALOAD
                || opcode >= Opcodes.ISTORE && opcode <= Opcodes.ASTORE || opcode >= Opcodes.POP && opcode <= Opcodes.SWAP) {
            return false;
        }
        if (insn instanceof LdcInsnNode constant) {
            return !(constant.cst instanceof Number || constant.cst instanceof String);
        }
        if (opcode == Opcodes.IDIV || opcode == Opcodes.LDIV || opcode == Opcodes.IREM || opcode == Opcodes.LREM) {
            return true;
        }
        boolean arithmetic = opcode >= Opcodes.IADD && opcode <= Opcodes.DCMPG;
        boolean jump = opcode >= Opcodes.IFEQ && opcode <= Opcodes.LOOKUPSWITCH || opcode == Opcodes.IFNULL || opcode == Opcodes.IFNONNULL;
        boolean leaves = opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN;
        return !arithmetic && !jump && !leaves && opcode != Opcodes.INSTANCEOF;
    }
}

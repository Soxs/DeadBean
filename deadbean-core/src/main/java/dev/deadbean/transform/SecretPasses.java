package dev.deadbean.transform;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import dev.deadbean.bytecode.ClassNodes;
import dev.deadbean.emulate.EmuObject;
import dev.deadbean.emulate.Emulator;
import dev.deadbean.workspace.Hierarchy;
import dev.deadbean.workspace.MemberInfo;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;

/** Transformers that run the program's own decryption code in the emulator and keep the results. */
final class SecretPasses {
    private SecretPasses() {
    }

    static final class DecryptStrings implements Transformer {
        @Override
        public String id() {
            return "decrypt-strings";
        }

        @Override
        public String displayName() {
            return "Decrypt strings";
        }

        @Override
        public String description() {
            return "Runs the program's string decryption safely in the emulator and shows the text instead of the call";
        }

        @Override
        public Category category() {
            return Category.SECRETS;
        }

        @Override
        public int transform(ClassNode node, TransformContext context) {
            int count = 0;
            for (MethodNode method : node.methods) {
                if (method.instructions.size() == 0 || ClassNodes.hasSubroutines(method) || !callsCandidate(method, context)) {
                    continue;
                }
                Frame<BasicValue>[] frames = Constants.analyze(node.name, method, context.emulator());
                if (frames == null) {
                    continue;
                }
                AbstractInsnNode[] code = method.instructions.toArray();
                int found = 0;
                for (int i = 0; i < code.length; i++) {
                    if (frames[i] == null || !(code[i] instanceof MethodInsnNode call) || !isCandidate(call, context)) {
                        continue;
                    }
                    String text = decrypt(node, method, call, frames[i], context);
                    if (text != null) {
                        InsnList replacement = new InsnList();
                        Type[] types = Type.getArgumentTypes(call.desc);
                        for (int j = types.length - 1; j >= 0; j--) {
                            replacement.add(Insns.pop(types[j]));
                        }
                        replacement.add(new LdcInsnNode(text));
                        method.instructions.insert(call, replacement);
                        method.instructions.remove(call);
                        found++;
                    }
                }
                if (found > 0) {
                    context.changed(method);
                    count += found;
                }
            }
            return count;
        }

        private static boolean callsCandidate(MethodNode method, TransformContext context) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof MethodInsnNode call && isCandidate(call, context)) {
                    return true;
                }
            }
            return false;
        }

        /** A static method of the program that turns constants into text and calculates while doing so. */
        private static boolean isCandidate(MethodInsnNode call, TransformContext context) {
            if (call.getOpcode() != Opcodes.INVOKESTATIC || !call.desc.endsWith(")Ljava/lang/String;") || call.desc.startsWith("()")) {
                return false;
            }
            for (Type type : Type.getArgumentTypes(call.desc)) {
                if (type.getSort() >= Type.ARRAY && !type.getDescriptor().equals("Ljava/lang/String;") && !type.getDescriptor().equals("Ljava/lang/Object;")) {
                    return false;
                }
            }
            Map<String, Boolean> known = context.shared("decrypt-strings.methods", ConcurrentHashMap::new);
            String key = call.owner + '.' + call.name + call.desc;
            Boolean answer = known.get(key);
            if (answer == null) {
                answer = calculates(context.workspace(), call.owner, call.name, call.desc, 2);
                known.put(key, answer);
            }
            return answer;
        }

        /**
         * Decryption works on single characters or bytes. Ordinary helpers that return text, such as lookups in a
         * language file, do not, and must not be replaced.
         */
        private static boolean calculates(Workspace workspace, String owner, String name, String desc, int depth) {
            Hierarchy.Declaration declaration = workspace.hierarchy().findMethod(owner, name, desc);
            Workspace.Location location = declaration == null ? null : workspace.find(declaration.owner().name());
            if (location == null || !location.entry().isReadable()) {
                return false;
            }
            MethodNode method = ClassNodes.method(location.entry().node(ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG), name, desc);
            if (method == null) {
                return false;
            }
            boolean characters = false;
            boolean arithmetic = false;
            boolean crypto = false;
            List<MethodInsnNode> helpers = new ArrayList<>();
            for (AbstractInsnNode insn : method.instructions) {
                int opcode = insn.getOpcode();
                characters |= opcode == Opcodes.CALOAD || opcode == Opcodes.BALOAD || opcode == Opcodes.CASTORE || opcode == Opcodes.BASTORE || opcode == Opcodes.I2C;
                arithmetic |= opcode == Opcodes.IXOR || opcode == Opcodes.LXOR || opcode == Opcodes.ISUB || opcode == Opcodes.IADD || opcode == Opcodes.IREM
                        || opcode == Opcodes.IAND || opcode == Opcodes.ISHL || opcode == Opcodes.IUSHR || opcode == Opcodes.ISHR;
                if (insn instanceof MethodInsnNode call) {
                    characters |= call.name.equals("charAt") || call.name.equals("toCharArray") || call.name.equals("getBytes");
                    crypto |= call.owner.startsWith("javax/crypto/") || call.owner.equals("java/util/Base64$Decoder");
                    if (call.getOpcode() == Opcodes.INVOKESTATIC && depth > 0 && workspace.find(call.owner) != null) {
                        helpers.add(call);
                    }
                }
            }
            if (characters && arithmetic || crypto) {
                return true;
            }
            return helpers.stream().anyMatch(helper -> !(helper.owner.equals(owner) && helper.name.equals(name) && helper.desc.equals(desc))
                    && calculates(workspace, helper.owner, helper.name, helper.desc, depth - 1));
        }

        private static String decrypt(ClassNode node, MethodNode method, MethodInsnNode call, Frame<BasicValue> frame, TransformContext context) {
            Type[] types = Type.getArgumentTypes(call.desc);
            List<Object> arguments = new ArrayList<>();
            for (int i = 0; i < types.length; i++) {
                Object value = Constants.fromTop(frame, types.length - 1 - i);
                if (value == null) {
                    return null;
                }
                arguments.add(value);
            }
            Emulator.Outcome outcome = context.emulator().callFrom(node, method, call, call.owner, call.name, call.desc, arguments);
            return outcome.returned() && outcome.value() instanceof String text && fits(text) ? text : null;
        }
    }

    /** Text constants are limited to 65535 bytes of modified UTF-8. */
    private static boolean fits(String text) {
        long bytes = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            bytes += c >= 1 && c <= 0x7F ? 1 : c <= 0x7FF ? 2 : 3;
        }
        return bytes <= 65535;
    }

    static final class ResolveCalls implements Transformer {
        @Override
        public String id() {
            return "resolve-calls";
        }

        @Override
        public String displayName() {
            return "Resolve hidden calls";
        }

        @Override
        public String description() {
            return "Finds out where obfuscated dynamic calls lead and replaces them with ordinary ones";
        }

        @Override
        public Category category() {
            return Category.SECRETS;
        }

        @Override
        public int transform(ClassNode node, TransformContext context) {
            int count = 0;
            for (MethodNode method : node.methods) {
                int found = 0;
                for (AbstractInsnNode insn : method.instructions.toArray()) {
                    if (insn instanceof InvokeDynamicInsnNode dynamic && !dynamic.bsm.getOwner().startsWith("java/lang/")) {
                        EmuObject.Function target = context.emulator().link(node, method, dynamic);
                        InsnList direct = target == null || target.captured().length > 0 ? null : directCall(node, method, dynamic, target, context.hierarchy());
                        if (direct != null) {
                            method.instructions.insert(dynamic, direct);
                            method.instructions.remove(dynamic);
                            found++;
                        }
                    }
                }
                if (found > 0) {
                    context.changed(method);
                    count += found;
                }
            }
            return count;
        }

        /** The same call without the detour, or null when the types cannot be made to fit. */
        private static InsnList directCall(ClassNode node, MethodNode method, InvokeDynamicInsnNode dynamic, EmuObject.Function target, Hierarchy hierarchy) {
            // The dynamic call may have borrowed access rights that a direct one does not have.
            if (isPrivate(target, hierarchy) && !target.owner().equals(node.name)) {
                return null;
            }
            InsnList code = new InsnList();
            boolean isInterface = hierarchy.isInterface(target.owner());
            List<Type> wanted = new ArrayList<>();
            Type returned;
            AbstractInsnNode call;
            switch (target.kind()) {
                case Opcodes.H_INVOKESTATIC, Opcodes.H_INVOKEVIRTUAL, Opcodes.H_INVOKEINTERFACE, Opcodes.H_INVOKESPECIAL -> {
                    boolean isStatic = target.kind() == Opcodes.H_INVOKESTATIC;
                    if (target.kind() == Opcodes.H_INVOKESPECIAL && !isPrivate(target, hierarchy)) {
                        return null;
                    }
                    if (!isStatic) {
                        wanted.add(Type.getObjectType(target.owner()));
                    }
                    wanted.addAll(List.of(Type.getArgumentTypes(target.desc())));
                    returned = Type.getReturnType(target.desc());
                    int opcode = isStatic ? Opcodes.INVOKESTATIC : target.kind() == Opcodes.H_INVOKESPECIAL ? Opcodes.INVOKESPECIAL
                            : isInterface ? Opcodes.INVOKEINTERFACE : Opcodes.INVOKEVIRTUAL;
                    call = new MethodInsnNode(opcode, target.owner(), target.name(), target.desc(), isInterface);
                }
                case Opcodes.H_GETSTATIC, Opcodes.H_GETFIELD, Opcodes.H_PUTSTATIC, Opcodes.H_PUTFIELD -> {
                    boolean isStatic = target.kind() == Opcodes.H_GETSTATIC || target.kind() == Opcodes.H_PUTSTATIC;
                    boolean isGet = target.kind() == Opcodes.H_GETSTATIC || target.kind() == Opcodes.H_GETFIELD;
                    if (!isStatic) {
                        wanted.add(Type.getObjectType(target.owner()));
                    }
                    if (!isGet) {
                        wanted.add(Type.getType(target.desc()));
                    }
                    returned = isGet ? Type.getType(target.desc()) : Type.VOID_TYPE;
                    int opcode = isStatic ? (isGet ? Opcodes.GETSTATIC : Opcodes.PUTSTATIC) : isGet ? Opcodes.GETFIELD : Opcodes.PUTFIELD;
                    call = new FieldInsnNode(opcode, target.owner(), target.name(), target.desc());
                }
                default -> {
                    return null;
                }
            }
            Type[] given = Type.getArgumentTypes(dynamic.desc);
            if (given.length != wanted.size() || !castArguments(method, code, given, wanted)) {
                return null;
            }
            code.add(call);
            Type expected = Type.getReturnType(dynamic.desc);
            if (expected.getSort() == Type.VOID) {
                if (returned.getSort() != Type.VOID) {
                    code.add(new InsnNode(returned.getSize() == 2 ? Opcodes.POP2 : Opcodes.POP));
                }
            } else if (!expected.equals(returned)) {
                if (expected.getSort() < Type.ARRAY || returned.getSort() < Type.ARRAY) {
                    return null;
                }
                if (!expected.getInternalName().equals(Hierarchy.OBJECT)) {
                    code.add(new TypeInsnNode(Opcodes.CHECKCAST, expected.getInternalName()));
                }
            }
            return code;
        }

        private static boolean isPrivate(EmuObject.Function target, Hierarchy hierarchy) {
            Hierarchy.Declaration declaration = target.desc().startsWith("(") ? hierarchy.findMethod(target.owner(), target.name(), target.desc())
                    : hierarchy.findField(target.owner(), target.name(), target.desc());
            MemberInfo member = declaration == null ? null : declaration.member();
            return member != null && (member.access() & Opcodes.ACC_PRIVATE) != 0;
        }

        /** Obfuscators pass everything as Object. The last argument can be cast in place; the others take a trip through variables. */
        private static boolean castArguments(MethodNode method, InsnList code, Type[] given, List<Type> wanted) {
            int deepest = given.length;
            for (int i = 0; i < given.length; i++) {
                if (given[i].equals(wanted.get(i))) {
                    continue;
                }
                if (given[i].getSort() < Type.ARRAY || wanted.get(i).getSort() < Type.ARRAY) {
                    return false;
                }
                deepest = Math.min(deepest, i);
            }
            if (deepest == given.length) {
                return true;
            }
            int slot = Math.max(method.maxLocals, 1);
            int[] slots = new int[given.length];
            for (int i = given.length - 1; i > deepest; i--) {
                slots[i] = slot;
                code.add(new VarInsnNode(given[i].getOpcode(Opcodes.ISTORE), slot));
                slot += given[i].getSize();
            }
            method.maxLocals = slot;
            for (int i = deepest; i < given.length; i++) {
                if (i > deepest) {
                    code.add(new VarInsnNode(given[i].getOpcode(Opcodes.ILOAD), slots[i]));
                }
                if (!given[i].equals(wanted.get(i))) {
                    code.add(new TypeInsnNode(Opcodes.CHECKCAST, wanted.get(i).getInternalName()));
                }
            }
            return true;
        }
    }
}

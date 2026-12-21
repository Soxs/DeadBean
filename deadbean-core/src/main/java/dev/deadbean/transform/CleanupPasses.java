package dev.deadbean.transform;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import dev.deadbean.bytecode.ClassNodes;
import dev.deadbean.util.Names;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.JSRInlinerAdapter;
import org.objectweb.asm.signature.SignatureReader;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.util.CheckSignatureAdapter;

/** Transformers that remove decoration put there to confuse tools and readers. */
final class CleanupPasses {
    private CleanupPasses() {
    }

    /** Whether a generic signature is well-formed. {@code kind} is a {@link CheckSignatureAdapter} mode. */
    static boolean isValidSignature(String signature, int kind) {
        try {
            SignatureReader reader = new SignatureReader(signature);
            if (kind == CheckSignatureAdapter.TYPE_SIGNATURE) {
                reader.acceptType(new CheckSignatureAdapter(kind, null));
            } else {
                reader.accept(new CheckSignatureAdapter(kind, null));
            }
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    static final class RemoveJunk implements Transformer {
        @Override
        public String id() {
            return "remove-junk";
        }

        @Override
        public String displayName() {
            return "Remove junk metadata";
        }

        @Override
        public String description() {
            return "Drops broken generic signatures, unusable variable names, repeated annotations and unknown attributes";
        }

        @Override
        public Category category() {
            return Category.CLEANUP;
        }

        @Override
        public int transform(ClassNode node, TransformContext context) {
            int count = 0;
            if (node.signature != null && !isValidSignature(node.signature, CheckSignatureAdapter.CLASS_SIGNATURE)) {
                node.signature = null;
                count++;
            }
            if (node.sourceDebug != null && !node.sourceDebug.startsWith("SMAP")) {
                node.sourceDebug = null;
                count++;
            }
            count += size(node.attrs);
            node.attrs = null;
            count += repeated(node.visibleAnnotations) + repeated(node.invisibleAnnotations);
            for (FieldNode field : node.fields) {
                if (field.signature != null && !isValidSignature(field.signature, CheckSignatureAdapter.TYPE_SIGNATURE)) {
                    field.signature = null;
                    count++;
                }
                count += size(field.attrs) + repeated(field.visibleAnnotations) + repeated(field.invisibleAnnotations);
                field.attrs = null;
            }
            for (MethodNode method : node.methods) {
                if (method.signature != null && !isValidSignature(method.signature, CheckSignatureAdapter.METHOD_SIGNATURE)) {
                    method.signature = null;
                    count++;
                }
                count += size(method.attrs) + repeated(method.visibleAnnotations) + repeated(method.invisibleAnnotations);
                method.attrs = null;
                if (method.localVariables != null) {
                    int before = method.localVariables.size();
                    method.localVariables.removeIf(variable -> !Names.isJavaIdentifier(variable.name) && !variable.name.equals("this")
                            || variable.signature != null && !isValidSignature(variable.signature, CheckSignatureAdapter.TYPE_SIGNATURE));
                    count += before - method.localVariables.size();
                }
                if (method.parameters != null && method.parameters.stream().anyMatch(p -> p.name != null && !Names.isJavaIdentifier(p.name))) {
                    method.parameters = null;
                    count++;
                }
            }
            return count;
        }

        private static int size(List<?> list) {
            return list == null ? 0 : list.size();
        }

        /** The same annotation twice is only legal inside a container, so extra copies are noise. */
        private static int repeated(List<AnnotationNode> annotations) {
            if (annotations == null) {
                return 0;
            }
            Set<String> seen = new HashSet<>();
            int before = annotations.size();
            annotations.removeIf(annotation -> !seen.add(annotation.desc) || Type.getType(annotation.desc).getSort() != Type.OBJECT);
            return before - annotations.size();
        }
    }

    static final class RevealHidden implements Transformer {
        @Override
        public String id() {
            return "reveal-hidden";
        }

        @Override
        public String displayName() {
            return "Reveal hidden members";
        }

        @Override
        public String description() {
            return "Clears the synthetic flag from ordinary code, which decompilers would otherwise leave out";
        }

        @Override
        public Category category() {
            return Category.CLEANUP;
        }

        @Override
        public int transform(ClassNode node, TransformContext context) {
            int count = 0;
            if ((node.access & Opcodes.ACC_SYNTHETIC) != 0 && isOrdinary(Names.simple(node.name)) && (node.access & Opcodes.ACC_MODULE) == 0) {
                node.access &= ~Opcodes.ACC_SYNTHETIC;
                count++;
            }
            for (FieldNode field : node.fields) {
                if ((field.access & Opcodes.ACC_SYNTHETIC) != 0 && isOrdinary(field.name)) {
                    field.access &= ~Opcodes.ACC_SYNTHETIC;
                    count++;
                }
            }
            for (MethodNode method : node.methods) {
                boolean hidden = (method.access & (Opcodes.ACC_SYNTHETIC | Opcodes.ACC_BRIDGE)) != 0;
                if (hidden && isOrdinary(method.name) && !isRealBridge(node, method) && !isAccessConstructor(method)) {
                    // The same bit means volatile on fields, so only clear it here.
                    method.access &= ~(Opcodes.ACC_SYNTHETIC | Opcodes.ACC_BRIDGE);
                    count++;
                }
            }
            return count;
        }

        /** Compilers put a dollar sign in every name they make up. */
        private static boolean isOrdinary(String name) {
            return name.indexOf('$') < 0 && !name.equals("package-info");
        }

        /** Before Java 11, compilers opened private constructors to nested classes with a marker parameter. */
        private static boolean isAccessConstructor(MethodNode method) {
            Type[] parameters = Type.getArgumentTypes(method.desc);
            return method.name.equals("<init>") && parameters.length > 0 && parameters[parameters.length - 1].getClassName().matches(".*\\$\\d+");
        }

        /** A real bridge has a more specific method of the same name next to it. */
        private static boolean isRealBridge(ClassNode node, MethodNode method) {
            if ((method.access & Opcodes.ACC_BRIDGE) == 0) {
                return false;
            }
            int parameters = Type.getArgumentTypes(method.desc).length;
            return node.methods.stream().anyMatch(other -> other != method && other.name.equals(method.name)
                    && Type.getArgumentTypes(other.desc).length == parameters);
        }
    }

    static final class InlineSubroutines implements Transformer {
        @Override
        public String id() {
            return "inline-subroutines";
        }

        @Override
        public String displayName() {
            return "Inline subroutines";
        }

        @Override
        public String description() {
            return "Replaces the outdated jsr and ret instructions, which many tools no longer understand";
        }

        @Override
        public Category category() {
            return Category.CLEANUP;
        }

        @Override
        public int transform(ClassNode node, TransformContext context) {
            int count = 0;
            for (int i = 0; i < node.methods.size(); i++) {
                MethodNode method = node.methods.get(i);
                if (!ClassNodes.hasSubroutines(method)) {
                    continue;
                }
                MethodNode inlined = new MethodNode(Opcodes.ASM9, method.access, method.name, method.desc, method.signature,
                        method.exceptions.toArray(String[]::new));
                method.accept(new JSRInlinerAdapter(inlined, method.access, method.name, method.desc, method.signature,
                        method.exceptions.toArray(String[]::new)));
                node.methods.set(i, inlined);
                context.changed(inlined);
                count++;
            }
            return count;
        }
    }
}

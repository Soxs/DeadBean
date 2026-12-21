package dev.deadbean.bytecode;

import java.util.List;

import dev.deadbean.workspace.Hierarchy;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.SimpleVerifier;

/**
 * Checks instruction types against the workspace's class hierarchy instead of loading classes.
 * Types that cannot be found get the benefit of the doubt.
 */
final class TypeVerifier extends SimpleVerifier {
    private static final Type OBJECT = Type.getObjectType(Hierarchy.OBJECT);

    private final Hierarchy hierarchy;
    private final String self;
    private final String selfSuper;
    private final List<String> selfInterfaces;
    private final boolean selfInterface;

    TypeVerifier(ClassNode owner, Hierarchy hierarchy) {
        super(Opcodes.ASM9, Type.getObjectType(owner.name),
                owner.superName == null ? null : Type.getObjectType(owner.superName),
                owner.interfaces.stream().map(Type::getObjectType).toList(), (owner.access & Opcodes.ACC_INTERFACE) != 0);
        this.hierarchy = hierarchy;
        this.self = owner.name;
        this.selfSuper = owner.superName;
        this.selfInterfaces = owner.interfaces;
        this.selfInterface = (owner.access & Opcodes.ACC_INTERFACE) != 0;
    }

    @Override
    protected boolean isInterface(Type type) {
        if (type.getSort() != Type.OBJECT) {
            return false;
        }
        return type.getInternalName().equals(self) ? selfInterface : hierarchy.isInterface(type.getInternalName());
    }

    @Override
    protected Type getSuperClass(Type type) {
        if (type.getSort() != Type.OBJECT) {
            return OBJECT;
        }
        String name = type.getInternalName();
        if (name.equals(Hierarchy.OBJECT)) {
            return null;
        }
        if (name.equals(self)) {
            return selfSuper == null ? null : Type.getObjectType(selfSuper);
        }
        return Type.getObjectType(hierarchy.superOf(name));
    }

    @Override
    protected boolean isAssignableFrom(Type target, Type value) {
        if (target == null || value == null || target.equals(value) || target.equals(OBJECT)) {
            return true;
        }
        if (value.equals(BasicValue.REFERENCE_VALUE.getType()) && !target.equals(OBJECT)) {
            // A merged value the hierarchy could not name; interfaces accept any object.
            return isInterface(target) || target.getSort() == Type.OBJECT && !hierarchy.isKnown(target.getInternalName());
        }
        if (value.getDescriptor().equals("Lnull;")) {
            return true;
        }
        if (target.getSort() == Type.ARRAY) {
            if (value.getSort() != Type.ARRAY) {
                return false;
            }
            Type to = Type.getType(target.getDescriptor().substring(1));
            Type from = Type.getType(value.getDescriptor().substring(1));
            boolean references = to.getSort() >= Type.ARRAY && from.getSort() >= Type.ARRAY;
            return references ? isAssignableFrom(to, from) : to.equals(from);
        }
        if (target.getSort() != Type.OBJECT) {
            return false;
        }
        String to = target.getInternalName();
        // The verifier treats interfaces like Object.
        if (isInterface(target)) {
            return true;
        }
        if (value.getSort() == Type.ARRAY) {
            return !hierarchy.isKnown(to);
        }
        String from = value.getInternalName();
        if (from.equals(self)) {
            return to.equals(selfSuper) || selfInterfaces.contains(to)
                    || selfSuper != null && hierarchy.isSubtype(selfSuper, to) || !hierarchy.isKnown(to)
                    || selfSuper != null && !hierarchy.isComplete(selfSuper);
        }
        return hierarchy.isSubtype(from, to) || !hierarchy.isKnown(to) && !to.equals(self) || !hierarchy.isComplete(from);
    }
}

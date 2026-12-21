package dev.deadbean.emulate;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import dev.deadbean.asm.Disassembler;
import dev.deadbean.util.Names;
import org.objectweb.asm.Type;

/**
 * The part of the Java platform emulated code may use for real.
 *
 * <p>Only classes that compute are on the list. Nothing here can touch files, the network, processes, threads,
 * class loading, reflection or native code, so running hostile bytecode in the emulator stays harmless.
 */
final class Platform {
    private static final Set<String> TRUSTED = Set.of(
            "java/lang/Object", "java/lang/String", "java/lang/StringBuilder", "java/lang/StringBuffer", "java/lang/AbstractStringBuilder",
            "java/lang/CharSequence", "java/lang/Comparable", "java/lang/Iterable", "java/lang/Number", "java/lang/Integer", "java/lang/Long",
            "java/lang/Short", "java/lang/Byte", "java/lang/Character", "java/lang/Boolean", "java/lang/Float", "java/lang/Double",
            "java/lang/Math", "java/lang/StrictMath", "java/lang/StackTraceElement", "java/lang/Runnable",
            "java/math/BigInteger", "java/math/BigDecimal", "java/math/MathContext", "java/math/RoundingMode",
            "java/util/ArrayList", "java/util/LinkedList", "java/util/HashMap", "java/util/LinkedHashMap", "java/util/TreeMap", "java/util/HashSet",
            "java/util/LinkedHashSet", "java/util/TreeSet", "java/util/Arrays", "java/util/Collections", "java/util/List", "java/util/Map",
            "java/util/Map$Entry", "java/util/Set", "java/util/SortedMap", "java/util/SortedSet", "java/util/NavigableMap", "java/util/Collection",
            "java/util/AbstractCollection", "java/util/AbstractList", "java/util/AbstractMap", "java/util/AbstractSet", "java/util/IdentityHashMap",
            "java/util/Iterator", "java/util/ListIterator", "java/util/Enumeration", "java/util/BitSet", "java/util/Random", "java/util/Base64",
            "java/util/Base64$Encoder", "java/util/Base64$Decoder", "java/util/StringTokenizer", "java/util/StringJoiner", "java/util/Objects",
            "java/util/Optional", "java/util/OptionalInt", "java/util/UUID", "java/util/Stack", "java/util/Vector", "java/util/Hashtable",
            "java/util/Dictionary", "java/util/PriorityQueue", "java/util/ArrayDeque", "java/util/Deque", "java/util/Queue", "java/util/Locale",
            "java/util/Comparator", "java/util/concurrent/ConcurrentHashMap", "java/util/concurrent/atomic/AtomicInteger",
            "java/util/concurrent/atomic/AtomicLong", "java/util/concurrent/atomic/AtomicReference", "java/util/concurrent/ThreadLocalRandom",
            "java/util/regex/Pattern", "java/util/regex/Matcher", "java/util/regex/MatchResult",
            "java/util/zip/CRC32", "java/util/zip/Adler32", "java/util/zip/Checksum", "java/util/zip/Inflater", "java/util/zip/Deflater",
            "java/util/zip/InflaterInputStream", "java/util/zip/GZIPInputStream",
            "java/nio/charset/Charset", "java/nio/charset/StandardCharsets", "java/nio/Buffer", "java/nio/ByteBuffer", "java/nio/CharBuffer",
            "java/nio/IntBuffer", "java/nio/LongBuffer", "java/nio/ShortBuffer", "java/nio/ByteOrder",
            "java/io/ByteArrayInputStream", "java/io/ByteArrayOutputStream", "java/io/DataInputStream", "java/io/DataOutputStream",
            "java/io/InputStream", "java/io/OutputStream", "java/io/FilterInputStream", "java/io/BufferedInputStream", "java/io/Closeable",
            "java/io/StringReader", "java/io/StringWriter", "java/io/Reader", "java/io/Writer", "java/io/BufferedReader", "java/io/InputStreamReader",
            "java/io/Serializable", "java/lang/AutoCloseable", "java/lang/Cloneable", "java/lang/Void",
            "java/security/MessageDigest", "java/security/MessageDigestSpi", "java/security/Key", "java/security/SecureRandom", "java/security/KeyFactory",
            "java/security/spec/KeySpec", "java/security/spec/AlgorithmParameterSpec", "java/security/spec/PKCS8EncodedKeySpec",
            "java/security/spec/X509EncodedKeySpec", "java/security/PublicKey", "java/security/PrivateKey",
            "javax/crypto/Cipher", "javax/crypto/Mac", "javax/crypto/SecretKey", "javax/crypto/SecretKeyFactory", "javax/crypto/spec/SecretKeySpec",
            "javax/crypto/spec/IvParameterSpec", "javax/crypto/spec/PBEKeySpec", "javax/crypto/spec/DESKeySpec", "javax/crypto/spec/DESedeKeySpec",
            "javax/crypto/spec/PBEParameterSpec", "javax/crypto/spec/GCMParameterSpec");

    private static final Set<String> TRUSTED_PACKAGES = Set.of("java/util/function", "java/util/stream");

    /** Members of trusted classes that reach outside, or would leak real threads and classes into the emulation. */
    private static final Set<String> FORBIDDEN = Set.of("java/lang/Object.wait", "java/lang/Object.notify", "java/lang/Object.notifyAll",
            "java/lang/Object.getClass", "java/lang/Object.finalize", "java/lang/Integer.getInteger", "java/lang/Long.getLong", "java/lang/Boolean.getBoolean",
            "java/nio/ByteBuffer.allocateDirect", "java/util/Collection.parallelStream", "java/util/Locale.setDefault");

    private static final Map<String, Class<?>> PRIMITIVES = Map.of("I", int.class, "J", long.class, "F", float.class, "D", double.class,
            "Z", boolean.class, "B", byte.class, "C", char.class, "S", short.class, "V", void.class);

    private static final Map<String, Class<?>> LOADED = new ConcurrentHashMap<>();

    private final Emulator emulator;
    private final Map<String, Method> methods = new HashMap<>();

    Platform(Emulator emulator) {
        this.emulator = emulator;
    }

    /** Whether code may use the class for real. Platform exceptions are always fine. */
    static boolean isTrusted(String internalName) {
        return TRUSTED.contains(internalName) || TRUSTED_PACKAGES.contains(Names.packageOf(internalName)) || isException(internalName);
    }

    private static boolean isException(String internalName) {
        if (!internalName.startsWith("java/") || !(internalName.endsWith("Exception") || internalName.endsWith("Error") || internalName.equals("java/lang/Throwable"))) {
            return false;
        }
        try {
            return Throwable.class.isAssignableFrom(load(internalName));
        } catch (EmulationException e) {
            return false;
        }
    }

    static Class<?> load(String internalName) {
        Class<?> known = LOADED.get(internalName);
        if (known != null) {
            return known;
        }
        try {
            // The platform loader cannot see DeadBean's own classes.
            Class<?> loaded = Class.forName(internalName.replace('/', '.'), false, ClassLoader.getPlatformClassLoader());
            LOADED.put(internalName, loaded);
            return loaded;
        } catch (ClassNotFoundException | LinkageError e) {
            throw new EmulationException("There is no platform class " + Names.dotted(internalName));
        }
    }

    /** The real class for a type, or null when it involves a class that only exists in the emulator. */
    static Class<?> realClass(String desc) {
        if (desc.length() == 1) {
            return PRIMITIVES.get(desc);
        }
        if (desc.charAt(0) == '[') {
            Class<?> element = realClass(desc.substring(1));
            return element == null ? null : element.arrayType();
        }
        String name = desc.substring(1, desc.length() - 1);
        return isTrusted(name) || name.equals("java/lang/Class") || name.equals("java/io/PrintStream") ? load(name) : null;
    }

    private static EmulationException refused(String owner, String name, String desc) {
        return new EmulationException("The code calls " + Disassembler.method(owner, name, desc) + ", which the emulator does not run");
    }

    Object construct(String owner, String desc, Object[] arguments) {
        if (!isTrusted(owner)) {
            throw refused(owner, "<init>", desc);
        }
        try {
            Class<?>[] types = parameterTypes(owner, "<init>", desc);
            Constructor<?> constructor = load(owner).getConstructor(types);
            return constructor.newInstance(toReal(arguments, types));
        } catch (InvocationTargetException e) {
            throw emulator.thrown(e.getCause());
        } catch (ReflectiveOperationException | IllegalArgumentException e) {
            throw refused(owner, "<init>", desc);
        }
    }

    Object call(String owner, String name, String desc, Object receiver, Object[] arguments) {
        boolean printing = owner.equals("java/io/PrintStream") && receiver == emulator.output();
        // The emulator is not made for several threads, so nothing may call back from a thread pool.
        boolean parallel = name.startsWith("parallel") || owner.equals("java/util/concurrent/ConcurrentHashMap") && desc.startsWith("(J");
        if (!printing && !isTrusted(owner) || parallel || FORBIDDEN.contains(owner + "." + name)) {
            throw refused(owner, name, desc);
        }
        try {
            Class<?>[] types = parameterTypes(owner, name, desc);
            Method method = methods.get(owner + '.' + name + desc);
            if (method == null) {
                method = find(load(owner), name, types);
                methods.put(owner + '.' + name + desc, method);
            }
            if (Modifier.isStatic(method.getModifiers()) != (receiver == null)) {
                throw refused(owner, name, desc);
            }
            Object target = receiver instanceof EmuObject ? toReal(receiver, method.getDeclaringClass()) : receiver;
            return fromReal(method.invoke(target, toReal(arguments, types)), Type.getReturnType(desc));
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof EmulationException stopped) {
                throw stopped;
            }
            if (e.getCause() instanceof EmulationException.Thrown inner) {
                throw inner;
            }
            if (e.getCause() instanceof OutOfMemoryError || e.getCause() instanceof StackOverflowError) {
                throw new EmulationException("The code ran out of memory in " + Disassembler.method(owner, name, desc));
            }
            throw emulator.thrown(e.getCause());
        } catch (ReflectiveOperationException | IllegalArgumentException e) {
            throw refused(owner, name, desc);
        }
    }

    /** Finds a public method through a public class or interface, because implementation classes are often hidden. */
    private static Method find(Class<?> owner, String name, Class<?>[] types) throws NoSuchMethodException {
        Method method = owner.getMethod(name, types);
        if (Modifier.isPublic(method.getDeclaringClass().getModifiers())) {
            return method;
        }
        for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
            for (Class<?> itf : type.getInterfaces()) {
                try {
                    return itf.getMethod(name, types);
                } catch (NoSuchMethodException e) {
                    // Keep looking.
                }
            }
        }
        return method;
    }

    Object staticField(String owner, String name, String desc) {
        if (owner.equals("java/lang/System") && (name.equals("out") || name.equals("err"))) {
            return emulator.output();
        }
        if (!isTrusted(owner)) {
            throw new EmulationException("The code reads " + Disassembler.field(owner, name, desc) + ", which the emulator does not provide");
        }
        try {
            Field field = load(owner).getField(name);
            return fromReal(field.get(null), Type.getType(desc));
        } catch (ReflectiveOperationException | NullPointerException e) {
            throw new EmulationException("The code reads " + Disassembler.field(owner, name, desc) + ", which the emulator does not provide");
        }
    }

    private Class<?>[] parameterTypes(String owner, String name, String desc) {
        Type[] arguments = Type.getArgumentTypes(desc);
        Class<?>[] types = new Class<?>[arguments.length];
        for (int i = 0; i < types.length; i++) {
            types[i] = realClass(arguments[i].getDescriptor());
            if (types[i] == null) {
                throw refused(owner, name, desc);
            }
        }
        return types;
    }

    private Object[] toReal(Object[] values, Class<?>[] types) {
        Object[] real = new Object[values.length];
        for (int i = 0; i < values.length; i++) {
            real[i] = toReal(values[i], types[i]);
        }
        return real;
    }

    private Object toReal(Object value, Class<?> type) {
        if (value instanceof Integer number && type.isPrimitive()) {
            return type == boolean.class ? (Object) (number != 0) : type == char.class ? (Object) (char) number.intValue()
                    : type == byte.class ? (Object) number.byteValue() : type == short.class ? (Object) number.shortValue() : number;
        }
        // Emulated lambdas and objects can be handed to the platform behind an interface.
        if (value instanceof EmuObject.Function || value instanceof EmuObject.Instance) {
            if (type.isInterface()) {
                return Proxy.newProxyInstance(Platform.class.getClassLoader(), new Class<?>[] {type}, (proxy, method, arguments) -> callback(value, method, arguments));
            }
        }
        return value;
    }

    private Object callback(Object target, Method method, Object[] arguments) throws Throwable {
        if (method.getDeclaringClass() == Object.class) {
            return switch (method.getName()) {
                case "hashCode" -> System.identityHashCode(target);
                case "equals" -> arguments[0] == target;
                default -> target.toString();
            };
        }
        Object[] values = new Object[arguments == null ? 0 : arguments.length];
        Class<?>[] types = method.getParameterTypes();
        for (int i = 0; i < values.length; i++) {
            values[i] = types[i].isPrimitive() ? fromReal(arguments[i], Type.getType(types[i])) : arguments[i];
        }
        if (method.isDefault() && target instanceof EmuObject.Function function && !function.method().equals(method.getName())) {
            return InvocationHandler.invokeDefault(toReal(target, method.getDeclaringClass()), method, arguments);
        }
        Object result = emulator.invokeVirtual(Type.getInternalName(method.getDeclaringClass()), method.getName(), Type.getMethodDescriptor(method), target, values);
        return toReal(result, method.getReturnType());
    }

    /** Primitives smaller than int are ints on the operand stack. */
    static Object fromReal(Object value, Type type) {
        return switch (type.getSort()) {
            case Type.BOOLEAN -> (Boolean) value ? 1 : 0;
            case Type.CHAR -> (int) (Character) value;
            case Type.BYTE, Type.SHORT, Type.INT -> ((Number) value).intValue();
            default -> value;
        };
    }

    static Object newArray(String elementDesc, int length) {
        Class<?> element = realClass(elementDesc);
        return element != null ? Array.newInstance(element, length) : new EmuObject.Array(elementDesc, new Object[length]);
    }
}

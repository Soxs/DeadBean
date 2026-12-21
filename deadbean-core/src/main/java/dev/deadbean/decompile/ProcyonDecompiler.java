package dev.deadbean.decompile;

import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import com.strobel.assembler.metadata.Buffer;
import com.strobel.assembler.metadata.FieldReference;
import com.strobel.assembler.metadata.ITypeLoader;
import com.strobel.assembler.metadata.MemberReference;
import com.strobel.assembler.metadata.MetadataSystem;
import com.strobel.assembler.metadata.MethodReference;
import com.strobel.assembler.metadata.TypeDefinition;
import com.strobel.assembler.metadata.TypeReference;
import com.strobel.decompiler.DecompilationOptions;
import com.strobel.decompiler.DecompilerSettings;
import com.strobel.decompiler.PlainTextOutput;

/** <a href="https://github.com/mstrobel/procyon">Procyon</a> by Mike Strobel. */
final class ProcyonDecompiler implements Decompiler {
    private static final Pattern FAILURE = Pattern.compile("This method could not be decompiled");

    @Override
    public String id() {
        return "procyon";
    }

    @Override
    public String displayName() {
        return "Procyon";
    }

    @Override
    public String description() {
        return "Strong with older Java code, generics and anonymous classes";
    }

    @Override
    public List<Option> options() {
        return List.of(
                new Option("synthetic", "Show members the compiler generated", "false"),
                new Option("explicit-casts", "Keep casts that are not needed", "false"),
                new Option("merge-variables", "Join variables that share a slot", "false"));
    }

    @Override
    public int failures(String text) {
        return (int) FAILURE.matcher(text).results().count();
    }

    @Override
    public Output decompile(Request request) {
        ITypeLoader loader = (name, buffer) -> load(request, name, buffer);
        DecompilerSettings settings = DecompilerSettings.javaDefaults();
        settings.setTypeLoader(loader);
        settings.setForceExplicitImports(true);
        settings.setUnicodeOutputEnabled(true);
        settings.setShowSyntheticMembers(Boolean.parseBoolean(request.options().getOrDefault("synthetic", "false")));
        settings.setRetainRedundantCasts(Boolean.parseBoolean(request.options().getOrDefault("explicit-casts", "false")));
        settings.setMergeVariables(Boolean.parseBoolean(request.options().getOrDefault("merge-variables", "false")));

        MetadataSystem metadata = new MetadataSystem(loader);
        TypeReference reference = metadata.lookupType(request.className());
        TypeDefinition type = reference == null ? null : reference.resolve();
        if (type == null) {
            throw new IllegalStateException("Procyon could not read " + request.className());
        }
        DecompilationOptions options = new DecompilationOptions();
        options.setSettings(settings);
        options.setFullDecompilation(true);
        Recorder recorder = new Recorder(new StringWriter(8192));
        recorder.setUnicodeOutputEnabled(true);
        settings.getLanguage().decompileType(type, recorder, options);

        String text = recorder.buffer.toString();
        // Procyon starts every file with a banner about itself.
        String java = text.replaceFirst("(?s)^\\s*//\\s*\\R// Decompiled by Procyon[^\\n]*\\R//\\s*\\R\\s*", "");
        int removed = text.length() - java.length();
        List<Symbol> symbols = new ArrayList<>(recorder.symbols.size());
        for (Symbol s : recorder.symbols) {
            if (s.start() >= removed) {
                symbols.add(new Symbol(s.start() - removed, s.end() - removed, s.kind(), s.declaration(), s.owner(), s.name(), s.desc()));
            }
        }
        if (java.indexOf('\r') >= 0) {
            return new Output(java.replace("\r\n", "\n"), List.of());
        }
        return new Output(java, symbols);
    }

    private static boolean load(Request request, String name, Buffer buffer) {
        request.work().check();
        byte[] bytes = request.classes().bytes(name);
        if (bytes == null) {
            return false;
        }
        buffer.reset(bytes.length);
        buffer.putByteArray(bytes, 0, bytes.length);
        buffer.position(0);
        return true;
    }

    /** Remembers where Procyon wrote each name. */
    private static final class Recorder extends PlainTextOutput {
        final StringWriter buffer;
        final List<Symbol> symbols = new ArrayList<>();

        Recorder(StringWriter buffer) {
            super(buffer);
            this.buffer = buffer;
        }

        @Override
        public void writeDefinition(String text, Object definition, boolean isLocal) {
            super.writeDefinition(text, definition, isLocal);
            record(text, definition, true);
        }

        @Override
        public void writeReference(String text, Object reference, boolean isLocal) {
            super.writeReference(text, reference, isLocal);
            record(text, reference, false);
        }

        private void record(String text, Object target, boolean declaration) {
            int end = buffer.getBuffer().length();
            int start = end - text.length();
            // Procyon also links the @ in front of an annotation, which is not a name.
            if (start < 0 || text.equals("@") || !buffer.getBuffer().substring(start, end).equals(text) || !(target instanceof MemberReference member)) {
                return;
            }
            try {
                if (member instanceof TypeReference type) {
                    int simpleName = start + text.lastIndexOf('.') + 1;
                    symbols.add(new Symbol(simpleName, end, Symbol.Kind.CLASS, declaration, type.getInternalName(), null, null));
                } else if (member.getDeclaringType() != null) {
                    Symbol.Kind kind = member instanceof MethodReference ? Symbol.Kind.METHOD : member instanceof FieldReference ? Symbol.Kind.FIELD : null;
                    if (kind != null) {
                        symbols.add(new Symbol(start, end, kind, declaration, member.getDeclaringType().getInternalName(),
                                member.getName(), member.getErasedSignature()));
                    }
                }
            } catch (RuntimeException e) {
                // A name without a link is still readable.
            }
        }
    }
}

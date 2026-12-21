package dev.deadbean.workspace;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;

/** Anything that is not a readable class. */
public final class FileEntry implements Entry {
    private final String path;
    private final Supplier<byte[]> content;
    private final Meta meta;

    public FileEntry(String path, byte[] content) {
        this(path, () -> content, Meta.DEFAULT);
    }

    /** @param content may load lazily, but must return equal content every time */
    public FileEntry(String path, Supplier<byte[]> content, Meta meta) {
        this.path = path;
        this.content = content;
        this.meta = meta;
    }

    @Override
    public String path() {
        return path;
    }

    @Override
    public byte[] bytes() {
        return content.get();
    }

    @Override
    public Meta meta() {
        return meta;
    }

    @Override
    public FileEntry withPath(String newPath) {
        return new FileEntry(newPath, content, meta);
    }

    /** The content as text when it is valid UTF-8 without control characters, otherwise null. */
    public String text() {
        return decode(bytes());
    }

    /** Decodes UTF-8 text, or returns null for binary data. */
    public static String decode(byte[] bytes) {
        int sample = Math.min(bytes.length, 8192);
        for (int i = 0; i < sample; i++) {
            byte b = bytes[i];
            if (b >= 0 && b < 0x20 && b != '\n' && b != '\r' && b != '\t' && b != '\f') {
                return null;
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    @Override
    public String toString() {
        return path;
    }
}

package dev.deadbean.archive;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.ref.SoftReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Reads zip-based archives the way the JVM's class loader does.
 *
 * <p>Protected jars often show analysis tools one thing and the JVM another: false sizes, entries flagged as
 * encrypted, class files disguised as folders, duplicate names. The rules here follow what the JVM acts on:
 * the central directory decides, the last duplicate wins, and a non-empty "folder" is a file. When the
 * directory itself is missing, the local headers are scanned instead.
 */
public final class ZipImage {
    /** Upper bound for one unpacked entry, so a zip bomb fails instead of exhausting memory. */
    private static final int MAX_ENTRY = 1 << 30;

    private static final int END = 0x06054b50;
    private static final int END64 = 0x06064b50;
    private static final int END64_LOCATOR = 0x07064b50;
    private static final int CENTRAL = 0x02014b50;
    private static final int LOCAL = 0x04034b50;

    /** One stored file. Content is unpacked on demand and may be released again under memory pressure. */
    public final class Item {
        private final String name;
        private final int method;
        private final int dosTime;
        private final long crc;
        private final int dataOffset;
        private final int packedSize;
        private volatile SoftReference<byte[]> cache = new SoftReference<>(null);

        private Item(String name, int method, int dosTime, long crc, int dataOffset, int packedSize) {
            this.name = name;
            this.method = method;
            this.dosTime = dosTime;
            this.crc = crc;
            this.dataOffset = dataOffset;
            this.packedSize = packedSize;
        }

        public String name() {
            return name;
        }

        public boolean stored() {
            return method == 0;
        }

        /** Modification date and time in the packed DOS format, date in the high half. */
        public int dosTime() {
            return dosTime;
        }

        public byte[] read() throws IOException {
            byte[] content = cache.get();
            if (content == null) {
                content = unpack();
                cache = new SoftReference<>(content);
            }
            return content;
        }

        /** Whether the content matches its recorded checksum. A mismatch does not stop the JVM from loading a class. */
        public boolean checksumMatches() throws IOException {
            CRC32 actual = new CRC32();
            actual.update(read());
            return actual.getValue() == crc;
        }

        private byte[] unpack() throws IOException {
            int available = Math.min(packedSize, data.length - dataOffset);
            if (method == 0) {
                byte[] copy = new byte[available];
                System.arraycopy(data, dataOffset, copy, 0, available);
                return copy;
            }
            if (method != 8) {
                throw new IOException(name + " uses unsupported compression method " + method);
            }
            return inflate(dataOffset, available);
        }
    }

    private final byte[] data;
    private final Map<String, Item> items = new LinkedHashMap<>();
    private final List<String> notes = new ArrayList<>();

    private ZipImage(byte[] data) {
        this.data = data;
    }

    /** Cheap check for a zip signature at the start, or a jmod header. */
    public static boolean looksLikeZip(byte[] data) {
        return data.length > 4 && (data[0] == 'P' && data[1] == 'K' && (data[2] == 3 || data[2] == 5 || data[2] == 7)
                || data[0] == 'J' && data[1] == 'M');
    }

    public static ZipImage read(byte[] data) throws IOException {
        ZipImage image = new ZipImage(data);
        if (!image.readCentralDirectory()) {
            image.scanLocalHeaders();
        }
        if (image.items.isEmpty() && image.findEnd() < 0) {
            throw new IOException("Not a zip archive, or too damaged to read");
        }
        return image;
    }

    /** Files in archive order. */
    public List<Item> items() {
        return new ArrayList<>(items.values());
    }

    /** Oddities worth telling the user about. */
    public List<String> notes() {
        return notes;
    }

    private boolean readCentralDirectory() {
        int end = findEnd();
        if (end < 0) {
            notes.add("The central directory is missing; entries were recovered by scanning");
            return false;
        }
        long count = u2(end + 10);
        long size = u4(end + 12);
        long offset = u4(end + 16);
        int directoryEnd = end;
        if ((count == 0xFFFF || size == 0xFFFFFFFFL || offset == 0xFFFFFFFFL) && end >= 20 && i4(end - 20) == END64_LOCATOR) {
            int end64 = locateEnd64(end);
            if (end64 >= 0) {
                count = i8(end64 + 32);
                size = i8(end64 + 40);
                offset = i8(end64 + 48);
                directoryEnd = end64;
            }
        }
        // Bytes in front of the archive shift every offset by the same amount.
        long start = directoryEnd - size;
        if (start < 0 || start + 4 > data.length || count > 0 && i4((int) start) != CENTRAL) {
            start = offset;
            if (start < 0 || start + 4 > data.length || count > 0 && i4((int) start) != CENTRAL) {
                notes.add("The central directory could not be found where the archive says it is; entries were recovered by scanning");
                return false;
            }
        }
        long shift = start - offset;
        if (shift > 0) {
            notes.add(shift + " bytes of other data come before the archive");
        }
        int duplicates = 0;
        int encrypted = 0;
        int disguised = 0;
        int pos = (int) start;
        while (pos + 46 <= data.length && i4(pos) == CENTRAL) {
            int flags = u2(pos + 8);
            int method = u2(pos + 10);
            int time = i4(pos + 12);
            long crc = u4(pos + 16);
            long packed = u4(pos + 20);
            long unpacked = u4(pos + 24);
            int nameLength = u2(pos + 28);
            int extraLength = u2(pos + 30);
            int commentLength = u2(pos + 32);
            long local = u4(pos + 42);
            if (pos + 46 + nameLength > data.length) {
                break;
            }
            String name = new String(data, pos + 46, nameLength, StandardCharsets.UTF_8);
            if (packed == 0xFFFFFFFFL || local == 0xFFFFFFFFL || unpacked == 0xFFFFFFFFL) {
                int extra = pos + 46 + nameLength;
                int extraEnd = Math.min(data.length, extra + extraLength);
                while (extra + 4 <= extraEnd) {
                    int id = u2(extra);
                    int length = u2(extra + 2);
                    if (id == 1) {
                        int field = extra + 4;
                        if (unpacked == 0xFFFFFFFFL) {
                            field += 8;
                        }
                        if (packed == 0xFFFFFFFFL && field + 8 <= extraEnd) {
                            packed = i8(field);
                            field += 8;
                        }
                        if (local == 0xFFFFFFFFL && field + 8 <= extraEnd) {
                            local = i8(field);
                        }
                    }
                    extra += 4 + length;
                }
            }
            pos += 46 + nameLength + extraLength + commentLength;

            long header = local + shift;
            if (header < 0 || header + 30 > data.length) {
                notes.add("Skipped " + name + ": its position is outside the file");
                continue;
            }
            int dataOffset = (int) header + 30 + u2((int) header + 26) + u2((int) header + 28);
            if (dataOffset > data.length) {
                notes.add("Skipped " + name + ": its data is outside the file");
                continue;
            }
            if (name.endsWith("/")) {
                if (packed == 0 || method == 8 && packed <= 2) {
                    continue;
                }
                name = name.substring(0, name.length() - 1);
                disguised++;
            }
            if ((flags & 1) != 0) {
                encrypted++;
            }
            int packedSize = (int) Math.min(Math.max(0, packed), data.length - dataOffset);
            if (items.remove(name) != null) {
                duplicates++;
            }
            items.put(name, new Item(name, method, time, crc, dataOffset, packedSize));
        }
        if (duplicates > 0) {
            notes.add(duplicates + " duplicate entries; the last copy of each is used, as the JVM does");
        }
        if (encrypted > 0) {
            notes.add(encrypted + " entries are flagged as encrypted");
        }
        if (disguised > 0) {
            notes.add(disguised + " files are disguised as folders");
        }
        return true;
    }

    private int findEnd() {
        int fallback = -1;
        for (int pos = data.length - 22; pos >= 0; pos--) {
            if (data[pos] != 'P' || i4(pos) != END) {
                continue;
            }
            if (pos + 22 + u2(pos + 20) == data.length) {
                return pos;
            }
            if (fallback < 0) {
                fallback = pos;
            }
            // Anything this far back is not a comment, so accept what was found.
            if (data.length - pos > 0x10000 + 22) {
                break;
            }
        }
        return fallback;
    }

    private int locateEnd64(int end) {
        long pos = i8(end - 12);
        if (pos >= 0 && pos + 56 <= data.length && i4((int) pos) == END64) {
            return (int) pos;
        }
        for (int i = end - 76; i >= 0 && i > end - 4096; i--) {
            if (i4(i) == END64) {
                return i;
            }
        }
        return -1;
    }

    private void scanLocalHeaders() {
        int pos = 0;
        while (pos + 30 <= data.length) {
            if (data[pos] != 'P' || i4(pos) != LOCAL) {
                pos++;
                continue;
            }
            int method = u2(pos + 8);
            int time = i4(pos + 10);
            long crc = u4(pos + 14);
            long packed = u4(pos + 18);
            int nameLength = u2(pos + 26);
            int dataOffset = pos + 30 + nameLength + u2(pos + 28);
            if (dataOffset > data.length || nameLength == 0) {
                pos += 4;
                continue;
            }
            String name = new String(data, pos + 30, nameLength, StandardCharsets.UTF_8);
            if (packed == 0 || packed == 0xFFFFFFFFL || dataOffset + packed > data.length) {
                packed = method == 8 ? deflatedLength(dataOffset) : nextSignature(dataOffset) - dataOffset;
            }
            if (!name.endsWith("/")) {
                items.remove(name);
                items.put(name, new Item(name, method, time, crc, dataOffset, (int) packed));
            }
            pos = dataOffset + (int) packed;
        }
    }

    private int nextSignature(int from) {
        for (int pos = from; pos + 4 <= data.length; pos++) {
            if (data[pos] == 'P' && data[pos + 1] == 'K') {
                int signature = i4(pos);
                if (signature == LOCAL || signature == CENTRAL || signature == END || signature == 0x08074b50) {
                    return pos;
                }
            }
        }
        return data.length;
    }

    private long deflatedLength(int from) {
        Inflater inflater = new Inflater(true);
        try {
            inflater.setInput(data, from, data.length - from);
            byte[] sink = new byte[16384];
            long produced = 0;
            while (!inflater.finished()) {
                int count = inflater.inflate(sink);
                produced += count;
                if (count == 0 || produced > MAX_ENTRY) {
                    break;
                }
            }
            return inflater.getBytesRead();
        } catch (DataFormatException e) {
            return 0;
        } finally {
            inflater.end();
        }
    }

    private byte[] inflate(int offset, int length) throws IOException {
        Inflater inflater = new Inflater(true);
        try {
            // Some packers record a size that is too small, so let the stream itself say where it ends.
            inflater.setInput(data, offset, length);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.clamp(length * 3L, 64, 1 << 24));
            byte[] buffer = new byte[16384];
            boolean extended = false;
            while (!inflater.finished()) {
                int count = inflater.inflate(buffer);
                if (count > 0) {
                    out.write(buffer, 0, count);
                    if (out.size() > MAX_ENTRY) {
                        throw new IOException("Entry unpacks to more than 1 GB; refusing to read it");
                    }
                } else if (inflater.needsInput() && !extended && offset + length < data.length) {
                    extended = true;
                    inflater.setInput(data, offset + length, data.length - offset - length);
                } else {
                    break;
                }
            }
            return out.toByteArray();
        } catch (DataFormatException e) {
            throw new IOException("Entry is damaged: " + e.getMessage(), e);
        } finally {
            inflater.end();
        }
    }

    private int u2(int pos) {
        return pos + 2 <= data.length ? data[pos] & 0xFF | (data[pos + 1] & 0xFF) << 8 : 0;
    }

    private int i4(int pos) {
        return u2(pos) | u2(pos + 2) << 16;
    }

    private long u4(int pos) {
        return i4(pos) & 0xFFFFFFFFL;
    }

    private long i8(int pos) {
        return u4(pos) | u4(pos + 4) << 32;
    }
}

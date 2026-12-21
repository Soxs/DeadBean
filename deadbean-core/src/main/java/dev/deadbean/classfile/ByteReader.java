package dev.deadbean.classfile;

/** Bounds-checked big-endian reader over a byte array. */
final class ByteReader {
    final byte[] data;
    int pos;

    ByteReader(byte[] data, int pos) {
        this.data = data;
        this.pos = pos;
    }

    private void need(int count) {
        if (count < 0 || pos < 0 || pos > data.length - count) {
            throw new ClassFileException("Unexpected end of class file at offset 0x" + Integer.toHexString(pos));
        }
    }

    int u1() {
        need(1);
        return data[pos++] & 0xFF;
    }

    int u2() {
        need(2);
        int value = (data[pos] & 0xFF) << 8 | data[pos + 1] & 0xFF;
        pos += 2;
        return value;
    }

    int i4() {
        need(4);
        int value = (data[pos] & 0xFF) << 24 | (data[pos + 1] & 0xFF) << 16 | (data[pos + 2] & 0xFF) << 8 | data[pos + 3] & 0xFF;
        pos += 4;
        return value;
    }

    long i8() {
        return (long) i4() << 32 | i4() & 0xFFFFFFFFL;
    }

    void skip(int count) {
        need(count);
        pos += count;
    }

    int remaining() {
        return data.length - pos;
    }
}

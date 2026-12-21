package dev.deadbean.archive;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import dev.deadbean.classfile.ClassFileException;
import dev.deadbean.classfile.ClassSanitizer;
import dev.deadbean.classfile.RawClass;
import dev.deadbean.samples.Shop;
import dev.deadbean.support.TestClasses;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Entry;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Attribute;
import org.objectweb.asm.ByteVector;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

/** Files made to confuse tools must be read the way the JVM reads them. */
class HostileFilesTest {
    private static byte[] zip(String... namesAndTexts) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (int i = 0; i < namesAndTexts.length; i += 2) {
                zip.putNextEntry(new ZipEntry(namesAndTexts[i]));
                zip.write(namesAndTexts[i + 1].getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private static String text(ZipImage image, String name) throws IOException {
        for (ZipImage.Item item : image.items()) {
            if (item.name().equals(name)) {
                return new String(item.read(), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError(name + " not in " + image.items().stream().map(ZipImage.Item::name).toList());
    }

    /** Offset of the n-th central directory record. */
    private static int central(byte[] zip, int index) {
        int found = -1;
        for (int i = 0; i < zip.length - 4; i++) {
            if (zip[i] == 'P' && zip[i + 1] == 'K' && zip[i + 2] == 1 && zip[i + 3] == 2 && ++found == index) {
                return i;
            }
        }
        throw new AssertionError("no record " + index);
    }

    @Test
    void dataInFrontOfTheArchiveIsSkipped() throws IOException {
        byte[] zip = zip("a.txt", "hello", "b.txt", "world");
        byte[] launcher = new byte[zip.length + 777];
        new Random(1).nextBytes(launcher);
        System.arraycopy(zip, 0, launcher, 777, zip.length);
        ZipImage image = ZipImage.read(launcher);
        assertEquals("world", text(image, "b.txt"));
        assertTrue(image.notes().get(0).startsWith("777 bytes"), image.notes().toString());
    }

    @Test
    void lastDuplicateWinsAndFlagsAreIgnored() throws IOException {
        // Same-length names, so the second can be renamed to the first.
        byte[] zip = zip("a.txt", "decoy", "z.txt", "real!");
        int second = central(zip, 1);
        zip[second + 46] = 'a';
        zip[central(zip, 0) + 8] |= 1;
        ZipImage image = ZipImage.read(zip);
        assertEquals(1, image.items().size());
        assertEquals("real!", text(image, "a.txt"));
        String notes = String.join(" ", image.notes());
        assertTrue(notes.contains("duplicate") && notes.contains("encrypted"), notes);
    }

    @Test
    void filesDisguisedAsFoldersAreFiles() throws IOException {
        byte[] zip = zip("A.classX", "code");
        zip[central(zip, 0) + 46 + 7] = '/';
        ZipImage image = ZipImage.read(zip);
        assertEquals("code", text(image, "A.class"));
    }

    @Test
    void wrongSizesDoNotCutFilesOff() throws IOException {
        String content = "x".repeat(50) + "the end" + new Random(3).ints(400).boxed().map(String::valueOf).collect(Collectors.joining());
        byte[] zip = zip("a.txt", content);
        ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN).putInt(central(zip, 0) + 20, 10);
        assertEquals(content, text(ZipImage.read(zip), "a.txt"));
    }

    @Test
    void archivesWithoutDirectoryAreRecovered() throws IOException {
        byte[] zip = zip("a.txt", "first", "dir/b.txt", "second");
        byte[] cut = Arrays.copyOf(zip, central(zip, 0));
        ZipImage image = ZipImage.read(cut);
        assertEquals("first", text(image, "a.txt"));
        assertEquals("second", text(image, "dir/b.txt"));
    }

    @Test
    void randomDamageNeverCrashes() throws IOException {
        byte[] zip = zip("a.txt", "some text", "b/C.class", "more", "d", "x".repeat(5000));
        Random random = new Random(11);
        for (int round = 0; round < 3000; round++) {
            byte[] damaged = zip.clone();
            for (int i = 0; i <= random.nextInt(6); i++) {
                damaged[random.nextInt(damaged.length)] = (byte) random.nextInt();
            }
            try {
                for (ZipImage.Item item : ZipImage.read(damaged).items()) {
                    item.read();
                }
            } catch (IOException expected) {
                // Reported as unreadable, which is fine.
            }
        }
    }

    // ---- classes

    /** Adds an attribute with arbitrary content to a class, a field and a method. */
    private static byte[] withAttribute(byte[] bytes, String name, byte[] content) {
        final class Raw extends Attribute {
            Raw() {
                super(name);
            }

            @Override
            protected ByteVector write(ClassWriter writer, byte[] code, int length, int stack, int locals) {
                return new ByteVector().putByteArray(content, 0, content.length);
            }
        }
        ClassWriter writer = new ClassWriter(0);
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public void visitEnd() {
                visitAttribute(new Raw());
                super.visitEnd();
            }
        }, 0);
        return writer.toByteArray();
    }

    @Test
    void malformedAttributesAreLeftOut() {
        byte[] original = TestClasses.entry(Shop.class).bytes();
        for (Object[] trick : new Object[][] {
                {"RuntimeVisibleAnnotations", new byte[] {0, 9, 1, 2}}, {"RuntimeInvisibleAnnotations", new byte[0]},
                {"Signature", new byte[] {(byte) 0xFF, (byte) 0xFF}}, {"SourceFile", new byte[] {0}}, {"InnerClasses", new byte[] {0, 50, 1}},
                {"EnclosingMethod", new byte[] {0, 1, 0, 1}}, {"RuntimeVisibleTypeAnnotations", new byte[] {0, 1, (byte) 0x99}}}) {
            byte[] broken = withAttribute(original, (String) trick[0], (byte[]) trick[1]);
            ClassSanitizer.Result result = ClassSanitizer.sanitize(broken);
            assertTrue(result.readable(), trick[0] + " " + result.repairs());
            ClassEntry entry = ClassEntry.of("Shop.class", broken, Entry.Meta.DEFAULT);
            assertEquals("dev/deadbean/samples/Shop", entry.node().name);
            assertArrayEquals(broken, entry.bytes(), "The original bytes are kept");
        }
        assertFalse(ClassSanitizer.sanitize(original).repaired());
    }

    @Test
    void trailingDataAndNewVersionsAreAccepted() {
        byte[] original = TestClasses.entry(Shop.class).bytes();
        byte[] longer = Arrays.copyOf(original, original.length + 100);
        assertTrue(ClassSanitizer.sanitize(longer).readable());
        assertEquals(100, RawClass.parse(longer).trailingBytes());
        byte[] future = original.clone();
        future[7] = 120;
        assertEquals(120, ClassEntry.of(future).info().major());
        assertEquals("dev/deadbean/samples/Shop", ClassEntry.of(future).node().name);
    }

    @Test
    void damagedClassesNeverCrashTheParser() {
        byte[] original = TestClasses.entry(Shop.class).bytes();
        Random random = new Random(5);
        for (int round = 0; round < 3000; round++) {
            byte[] damaged = original.clone();
            for (int i = 0; i <= random.nextInt(4); i++) {
                damaged[4 + random.nextInt(damaged.length - 4)] = (byte) random.nextInt();
            }
            try {
                ClassEntry entry = ClassEntry.of(damaged);
                entry.repairs();
                entry.raw().layout();
            } catch (ClassFileException expected) {
                // Too broken to be a class at all.
            }
        }
        assertThrows(ClassFileException.class, () -> RawClass.parse("not a class file".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void layoutCoversTheWholeFile() {
        RawClass raw = TestClasses.entry(Shop.class).raw();
        List<RawClass.Region> regions = raw.layout().children();
        int position = 0;
        for (RawClass.Region region : regions) {
            assertEquals(position, region.offset(), region.label());
            position += region.length();
        }
        assertEquals(raw.bytes().length, position);
    }
}

package dev.deadbean.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MappingFormatsTest {
    private final MappingFormats formats = new MappingFormats();

    private static Mappings sample() {
        return new Mappings().mapClass("a/b", "com/example/Login").mapClass("a/b$c", "com/example/Login$Form").mapClass("d", "com/example/User")
                .mapField("a/b", "x", "Ld;", "user").mapField("a/b$c", "y", "[I", "codes")
                .mapMethod("a/b", "m", "(Ld;[La/b$c;I)La/b;", "check").mapMethod("d", "n", "()V", "reset");
    }

    @ParameterizedTest
    @ValueSource(strings = {"simple", "tiny1", "tiny2", "enigma", "proguard", "srg", "tsrg"})
    void everyFormatSurvivesARoundTrip(String id) {
        Mappings sample = sample();
        String text = formats.byId(id).write(sample);
        assertEquals(id, formats.detect(text).id(), "Should be recognized:\n" + text);
        Mappings back = formats.byId(id).read(text);
        assertEquals(sample.classes(), back.classes(), text);
        assertEquals(sample.methods(), back.methods(), text);
        // Some formats leave out field types, so compare what lookups return.
        assertEquals("user", back.field("a/b", "x", "Ld;"), text);
        assertEquals("codes", back.field("a/b$c", "y", "[I"), text);
    }

    @Test
    void realProGuardOutputIsUnderstood() {
        Mappings mappings = formats.byId("proguard").read("""
                # compiler: R8
                com.example.Main -> a.a:
                # {"id":"sourceFile","fileName":"Main.java"}
                    java.util.List items -> a
                    com.example.User[] users -> b
                    1:1:void <init>():10:10 -> <init>
                    2:5:com.example.User find(java.lang.String,int):12:15 -> a
                    6:6:void com.example.Util.log():3:3 -> a
                com.example.User -> a.b:
                """);
        assertEquals("com/example/Main", mappings.mapClass("a/a"));
        assertEquals("users", mappings.field("a/a", "b", "[La/b;"));
        assertEquals("find", mappings.method("a/a", "a", "(Ljava/lang/String;I)La/b;"));
        assertEquals(1, mappings.methods().size());
    }

    @Test
    void mappingsCanBeReversedAndChained() {
        Mappings sample = sample();
        assertEquals(sample.methods(), sample.reversed().reversed().methods());
        Mappings next = new Mappings().mapClass("com/example/Login", "app/SignIn").mapMethod("com/example/Login", "check",
                "(Lcom/example/User;[Lcom/example/Login$Form;I)Lcom/example/Login;", "verify").mapField("com/example/User", "z", "I", "age");
        Mappings both = sample.then(next);
        assertEquals("app/SignIn", both.mapClass("a/b"));
        assertEquals("verify", both.method("a/b", "m", "(Ld;[La/b$c;I)La/b;"));
        assertEquals("age", both.field("d", "z", "I"));
        assertEquals("com/example/User", both.mapClass("d"));
    }

    @Test
    void mistakesNameTheLine() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> formats.byId("simple").read("class a b\nnonsense here\n"));
        assertTrue(e.getMessage().startsWith("Line 2 makes no sense"), e.getMessage());
    }
}

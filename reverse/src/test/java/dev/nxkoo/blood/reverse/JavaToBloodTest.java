package dev.nxkoo.blood.reverse;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class JavaToBloodTest {
    @TempDir Path temp;
    static final String CLASS = "qa.reversefixture.ScalarKernel";

    static Path copyOracle(Path directory) throws IOException {
        Path source = Files.createDirectories(directory).resolve("ScalarKernel.java");
        try (var input = JavaToBloodTest.class.getResourceAsStream("/reverse/ScalarKernel.java")) {
            assertNotNull(input, "The real Java oracle resource is required");
            Files.copy(input, source);
        }
        return source;
    }

    @Test
    void exportIsDeterministicAcrossPathsAndDoesNotExposePrivateHelpers() throws Exception {
        Path first = copyOracle(temp.resolve("one"));
        Path second = copyOracle(temp.resolve("path with spaces"));
        var compiled = JavaToBlood.compile(first, CLASS);
        String text = compiled.source();
        assertFalse(text.isBlank());
        assertEquals(text, JavaToBlood.translate(second, CLASS));
        assertEquals(text, JavaToBlood.translate(first, CLASS));
        assertFalse(text.contains(first.toString()));
        assertTrue(text.contains("@export(\"j2b_mixInt\")"));
        assertFalse(text.contains("@export(\"j2b_step\")"));
        Map<String, String> symbols = compiled.methods().stream().collect(
            Collectors.toMap(JavaToBlood.Method::name, JavaToBlood.Method::symbol));
        assertEquals(16, symbols.size());
        assertEquals("j2b_mixInt", symbols.get("mixInt"));
        assertEquals("j2b_flags", symbols.get("flags"));
        assertFalse(symbols.containsKey("step"));
    }

    @Test
    void javacErrorsDoNotEmitPlausibleBlood() throws IOException {
        Path source = Files.writeString(temp.resolve("Bad.java"),
            "public class Bad { public static int broken(int n) { return missing + n; } }", StandardCharsets.UTF_8);
        String message = assertThrows(IllegalArgumentException.class,
            () -> JavaToBlood.translate(source, "Bad")).getMessage();
        assertNotNull(message);
        assertTrue(message.contains("missing"), message);
    }

    @Test
    void requestedQualifiedClassMustExist() throws IOException {
        var source = copyOracle(temp);
        assertThrows(IllegalArgumentException.class,
            () -> JavaToBlood.translate(source, "qa.reversefixture.NotThisClass"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unsupported")
    void wellTypedJavaOutsideTheContractFailsClosed(String caseName, String sourceText) throws IOException {
        Path source = Files.writeString(temp.resolve("Bad.java"), sourceText, StandardCharsets.UTF_8);
        var error = assertThrows(IllegalArgumentException.class,
            () -> JavaToBlood.translate(source, "Bad"), caseName);
        assertNotNull(error.getMessage(), caseName);
        assertFalse(error.getMessage().isBlank(), caseName);
    }

    static Stream<Arguments> unsupported() {
        return Stream.of(
            Arguments.of("Java object allocation",
                "public class Bad { public static int run(int x) { return new Object().hashCode(); } }"),
            Arguments.of("array semantics",
                "public class Bad { public static int run(int[] x) { return x[0]; } }"),
            Arguments.of("floating point",
                "public class Bad { public static float run(float x) { return x / 7.0f; } }"),
            Arguments.of("global state",
                "public class Bad { private static int n = 1; public static int run(int x) { return x + n; } }"),
            Arguments.of("external execution",
                "public class Bad { public static int run(int x) { return Math.abs(x); } }"),
            Arguments.of("expression side effect",
                "public class Bad { public static int run(int x) { return x++ + x; } }"),
            Arguments.of("unchecked dynamic divisor",
                "public class Bad { public static int run(int x, int y) { return x / y; } }"),
            Arguments.of("literal divide by zero",
                "public class Bad { public static int run(int x) { return x / 0; } }"),
            Arguments.of("overload resolution",
                "public class Bad { public static int run(int x) { return x; } public static long run(long x) { return x; } }"),
            Arguments.of("recursion",
                "public class Bad { public static int run(int x) { return x == 0 ? 0 : run(x - 1); } }"),
            Arguments.of("checked exceptions",
                "public class Bad { public static int run(int x) throws Exception { throw new Exception(); } }"),
            Arguments.of("instance entry",
                "public class Bad { public int run(int x) { return x + 1; } }")
        );
    }
}

package dev.nxkoo.blood.reverse;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class BranchlessProfileTest {
    private static final JavaToBlood.Profile BRANCHLESS = JavaToBlood.Profile.SCALAR_BRANCHLESS_V1;

    private static final String CHOICE = """
        public final class Choice {
            public static long calculate(int flags, long value, int target, int distance) {
                int narrowed = target;
                if ((flags & 1) == 0) narrowed += value;
                else if ((flags & 3) == 1) narrowed <<= distance;
                else narrowed = (int)(value ^ target);
                long result = value;
                if (flags >= -4 && distance != 2) result ^= narrowed;
                else if (flags >= -8) result += target;
                else result >>>= distance;
                return result ^ narrowed;
            }
        }
        """;

    private static final String GUARDED = """
        public final class Guarded {
            private static long helper(int n, long value) {
                while (n < 0) value ^= 7;
                return value + n;
            }
            public static long guard(int tag, long value) {
                if (tag == -5) value += 7; else value = helper(tag,value);
                return value;
            }
            public static long division(int flags, long value) {
                if (flags > 0) value += 3; else value /= -1;
                return value;
            }
            public static long divisionInRhs(int flags, long value) {
                if (flags > 0) value += 3; else value = value / 7;
                return value;
            }
            public static long threeArmsWithCall(int flags, long value) {
                if (flags == -5) value += 7;
                else if (flags == -6) value ^= 11;
                else value = helper(flags,value);
                return value;
            }
            public static long threeArmsWithDivision(int flags, long value) {
                if (flags == -5) value += 7;
                else if (flags == -6) value ^= 11;
                else value /= -1;
                return value;
            }
            public static long noElse(int flags, long value) {
                if (flags > 0) value += 1;
                return value;
            }
            public static long different(int flags, long value, long b) {
                if (flags > 0) value += 1; else b += 1;
                return value ^ b;
            }
            public static long compoundStatement(int flags, long value) {
                if (flags > 0) { value += 1; value *= 2; } else value += 3;
                return value;
            }
            public static long conditionWithCall(int flags, long value) {
                if (helper(flags,value) == 0) value += 1; else value -= 1;
                return value;
            }
        }
        """;

    @TempDir Path temp;

    @Test
    void conversionIsOptInDeterministicAndKeepsAbi() throws Exception {
        Path source = Files.writeString(temp.resolve("Choice.java"), CHOICE);
        var ordinary = JavaToBlood.compile(source, "Choice");
        var optimized = JavaToBlood.compile(source, "Choice", BRANCHLESS);

        assertEquals(ordinary, JavaToBlood.compile(source, "Choice", JavaToBlood.Profile.SCALAR_V1));
        assertEquals(ordinary.methods(), optimized.methods());
        assertEquals(optimized, JavaToBlood.compile(source, "Choice", BRANCHLESS));
        assertFalse(ordinary.source().contains("b4j_blend_"));
        assertTrue(optimized.source().contains("b4j_blend_"));
        assertTrue(optimized.source().contains("scalar-branchless-v1"));
        assertNotEquals(body(ordinary.source()), body(optimized.source()));

        Path output = temp.resolve("selected.blood");
        var log = new ByteArrayOutputStream();
        try (var stream = new PrintStream(log)) {
            int code = ReverseCli.execute(new String[]{"export", "--source", source.toString(),
                    "--class", "Choice", "--profile", "scalar-branchless-v1", "--output", output.toString()},
                    stream, stream);
            assertEquals(0, code, log::toString);
        }
        assertEquals(optimized.source(), Files.readString(output));
    }

    @Test
    void nonTotalOrDifferentTargetShapesRemainByteIdenticalAfterProfileHeader() throws Exception {
        Path source = Files.writeString(temp.resolve("Guarded.java"), GUARDED);
        String original = JavaToBlood.translate(source, "Guarded");
        String selected = JavaToBlood.translate(source, "Guarded", BRANCHLESS);
        assertFalse(selected.contains("b4j_blend_"));
        assertEquals(body(original), body(selected));
    }

    @Test
    void byteProfileDoesNotEnableBranchlessAndBranchlessDoesNotAdmitArrayParameters() throws Exception {
        Path src = Files.writeString(temp.resolve("ArrayChoice.java"), """
            public final class ArrayChoice {
                public static int run(byte[] data, int seed) {
                    int value=seed;
                    for(int i=0; i<data.length; i++) {
                        int n=data[i];
                        if ((n&1)==0) value+=n; else value^=n;
                    }
                    return value;
                }
            }
            """);
        assertThrows(IllegalArgumentException.class, () -> JavaToBlood.compile(src, "ArrayChoice", BRANCHLESS));
        String bytes = JavaToBlood.translate(src,"ArrayChoice",JavaToBlood.Profile.READ_ONLY_BYTES_V1);
        assertFalse(bytes.contains("b4j_blend_"));
    }

    @Test
    @Tag("native")
    @Timeout(value = 5, unit = TimeUnit.MINUTES)
    void branchlessMasksAndJavaNarrowingMatchJavacAtBoundaryAndRandomInputs() throws Exception {
        Path source = Files.writeString(temp.resolve("Choice.java"), CHOICE);
        Path oracleDir = Files.createDirectory(temp.resolve("oracle"));
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler);
        assertEquals(0, compiler.run(null,null,null,"--release","22","-proc:none","-d",oracleDir.toString(),source.toString()));
        int[] flags = {Integer.MIN_VALUE,-9,-8,-4,-1,0,1,2,3,Integer.MAX_VALUE};
        long[] values = {Long.MIN_VALUE,0,Long.MAX_VALUE};
        int[] ints = {Integer.MIN_VALUE,0,Integer.MAX_VALUE};
        int[] distances = {Integer.MIN_VALUE,-1,0,1,32,63,64,Integer.MAX_VALUE};
        var expected = new ArrayList<String>();
        var rows = new ArrayList<List<String>>();

        var selected = JavaToBlood.compile(source, "Choice", BRANCHLESS);
        try (var oracle = new URLClassLoader(new URL[]{oracleDir.toUri().toURL()}, null);
             var nativeKernel = new NativeRunner().compile(selected, "calculate")) {
            var method = oracle.loadClass("Choice").getMethod("calculate",int.class,long.class,int.class,int.class);
            for (int flag : flags) for (long value : values) for (int target : ints) for (int distance : distances) {
                rows.add(args(flag,value,target,distance));
                expected.add(method.invoke(null,flag,value,target,distance).toString());
            }
            var random = new SplittableRandom(0xB1E0D5L);
            for (int i=0; i<256; i++) {
                int flag = random.nextInt(), target = random.nextInt(), distance = random.nextInt();
                long value = random.nextLong();
                rows.add(args(flag,value,target,distance));
                expected.add(method.invoke(null,flag,value,target,distance).toString());
            }
            assertEquals(976, rows.size());
            assertEquals(expected, nativeKernel.runBatch(rows));
        }
    }

    @Test
    @Tag("native")
    @Timeout(value = 5, unit = TimeUnit.MINUTES)
    void unsupportedUnknownCallIsNeverSpeculated() throws Exception {
        Path source = Files.writeString(temp.resolve("Guarded.java"), GUARDED);
        var selected = JavaToBlood.compile(source,"Guarded",BRANCHLESS);
        try (var nativeKernel = new NativeRunner().compile(selected,"threeArmsWithCall")) {
            // helper(-5 or -6, value) would not terminate if eagerly evaluated.
            assertEquals(List.of("17","1","10","11"), nativeKernel.runBatch(List.of(
                    List.of("-5","10"), List.of("-6","10"), List.of("0","10"), List.of("1","10"))));
        }
    }

    private static String body(String source) {
        return source.substring(source.indexOf('\n') + 1);
    }

    private static List<String> args(int flag,long value,int target,int distance) {
        return List.of(Integer.toString(flag),Long.toString(value),
                Integer.toString(target),Integer.toString(distance));
    }
}

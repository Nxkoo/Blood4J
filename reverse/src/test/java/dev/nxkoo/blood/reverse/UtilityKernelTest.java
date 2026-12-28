package dev.nxkoo.blood.reverse;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class UtilityKernelTest {
    private static final String CLASS = "qa.reversefixture.BitUtility";
    @TempDir Path temp;

    @Test void entireOrdinaryUtilityClassCompilesWithoutExecutingItsFieldsOrConstructor() throws Exception {
        Path file = fixture();
        var translated = JavaToBlood.compile(file, CLASS);
        assertEquals(6, translated.methods().size());
        assertEquals(translated.source(), JavaToBlood.translate(file, CLASS));
        assertTrue(translated.source().contains("std.u32.trailing_zeros"));
        assertTrue(translated.source().contains("std.u64.trailing_zeros"));
        assertFalse(translated.source().contains("jimpl_<init>"));
        assertTrue(translated.methods().stream().noneMatch(m -> m.name().equals("READ") || m.name().equals("WIDE")));
        assertTrue(translated.source().contains("1099511627808i64"), translated.source()); // (1L << 40) | 32
    }

    @Test void matchingIsByExactAttributedJdkMethodNotBySpelling() throws IOException {
        Path path = Files.writeString(temp.resolve("Local.java"),
            "public class Local { private static int numberOfTrailingZeros(int x){return x+7;} "
            + "public static int run(int x){return numberOfTrailingZeros(x);} }");
        String translated=JavaToBlood.translate(path,"Local");
        assertFalse(translated.contains("std.u32.trailing_zeros"));
        assertTrue(translated.contains("jimpl_numberOfTrailingZeros"));
    }

    @ParameterizedTest @ValueSource(strings={
        "static final int VALUE = Integer.parseInt(\"1\");",
        "static final Integer VALUE = 1;",
        "static final float VALUE = 1.0f;",
        "static final String VALUE = \"test\";",
        "final int VALUE = 1;",
        "static int VALUE = 1;",
        "static { }",
        "public Bad() { }",
        "private Bad() { super(); }",
        "private Bad() { System.out.println(\"effect\"); }",
        "private Bad(int x) { }",
        "private Bad() throws Exception { }"
    })
    void stillRejectsEffectsUnsupportedConstantsAndOtherConstructors(String member) throws IOException {
        Path source = Files.writeString(temp.resolve("Bad.java"),
            "public class Bad { " + member + " public static int run(int x){return x;} }");
        assertThrows(IllegalArgumentException.class,()->JavaToBlood.translate(source,"Bad"),member);
    }

    @Test void evenAnAttributedConstantMustNotDropEvaluationOfAnInstanceQualifier() throws IOException {
        Path source = Files.writeString(temp.resolve("Bad.java"),
            "public class Bad { static final int VALUE=1; public static int run(int x) {return ((Bad)null).VALUE+x;} }");
        assertThrows(IllegalArgumentException.class,()->JavaToBlood.translate(source,"Bad"));
    }

    @Test @Tag("native") @Timeout(value=4,unit=TimeUnit.MINUTES)
    void exactUtilityNativeResultsMatchActualJavacOracleIncludingZeroAndEveryBitPosition() throws Exception {
        Path source = fixture();
        Path classes = Files.createDirectory(temp.resolve("oracle"));
        var javac = ToolProvider.getSystemJavaCompiler();
        assertNotNull(javac);
        assertEquals(0,javac.run(null,null,null,"--release","22","-proc:none","-d",classes.toString(),source.toString()));
        var program = JavaToBlood.compile(source,CLASS);
        var ints = new ArrayList<Integer>(List.of(0,-1,Integer.MIN_VALUE,Integer.MAX_VALUE,-7,-8,7,8,9));
        var longs = new ArrayList<Long>(List.of(0L,-1L,Long.MIN_VALUE,Long.MAX_VALUE,-7L,7L,8L));
        for(int i=0;i<32;i++){ints.add(1<<i);ints.add((1<<i)|(1<<31));}
        for(int i=0;i<64;i++){longs.add(1L<<i);longs.add((1L<<i)|(1L<<63));}
        var random=new SplittableRandom(0xB100D417L);
        for(int i=0;i<256;i++){ints.add(random.nextInt());longs.add(random.nextLong());}
        int checked=0;
        try(var loader=new URLClassLoader(new URL[]{classes.toUri().toURL()}, ClassLoader.getPlatformClassLoader())){
            Class<?> oracle=loader.loadClass(CLASS);
            for(String name:List.of("index","indexWide","firstActive","allowed","mix","quotient")){
                boolean wide=name.equals("indexWide")||name.equals("mix");
                var method=oracle.getMethod(name,wide?long.class:int.class);
                var rows=new ArrayList<List<String>>();
                var expected=new ArrayList<String>();
                if(wide) for(long value:longs){rows.add(List.of(Long.toString(value)));expected.add(method.invoke(null,value).toString());}
                else for(int value:ints){rows.add(List.of(Integer.toString(value)));expected.add(method.invoke(null,value).toString());}
                try(var kernel=new NativeRunner(null).compile(program,name)){assertEquals(expected,kernel.runBatch(rows),name);}
                checked+=rows.size();
            }
        }
        assertEquals(Integer.numberOfTrailingZeros(0),32);
        assertEquals(Long.numberOfTrailingZeros(0),64);
        System.out.println("Full utility Java/Blood native parity: "+checked+" invocations");
    }

    private Path fixture() throws IOException {
        Path source=temp.resolve("BitUtility.java");
        try(var resource=UtilityKernelTest.class.getResourceAsStream("/reverse/BitUtility.java")){
            assertNotNull(resource);
            Files.copy(resource,source);
        }
        return source;
    }
}

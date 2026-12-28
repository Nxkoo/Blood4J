package dev.nxkoo.blood.reverse;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class ByteMismatchIntrinsicTest {
    private static final JavaToBlood.Profile SIMD = JavaToBlood.Profile.MISMATCH_SIMD_V1;
    private static final JavaToBlood.Profile TAIL = JavaToBlood.Profile.MISMATCH_SIMD_TAIL_V1;
    private static final java.util.List<JavaToBlood.Profile> PROFILES = java.util.List.of(SIMD, TAIL);
    @TempDir Path temp;
    Path kernel(String imports,String methods) throws Exception {
        return Files.writeString(temp.resolve("K.java"),imports+" public final class K {"+methods+"}");
    }
    @Test void resolvesExactJdkMethodAndEmitsOnePrivateHelperOnly() throws Exception {
        Path p=kernel("import static java.util.Arrays.mismatch;",
            "public static int one(byte[] a,byte[] b){return mismatch(a,b);}"
            +"public static int two(byte[] a){return java.util.Arrays.mismatch(a,(a));}");
        String out=JavaToBlood.translate(p,"K",SIMD);
        String tail=JavaToBlood.translate(p,"K",TAIL);
        assertEquals(out,JavaToBlood.translate(p,"K",SIMD));
        assertEquals(tail,JavaToBlood.translate(p,"K",TAIL));
        assertFalse(out.contains("std.simd.u8x16"));
        assertTrue(tail.contains("std.simd.u8x16"));
        assertEquals(1,tail.split("priv fn jrt_bytes_mismatch\\(",-1).length-1);
        assertEquals(1,out.split("priv fn jrt_bytes_mismatch\\(",-1).length-1);
        assertFalse(out.contains("jrt_bytes_mismatch(p0, p0)"));
        assertTrue(out.contains("return -1i32"));
        assertThrows(IllegalArgumentException.class,()->JavaToBlood.translate(p,"K"));
        assertThrows(IllegalArgumentException.class,()->JavaToBlood.translate(p,"K",JavaToBlood.Profile.READ_ONLY_BYTES_V1));
    }
    @Test void repeatedParameterIsFoldedWithoutDroppingTheBoundaryContract() throws Exception {
        Path p=kernel("import java.util.Arrays;",
                "public static int f(byte[] a){return Arrays.mismatch(a,(a));}");
        for(var profile:PROFILES) {
            String out=JavaToBlood.translate(p,"K",profile);
            assertFalse(out.contains("jrt_bytes_mismatch"));
            assertTrue(out.contains("p0.len() <= 2147483647u64"));
            assertTrue(out.contains("return -1i32"));
        }
    }
    @Test void cliExportsEachExplicitProfileAndNeverOverwrites() throws Exception {
        Path p=kernel("import java.util.Arrays;",
                "public static int f(byte[] a,byte[] b){return Arrays.mismatch(a,b);}");
        for(var profile:PROFILES){
            Path out=temp.resolve(profile.id()+".blood");
            Path pkg=temp.resolve(profile.id()+"-package");
            var stdout=new java.io.ByteArrayOutputStream();
            var stderr=new java.io.ByteArrayOutputStream();
            var streams=new java.io.PrintStream[]{new java.io.PrintStream(stdout),new java.io.PrintStream(stderr)};
            String[] args={"export","--source",p.toString(),"--class","K",
                    "--output",out.toString(),"--profile",profile.id()};
            assertEquals(0,ReverseCli.execute(args,streams[0],streams[1]),stderr.toString());
            String expected=JavaToBlood.translate(p,"K",profile);
            assertEquals(expected,Files.readString(out));
            args[5]="--package-dir";args[6]=pkg.toString();
            assertEquals(0,ReverseCli.execute(args,streams[0],streams[1]),stderr.toString());
            assertEquals(expected,Files.readString(pkg.resolve("src/j2b.blood")));
            args[5]="--output";args[6]=out.toString();
            assertNotEquals(0,ReverseCli.execute(args,streams[0],streams[1]));
            assertEquals(expected,Files.readString(out));
        }
    }

    @Test void rejectsWrongReceiverOverloadsAndNonParameterOperands() throws Exception {
        String[] invalid={
            "return java.util.Arrays.mismatch(a,0,a.length,b,0,b.length);",
            "return java.util.Arrays.compare(a,b);",
            "return java.util.Arrays.mismatch(a,new byte[0]);",
            "return java.util.Arrays.mismatch(null,b);",
            "return ((java.util.Arrays)null).mismatch(a,b);",
            "return java.util.Arrays.mismatch(a,(a.length!=0?b:a));"
        };
        for(String body:invalid){
            Path p=kernel("","public static int f(byte[] a,byte[] b){"+body+"}");
            for(var profile:PROFILES)
                assertThrows(IllegalArgumentException.class,()->JavaToBlood.translate(p,"K",profile),body);
        }
        Path p=kernel("","private static int mismatch(int a,int b){return a-b;}"
                    +"public static int f(int a,int b){return mismatch(a,b);}");
        for(var profile:PROFILES)
            assertFalse(JavaToBlood.translate(p,"K",profile).contains("jrt_bytes_mismatch"));
    }
    @Test @org.junit.jupiter.api.Tag("native") @org.junit.jupiter.api.Timeout(180)
    void actualExportMatchesJavaForEqualDifferentLengthAndChangedBytes() throws Exception {
        Path p=kernel("import java.util.Arrays;",
                "public static int f(byte[] a,byte[] b){return Arrays.mismatch(a,b);}");
        var random=new java.util.Random(72189903L);
        var rows=new java.util.ArrayList<java.util.List<String>>();
        var expected=new java.util.ArrayList<String>();
        int id=0;
        for(int n:new int[]{0,1,2,7,8,15,16,17,23,24,31,32,33,39,40,47,48,49,55,56,63,64,65,79,80,95,96,97,111,112,127,128,129,191,192,193,1023,4097}) {
            byte[] left=new byte[n];random.nextBytes(left);
            Path lp=Files.write(temp.resolve("left-"+n+".bin"),left);
            for(int m:new int[]{Math.max(0,n-1),n,n+1}){
                for(int where:new int[]{-1,0,31,32,63,64,Math.max(n-1,0)}) {
                    byte[] right=java.util.Arrays.copyOf(left,m);
                    if(where>=0 && where<Math.min(n,m))right[where]^=(byte)0xff;
                    Path rp=Files.write(temp.resolve("right-"+(id++)+".bin"),right);
                    rows.add(java.util.List.of("@"+lp,"@"+rp));
                    expected.add(Integer.toString(java.util.Arrays.mismatch(left,right)));
                }
            }
        }
        for(var profile:PROFILES) {
            var translation=JavaToBlood.compile(p,"K",profile);
            try(var nativeKernel=new NativeRunner(null).compile(translation,"f")){
                assertEquals(expected,nativeKernel.runBatch(rows),profile.id());
            }
        }
    }
}

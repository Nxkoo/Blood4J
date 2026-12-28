package dev.nxkoo.blood.reverse;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ByteEqualityIntrinsicTest {
    private static final JavaToBlood.Profile PROFILE=JavaToBlood.Profile.EQUALS_SIMD_V1;
    @TempDir Path temp;

    @Test void exactResolvedJdkOverloadAndExplicitProfileAreRequired() throws Exception {
        Path file=source("import java.util.Arrays;",
            "public static boolean match(byte[] a,byte[] b){return Arrays.equals(a,b);}"
                +"public static boolean same(byte[] a){return java.util.Arrays.equals(a,(a));}");
        String translated=JavaToBlood.translate(file,"Kernel",PROFILE);
        assertTrue(translated.contains("jrt_bytes_equals(p0, p1)"));
        assertEquals(1,translated.split("priv fn jrt_bytes_equals\\(",-1).length-1);
        assertTrue(translated.contains("return true"));
        for(var profile:List.of(JavaToBlood.Profile.SCALAR_V1,JavaToBlood.Profile.READ_ONLY_BYTES_V1,
            JavaToBlood.Profile.MISMATCH_SIMD_TAIL_V1)) assertThrows(IllegalArgumentException.class,
                ()->JavaToBlood.translate(file,"Kernel",profile));
        assertEquals(translated,JavaToBlood.translate(file,"Kernel",PROFILE));
        Path exported=temp.resolve("exported.blood");
        var err=new ByteArrayOutputStream();
        assertEquals(0,ReverseCli.execute(new String[]{"export","--source",file.toString(),"--class","Kernel",
            "--profile","equals-simd-v1","--output",exported.toString()},System.out,new PrintStream(err)),err.toString());
        assertEquals(translated,Files.readString(exported));
    }

    @Test void rejectsOtherArrayOverloadsAndEvaluationOfNonParameterOperands() throws IOException {
        Path file=source("import java.util.Arrays;",
            "public static boolean match(byte[] a,byte[] b){return Arrays.equals(a,0,a.length,b,0,b.length);}");
        assertThrows(IllegalArgumentException.class,()->JavaToBlood.translate(file,"Kernel",PROFILE));
        Files.writeString(file,"import java.util.Arrays; public class Kernel { public static boolean match(byte[] a){return Arrays.equals(a,null);} }");
        assertThrows(IllegalArgumentException.class,()->JavaToBlood.translate(file,"Kernel",PROFILE));
        Files.writeString(file,"import java.util.Arrays; public class Kernel { public static boolean match(int[] a,int[] b){return Arrays.equals(a,b);} }");
        assertThrows(IllegalArgumentException.class,()->JavaToBlood.translate(file,"Kernel",PROFILE));
        Files.writeString(file,"import java.util.Arrays; public class Kernel { public static boolean match(byte[] a,byte[] b){return ((Arrays)null).equals(a,b);} }");
        assertThrows(IllegalArgumentException.class,()->JavaToBlood.translate(file,"Kernel",PROFILE));
        Files.writeString(file,"public class Kernel { private static boolean equals(int a,int b){return a==b;} public static boolean match(int a,int b){return equals(a,b);} }");
        String local=JavaToBlood.translate(file,"Kernel",PROFILE);
        assertFalse(local.contains("jrt_bytes_equals"));
        assertTrue(local.contains("jimpl_equals"));
    }

    @Test @Tag("native") @Timeout(value=4,unit=TimeUnit.MINUTES)
    void actualNativeMatchesJdkAcrossShortWordAndVectorBoundariesAndUnequalLengths() throws Exception {
        Path file=source("import java.util.Arrays;",
            "public static boolean match(byte[] a,byte[] b){return Arrays.equals(a,b);}"
                +"public static boolean same(byte[] a){return Arrays.equals(a,a);}");
        var random=new Random(0xB100D2026L);
        int id=0;
        var rows=new ArrayList<List<String>>();
        var expected=new ArrayList<String>();
        var inputDir=Files.createDirectory(temp.resolve("inputs"));
        var shared=new ArrayList<List<String>>();
        for(int size:new int[]{0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,23,24,31,32,33,47,48,49,
                63,64,65,95,96,97,127,128,129,255,256,257,511,512,513,4097}){
            byte[] a=new byte[size];random.nextBytes(a);
            String left="@"+Files.write(inputDir.resolve("left"+size),a);
            shared.add(List.of(left));
            rows.add(List.of(left,left));expected.add("true");
            for(int len:new int[]{Math.max(0,size-1),size,size+1}){
                var b=Arrays.copyOf(a,len);
                rows.add(List.of(left,"@"+Files.write(inputDir.resolve("right"+id++),b)));
                expected.add(Boolean.toString(Arrays.equals(a,b)));
            }
            int count=size<=513?size:64;
            for(int i=0;i<count;i++){
                int position=size<=513?i: i<8?new int[]{0,31,32,63,64,127,128,size-1}[i]:random.nextInt(size);
                var b=a.clone();b[position]^=(byte)(1+random.nextInt(255));
                rows.add(List.of(left,"@"+Files.write(inputDir.resolve("right"+id++),b)));
                expected.add(Boolean.toString(Arrays.equals(a,b)));
            }
            if(size>=128){
                // Identical deltas in multiple lanes must not cancel. Include the last
                // byte so overlap between the last whole vector and the tail is covered.
                var b=a.clone();
                for(int pos:new int[]{0,32,64,96,size-1}) b[pos]^=(byte)0x80;
                rows.add(List.of(left,"@"+Files.write(inputDir.resolve("right"+id++),b)));
                expected.add(Boolean.toString(Arrays.equals(a,b)));
            }
        }
        var program=JavaToBlood.compile(file,"Kernel",PROFILE);
        try(var nativeKernel=new NativeRunner(null).compile(program,"match")){
            assertEquals(expected,nativeKernel.runBatch(rows));
        }
        try(var nativeKernel=new NativeRunner(null).compile(program,"same")){
            assertEquals(java.util.Collections.nCopies(shared.size(),"true"),nativeKernel.runBatch(shared));
        }
        System.out.println("Equality native/JDK parity: "+(rows.size()+shared.size())+" invocations");
    }

    private Path source(String imports,String methods) throws IOException {
        return Files.writeString(temp.resolve("Kernel.java"),imports+" public final class Kernel {"+methods+"}");
    }
}

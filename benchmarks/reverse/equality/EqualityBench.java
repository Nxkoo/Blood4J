import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class EqualityBench {
    public static void main(String[] args) throws Exception {
        byte[] data=Files.readAllBytes(Path.of(args[0]));
        if(data.length!=1048600) throw new IllegalArgumentException("input extent");
        for(int round=0;round<2;round++) for(int size:new int[]{8,17,31,63,129,4097,65537,1048583}) {
            for(int pattern=0;pattern<5;pattern++) {
                byte[] a=Arrays.copyOf(data,size);
                byte[] b=Arrays.copyOf(data,pattern==4?size+1:size);
                int runs=size<1024?131072:size<65536?16384:size<1048576?2048:
                    (pattern==1 || pattern==4)?8192:192;
                int lead=runs/2;
                long check=0,t=0;
                for(int i=0;i<lead+runs;i++){
                    if(i==lead){if(round==1)t=System.nanoTime();check=0;}
                    int index=pattern==1?0:pattern==2?size/2:pattern==3?size-1:(i*31+7)%size;
                    byte orig=b[index], delta=(byte)(i%127+1);
                    boolean editBoth=pattern==0 || pattern==4;
                    if(editBoth)a[index]=(byte)(orig^delta);
                    b[index]=(byte)(orig^delta);
                    boolean actual=ByteEquality.same(a,b);
                    if(actual!=(pattern==0))throw new AssertionError("wrong result "+size+" "+pattern);
                    if(editBoth)a[index]=orig;
                    b[index]=orig;
                    check=check*33+(actual?1:0);
                }
                if(round==1) {
                    long elapsed=System.nanoTime()-t;
                    System.out.printf("RESULT %d %d %d %s %d%n",size,pattern,runs,Long.toUnsignedString(check),elapsed);
                }
            }
        }
    }
}

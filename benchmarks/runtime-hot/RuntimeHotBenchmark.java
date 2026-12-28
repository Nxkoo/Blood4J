import dev.nxkoo.blood.BloodLibrary;
import dev.nxkoo.blood.BloodTrapException;
import java.lang.foreign.FunctionDescriptor;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;
import static java.lang.foreign.ValueLayout.JAVA_INT;

/** Controlled FFM benchmark: same actual DLL and exact checksums in separate JVM forks. */
public final class RuntimeHotBenchmark {
    private final BloodLibrary library;
    private final MethodHandle rawAdd;
    private RuntimeHotBenchmark(Path dll) throws Exception {
        library=BloodLibrary.load(dll);
        rawAdd=library.resolve("add",FunctionDescriptor.of(JAVA_INT,JAVA_INT,JAVA_INT));
    }
    private static int a(int i,int seed){return (i + seed) & 4095;}
    private static int b(int i,int seed){return (i&7)==0 ? -a(i,seed) : ((31*i)^seed)&4095;}
    private static int checked(int result,int a,int b){
        if(result!=a+b) throw new AssertionError("wrong result "+result+" for "+a+" "+b);
        return result;
    }
    private static long mix(long sum,int value){return sum * 2862933555777941757L + value;}
    private long run(String mode,int n,int seed) throws Throwable {
        long sum=seed;
        switch(mode){
            case "group-bound" -> {
                try(var session=library.attach()){
                    var add=session.bindIntBinary("add");
                    for(int i=0;i<n;i++){
                        int a=a(i,seed),b=b(i,seed);
                        sum=mix(sum,checked(add.applyAsInt(a,b),a,b));
                    }
                }
            }
            case "group-raw" -> {
                try(var session=library.attach()){
                    for(int i=0;i<n;i++){
                        int a=a(i,seed),b=b(i,seed);
                        int value=(int)rawAdd.invokeExact(a,b);
                        session.checkTrap("add");
                        sum=mix(sum,checked(value,a,b));
                    }
                }
            }
            case "attach-raw" -> {
                for(int i=0;i<n;i++){
                    int a=a(i,seed),b=b(i,seed);
                    try(var session=library.attach()){
                        int value=(int)rawAdd.invokeExact(a,b);
                        session.checkTrap("add");
                        sum=mix(sum,checked(value,a,b));
                    }
                }
            }
            case "bind-each" -> {
                try(var session=library.attach()){
                    for(int i=0;i<n;i++){
                        int a=a(i,seed),b=b(i,seed);
                        var add=session.bindIntBinary("add");
                        sum=mix(sum,checked(add.applyAsInt(a,b),a,b));
                    }
                }
            }
            case "attach-bind" -> {
                for(int i=0;i<n;i++){
                    int a=a(i,seed),b=b(i,seed);
                    try(var session=library.attach()){
                        var add=session.bindIntBinary("add");
                        sum=mix(sum,checked(add.applyAsInt(a,b),a,b));
                    }
                }
            }
            case "trap-recover" -> {
                try(var session=library.attach()){
                    var at=session.bindUnsignedLongToInt("element_at");
                    var add=session.bindIntBinary("add");
                    for(int i=0;i<n;i++){
                        long index=100L+(seed&255)+i;
                        try{
                            at.applyAsInt(index);
                            throw new AssertionError("missed native trap");
                        }catch(BloodTrapException e){
                            if(e.code()!=4||!e.symbol().equals("element_at")||!e.getMessage().contains("index "+index+" "))
                                throw new AssertionError("wrong native trap "+index,e);
                            sum=mix(sum,e.code());
                        }
                        int value=a(i,seed);
                        sum=mix(sum,checked(add.applyAsInt(value,-value),value,-value));
                    }
                }
            }
            default -> throw new IllegalArgumentException(mode);
        }
        return sum;
    }
    private static long expected(String mode,int n,int seed){
        long sum=seed;
        if(mode.equals("trap-recover")){
            for(int i=0;i<n;i++)sum=mix(mix(sum,4),0);
        }else{
            for(int i=0;i<n;i++)sum=mix(sum,a(i,seed)+b(i,seed));
        }
        return sum;
    }
    public static void main(String[]args)throws Throwable{
        var bench=new RuntimeHotBenchmark(Path.of(args[0]));
        String mode=args[1];
        int warmN=Integer.parseInt(args[2]),n=Integer.parseInt(args[3]),seed=Integer.parseInt(args[4]);
        long warmHash=0;
        for(int i=0;i<3;i++){
            int s=seed+i;
            long value=bench.run(mode,warmN,s);
            if(value!=expected(mode,warmN,s))throw new AssertionError("warm parity");
            warmHash^=value;
        }
        long resultHash=0;
        long[] samples=new long[3];
        for(int trial=0;trial<samples.length;trial++){
            int s=seed+17+31*trial;
            long start=System.nanoTime();
            long result=bench.run(mode,n,s);
            samples[trial]=System.nanoTime()-start;
            if(result!=expected(mode,n,s))throw new AssertionError("timed parity");
            resultHash=resultHash*31+result;
        }
        java.util.Arrays.sort(samples);
        System.out.println(warmHash+","+resultHash+","+samples[1]);
    }
}

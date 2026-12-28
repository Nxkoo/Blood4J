import dev.nxkoo.blood.BloodLibrary;
import dev.nxkoo.blood.BloodTrapException;
import dev.nxkoo.blood.ByteSlices;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.*;

import static java.lang.foreign.ValueLayout.*;

/** Neutral native correctness/throughput harness. Session attachment is intentionally outside timed calls. */
public final class BufferProbe {
    static final int[] SIZES={0,1,8,64,1024,65536,1048576,4194304};
    static final String[] MODES={"heap-ro","heap-mut","heap-mix","heap-checksum","native-ro","native-mut","native-mix","native-checksum"};
    interface BorrowCall extends AutoCloseable {
        MemorySegment borrow(byte[] array,boolean mutable);
        MemorySegment borrow(MemorySegment segment,boolean mutable);
        void commit();
        void close();
    }
    interface Calls extends AutoCloseable { BorrowCall open(); default void close() {} }
    interface Factory { Calls create(long capacity); }
    static final class OrdinaryCall implements BorrowCall {
        private final ByteSlices call=new ByteSlices();
        public MemorySegment borrow(byte[] array,boolean mutable){return call.borrow(array,mutable);}
        public MemorySegment borrow(MemorySegment segment,boolean mutable){return call.borrow(segment,mutable);}
        public void commit(){call.commit();}
        public void close(){call.close();}
    }
    static final Factory DEFAULT=capacity -> OrdinaryCall::new;
    static final class Ops {
        final BloodLibrary.Session session;
        final MethodHandle sample, stamp, mix, checksum, trap;
        Ops(BloodLibrary lib,BloodLibrary.Session session){
            this.session=session;
            sample=lib.resolve("sample",FunctionDescriptor.of(JAVA_INT,ADDRESS,JAVA_LONG));
            stamp=lib.resolve("stamp",FunctionDescriptor.of(JAVA_INT,ADDRESS,JAVA_LONG,JAVA_BYTE));
            mix=lib.resolve("mix",FunctionDescriptor.of(JAVA_INT,ADDRESS,JAVA_LONG,ADDRESS,JAVA_LONG));
            checksum=lib.resolve("checksum",FunctionDescriptor.of(JAVA_LONG,ADDRESS,JAVA_LONG));
            trap=lib.resolve("trap_after_write",FunctionDescriptor.of(JAVA_INT,ADDRESS,JAVA_LONG,JAVA_LONG));
        }
        int sample(MemorySegment b)throws Throwable{int v=(int)sample.invokeExact(b,b.byteSize());session.checkTrap("sample");return v;}
        int stamp(MemorySegment b,byte s)throws Throwable{int v=(int)stamp.invokeExact(b,b.byteSize(),s);session.checkTrap("stamp");return v;}
        int mix(MemorySegment a,MemorySegment b)throws Throwable{int v=(int)mix.invokeExact(a,a.byteSize(),b,b.byteSize());session.checkTrap("mix");return v;}
        long checksum(MemorySegment b)throws Throwable{long v=(long)checksum.invokeExact(b,b.byteSize());session.checkTrap("checksum");return v;}
        int trap(MemorySegment b,long n)throws Throwable{int v=(int)trap.invokeExact(b,b.byteSize(),n);session.checkTrap("trap_after_write");return v;}
    }
    static void require(boolean ok,String label){if(!ok)throw new AssertionError(label);}
    static void expect(Class<? extends Throwable> type,Throwing t)throws Throwable{
        try{t.run();}catch(Throwable e){if(type.isInstance(e))return;throw e;}throw new AssertionError("Expected "+type);
    }
    interface Throwing {void run() throws Throwable;}
    static int u(byte x){return x&255;}
    static byte get(byte[] a,MemorySegment s,boolean nativeMemory,int i){return nativeMemory?s.get(JAVA_BYTE,i):a[i];}
    static void set(byte[] a,MemorySegment s,boolean nativeMemory,int i,byte v){if(nativeMemory)s.set(JAVA_BYTE,i,v);else a[i]=v;}
    static MemorySegment borrow(BorrowCall b,byte[] a,MemorySegment s,boolean nativeMemory,boolean mutable){
        return nativeMemory?b.borrow(s,mutable):b.borrow(a,mutable);
    }
    static byte[] data(int size){
        byte[] a=new byte[size]; for(int i=0;i<size;i++)a[i]=(byte)(i*41+13);return a;
    }
    static long sum(byte[] a){long v=0;for(byte b:a)v+=u(b);return v;}
    static int reps(int mode,int n){
        if(mode>=4&&mode!=7)return 100000;
        if(n<1024)return 50000;
        if(n<65536)return 16000;
        if(n<1048576)return 1400;
        if(n<4194304)return 112;
        return 28;
    }
    static long run(BloodLibrary lib,Ops ops,Factory factory,int mode,int n,boolean emit)throws Throwable{
        boolean nativeMemory=mode>=4;int kind=mode&3;
        byte[] a=data(n),b=data(n); long originalSum=sum(a);
        try(var arena=Arena.ofConfined();var calls=factory.create(2L*Math.max(1,n))){
            var na=n==0?arena.allocate(1).asSlice(0,0):arena.allocate(n);
            var nb=n==0?arena.allocate(1).asSlice(0,0):arena.allocate(n);
            na.copyFrom(MemorySegment.ofArray(a));nb.copyFrom(MemorySegment.ofArray(b));
            int runs=reps(mode,n),lead=runs/2;long h=0,t=0;
            for(int i=0;i<lead+runs;i++){
                if(i==lead){t=System.nanoTime();h=0;}
                byte salt=(byte)(i*31+17);long got,want;
                if(kind==0){
                    if(n>0)set(a,na,nativeMemory,0,salt);
                    want=n==0?0L:u(get(a,na,nativeMemory,0))+u(get(a,na,nativeMemory,n/2))+u(get(a,na,nativeMemory,n-1));
                    try(var buffers=calls.open()){
                        got=ops.sample(borrow(buffers,a,na,nativeMemory,false));buffers.commit();
                    }
                    require(got==want,"sample");
                }else if(kind==1){
                    try(var buffers=calls.open()){
                        got=ops.stamp(borrow(buffers,a,na,nativeMemory,true),salt);buffers.commit();
                    }
                    want=n==0?0L:n==1?2*u((byte)~salt):255;
                    require(got==want,"stamp result");
                    if(n>0){require(get(a,na,nativeMemory,n-1)==(byte)~salt,"stamp last");
                             require(get(a,na,nativeMemory,0)==(n==1?(byte)~salt:salt),"stamp first");}
                }else if(kind==2){
                    if(n>0)set(a,na,nativeMemory,0,salt);
                    byte expectedFirst=n>0?get(a,na,nativeMemory,0):0;
                    byte expectedLast=n>0?(byte)~get(a,na,nativeMemory,n-1):0;
                    try(var buffers=calls.open()){
                        var av=borrow(buffers,a,na,nativeMemory,false);
                        var bv=borrow(buffers,b,nb,nativeMemory,true);
                        got=ops.mix(av,bv);buffers.commit();
                    }
                    want=n==0?0L:n==1?2*u(expectedLast):u(expectedFirst)+u(expectedLast);
                    require(got==want,"mix result");
                    if(n>0){require(get(b,nb,nativeMemory,n-1)==expectedLast,"mix last");require(get(b,nb,nativeMemory,0)==(n==1?expectedLast:expectedFirst),"mix first");}
                }else{
                    int pos=n==0?0:i%n;byte orig=n==0?0:get(a,na,nativeMemory,pos);
                    if(n>0)set(a,na,nativeMemory,pos,salt);
                    try(var buffers=calls.open()){
                        got=ops.checksum(borrow(buffers,a,na,nativeMemory,false));buffers.commit();
                    }
                    want=n==0?0L:originalSum-u(orig)+u(salt);
                    if(n>0)set(a,na,nativeMemory,pos,orig);
                    require(got==want,"checksum");
                }
                h=h*33+got;
            }
            long duration=System.nanoTime()-t;
            if(emit)System.out.printf("RESULT %s %d %d %s %d%n",MODES[mode],n,runs,Long.toUnsignedString(h),duration);
            return h;
        }
    }
    static void verify(BloodLibrary lib,Factory factory)throws Throwable {
        for(int n:SIZES)try(var session=lib.attach();var arena=Arena.ofConfined();var calls=factory.create(2L*Math.max(1,n))){
            var ops=new Ops(lib,session);byte[] a=data(n),want=a.clone(),b=data(n);
            var na=n==0?arena.allocate(1).asSlice(0,0):arena.allocate(n);
            var nb=n==0?arena.allocate(1).asSlice(0,0):arena.allocate(n);
            na.copyFrom(MemorySegment.ofArray(a));nb.copyFrom(MemorySegment.ofArray(b));
            for(boolean nativeMem:new boolean[]{false,true}){
                MemorySegment aView;
                try(var call=calls.open()){
                    aView=borrow(call,a,na,nativeMem,false);
                    require(ops.checksum(aView)==sum(a),"checksum oracle");
                    var same=borrow(call,a,na,nativeMem,false);
                    require(ops.sample(same)==ops.sample(aView),"readonly alias allowed");
                    if(n>0)expect(IllegalArgumentException.class,()->borrow(call,a,na,nativeMem,true));
                    call.commit();
                }
                if(!nativeMem)require(!aView.scope().isAlive(),"escaped copied scope invalid");
                try(var call=calls.open()){
                    aView=borrow(call,a,na,nativeMem,true);
                    var trapView=aView;
                    expect(BloodTrapException.class,()->ops.trap(trapView,n));
                    // Deliberately do not commit the refused call.
                }
                if(n>0){
                    require(Arrays.equals(a,want),"array rollback");
                    require(na.get(JAVA_BYTE,0)==(nativeMem?(byte)0x5a:want[0]),"direct native visibility");
                    na.set(JAVA_BYTE,0,want[0]);
                }
                try(var call=calls.open()){
                    var av=borrow(call,a,na,nativeMem,false);var bv=borrow(call,b,nb,nativeMem,true);
                    require(ops.mix(av,bv)==(n==0?0:n==1?2*u((byte)~a[0]):u(a[0])+u((byte)~a[n-1])),"recovery mix");
                    call.commit();
                }
                if(n>0){
                    require(get(b,nb,nativeMem,n-1)==(byte)~a[n-1],"mix commit");
                    require(get(b,nb,nativeMem,0)==(n==1?(byte)~a[0]:a[0]),"mix first commit");
                }
            }
            // Native pointers are borrowed, including disjoint subranges of one allocation.
            if(n>=8)try(var call=calls.open()){
                var left=na.asSlice(0,4);var right=na.asSlice(4,4);
                call.borrow(left,false);
                expect(IllegalArgumentException.class,()->call.borrow(na.asSlice(2,4),true));
                var p=call.borrow(right,true);
                require(ops.stamp(p,(byte)9)==255,"disjoint native portions");
                call.commit();
                require(na.get(JAVA_BYTE,4)==(byte)9,"direct native subrange");
            }
        }
        // Concurrent, thread-confined calls, trap recovery and mutation isolation.
        try(var executor=Executors.newFixedThreadPool(4)){
            var tasks=new java.util.ArrayList<Future<?>>();
            for(int worker=0;worker<4;worker++){
                int id=worker;
                tasks.add(executor.submit(()->{
                    try(var session=lib.attach();var calls=factory.create(32)){
                        var ops=new Ops(lib,session);byte[] a=new byte[16];
                        for(int i=0;i<1000;i++){
                            byte value=(byte)(id*41+i);
                            try(var call=calls.open()){
                                var view=call.borrow(a,true);
                                require(ops.stamp(view,value)==255,"worker stamp");call.commit();
                            }
                            require(a[0]==value&&a[15]==(byte)~value,"worker isolation");
                            if((i&31)==0)try(var call=calls.open()){
                                var view=call.borrow(a,true);expect(BloodTrapException.class,()->ops.trap(view,16));
                            }
                            require(a[0]==value,"worker rollback");
                        }
                    }catch(Throwable e){throw new RuntimeException(e);}
                }));
            }
            for(var t:tasks)t.get(30,TimeUnit.SECONDS);
        }
        System.out.println("PASS real-native buffer boundaries/alias/rollback/recovery/concurrency 4000 worker calls");
    }
    static void execute(String[] args,Factory factory)throws Throwable{
        var lib=BloodLibrary.load(Path.of(args[0]));
        if(args[1].equals("verify")){verify(lib,factory);return;}
        try(var session=lib.attach()){
            var ops=new Ops(lib,session);
            for(int pass=0;pass<2;pass++)for(int n:SIZES)for(int mode=0;mode<MODES.length;mode++){
                if(args.length>2&&!MODES[mode].startsWith(args[2]))continue;
                run(lib,ops,factory,mode,n,pass==1);
            }
        }
    }
    public static void main(String[] args)throws Throwable{execute(args,DEFAULT);}
}

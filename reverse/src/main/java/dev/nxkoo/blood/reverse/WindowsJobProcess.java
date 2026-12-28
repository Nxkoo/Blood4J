package dev.nxkoo.blood.reverse;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.MemorySegment.NULL;

/**
 * Win64 native supervisor. The child starts suspended and becomes a member of our private Job
 * before it can execute any instruction. Neither admission, liveness nor termination is based
 * on a process ID or a sampled process tree. No process outside this Job is terminated.
 */
final class WindowsJobProcess {
    record Result(int exitCode, String stdout, String stderr) {}
    private static final int CREATE_SUSPENDED=0x4, CREATE_UNICODE_ENVIRONMENT=0x400,
            EXTENDED_STARTUPINFO_PRESENT=0x80000, CREATE_NO_WINDOW=0x08000000;
    private static final int JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE=0x2000,
            JOB_OBJECT_EXTENDED_LIMIT_INFORMATION=9, JOB_OBJECT_BASIC_ACCOUNTING_INFORMATION=1;
    private static final int STARTF_USESTDHANDLES=0x100, HANDLE_FLAG_INHERIT=1;
    private static final long PROC_THREAD_ATTRIBUTE_HANDLE_LIST=0x20002L;
    private static final int WAIT_OBJECT_0=0, WAIT_TIMEOUT=258, ERROR_BROKEN_PIPE=109, ERROR_NO_DATA=232;
    private static final long DESCENDANT_GRACE=TimeUnit.MILLISECONDS.toNanos(1_500),
            PIPE_GRACE=TimeUnit.SECONDS.toNanos(2);

    private WindowsJobProcess() {}

    static Result run(List<String> argv, Path directory, Map<String,String> environment,
                      Duration timeout, int outputLimit) throws IOException {
        if (ADDRESS.byteSize()!=8) throw new IOException("Windows Job supervisor requires Win64");
        try(Arena arena=Arena.ofConfined()) {
            return new Launch(arena).run(argv,directory,environment,timeout,outputLimit);
        }
    }

    /** Microsoft CRT/CommandLineToArgvW quoting, including trailing backslashes and empty arguments. */
    static String commandLine(List<String> argv) {
        if(argv.isEmpty())throw new IllegalArgumentException("Missing native executable");
        var result=new StringJoiner(" ");
        for(String arg:argv) {
            if(arg.indexOf('\0')>=0)throw new IllegalArgumentException("NUL in native argument");
            StringBuilder quoted=new StringBuilder("\"");
            int slash=0;
            for(int i=0;i<arg.length();i++){
                char c=arg.charAt(i);
                if(c=='\\'){slash++;continue;}
                quoted.append("\\".repeat(c=='"'?2*slash+1:slash));
                quoted.append(c);slash=0;
            }
            quoted.append("\\".repeat(slash*2)).append('"');
            result.add(quoted);
        }
        return result.toString();
    }

    /** Explicit Unicode environment block; never reconstruct command text with a shell. */
    static String environmentBlock(Map<String,String> env) {
        var keys=new ArrayList<>(env.keySet());
        keys.sort(String.CASE_INSENSITIVE_ORDER);
        StringBuilder out=new StringBuilder();
        String previous=null;
        for(String name:keys){
            if(previous!=null && previous.equalsIgnoreCase(name))throw new IllegalArgumentException("Duplicate Windows environment key");
            previous=name;
            String value=env.get(name);
            if(name.indexOf('\0')>=0 || value.indexOf('\0')>=0)throw new IllegalArgumentException("NUL in native environment");
            out.append(name).append('=').append(value).append('\0');
        }
        if(keys.isEmpty())out.append('\0');
        return out.append('\0').toString();
    }

    private static MemorySegment wide(Arena a,String text,boolean addTerminator){
        MemorySegment s=a.allocate(2L*(text.length()+(addTerminator?1:0)),2).fill((byte)0);
        for(int i=0;i<text.length();i++)s.setAtIndex(ValueLayout.JAVA_CHAR,i,text.charAt(i));
        return s;
    }

    private static final class Api {
        static final Linker LINKER=Linker.nativeLinker();
        static final SymbolLookup KERNEL=SymbolLookup.libraryLookup("Kernel32.dll",Arena.global());
        static final StructLayout STATE=Linker.Option.captureStateLayout();
        static final long ERROR_OFFSET=STATE.byteOffset(MemoryLayout.PathElement.groupElement("GetLastError"));
        static MethodHandle call(String name,MemoryLayout result,MemoryLayout... args){
            return LINKER.downcallHandle(KERNEL.find(name).orElseThrow(),
                    FunctionDescriptor.of(result,args),Linker.Option.captureCallState("GetLastError"));
        }
        static MethodHandle voidCall(String name,MemoryLayout... args){
            return LINKER.downcallHandle(KERNEL.find(name).orElseThrow(),
                    FunctionDescriptor.ofVoid(args),Linker.Option.captureCallState("GetLastError"));
        }
        static final MethodHandle CREATE_JOB=call("CreateJobObjectW",ADDRESS,ADDRESS,ADDRESS);
        static final MethodHandle SET_JOB=call("SetInformationJobObject",JAVA_INT,ADDRESS,JAVA_INT,ADDRESS,JAVA_INT);
        static final MethodHandle QUERY_JOB=call("QueryInformationJobObject",JAVA_INT,ADDRESS,JAVA_INT,ADDRESS,JAVA_INT,ADDRESS);
        static final MethodHandle ASSIGN_JOB=call("AssignProcessToJobObject",JAVA_INT,ADDRESS,ADDRESS);
        static final MethodHandle KILL_JOB=call("TerminateJobObject",JAVA_INT,ADDRESS,JAVA_INT);
        static final MethodHandle CREATE_PIPE=call("CreatePipe",JAVA_INT,ADDRESS,ADDRESS,ADDRESS,JAVA_INT);
        static final MethodHandle SET_HANDLE=call("SetHandleInformation",JAVA_INT,ADDRESS,JAVA_INT,JAVA_INT);
        static final MethodHandle INIT_ATTR=call("InitializeProcThreadAttributeList",JAVA_INT,ADDRESS,JAVA_INT,JAVA_INT,ADDRESS);
        static final MethodHandle UPDATE_ATTR=call("UpdateProcThreadAttribute",JAVA_INT,ADDRESS,JAVA_INT,JAVA_LONG,ADDRESS,JAVA_LONG,ADDRESS,ADDRESS);
        static final MethodHandle DELETE_ATTR=voidCall("DeleteProcThreadAttributeList",ADDRESS);
        static final MethodHandle CREATE_PROCESS=call("CreateProcessW",JAVA_INT,ADDRESS,ADDRESS,ADDRESS,ADDRESS,JAVA_INT,JAVA_INT,ADDRESS,ADDRESS,ADDRESS,ADDRESS);
        static final MethodHandle RESUME=call("ResumeThread",JAVA_INT,ADDRESS);
        static final MethodHandle TERMINATE=call("TerminateProcess",JAVA_INT,ADDRESS,JAVA_INT);
        static final MethodHandle CLOSE=call("CloseHandle",JAVA_INT,ADDRESS);
        static final MethodHandle WAIT=call("WaitForSingleObject",JAVA_INT,ADDRESS,JAVA_INT);
        static final MethodHandle EXIT=call("GetExitCodeProcess",JAVA_INT,ADDRESS,ADDRESS);
        static final MethodHandle PEEK=call("PeekNamedPipe",JAVA_INT,ADDRESS,ADDRESS,JAVA_INT,ADDRESS,ADDRESS,ADDRESS);
        static final MethodHandle READ=call("ReadFile",JAVA_INT,ADDRESS,ADDRESS,JAVA_INT,ADDRESS,ADDRESS);
    }

    private static final class Launch {
        private final Arena arena;
        private final MemorySegment state;
        private final Set<MemorySegment> open=new LinkedHashSet<>();
        private MemorySegment job=NULL,root=NULL,attrs=NULL;
        private boolean assigned,attributesInitialized,success;
        Launch(Arena arena){this.arena=arena;state=arena.allocate(Api.STATE);}

        Object invoke(MethodHandle fn,Object... args)throws IOException{
            var all=new ArrayList<Object>(args.length+1);all.add(state);
            Collections.addAll(all,args);
            try{return fn.invokeWithArguments(all);}
            catch(Throwable e){throw new IOException("Win32 native process supervisor invocation failed",e);}
        }
        int integer(MethodHandle fn,Object... args)throws IOException{return (int)invoke(fn,args);}
        int error(){return state.get(JAVA_INT,Api.ERROR_OFFSET);}
        IOException osError(String op){return new IOException(op+" failed (Win32 error "+Integer.toUnsignedString(error())+")");}
        void ok(String op,MethodHandle fn,Object... args)throws IOException{
            if(integer(fn,args)==0)throw osError(op);
        }
        MemorySegment keep(MemorySegment h)throws IOException{
            if(h.address()==0)throw osError("Create native handle");
            open.add(h);return h;
        }
        void close(MemorySegment h)throws IOException{
            if(h.address()!=0 && open.contains(h)){
                ok("CloseHandle",Api.CLOSE,h);
                open.remove(h);
            }
        }

        record Pipe(MemorySegment read,MemorySegment write){}
        Pipe pipe(boolean parentReads)throws IOException{
            MemorySegment sa=arena.allocate(24,8).fill((byte)0);
            sa.set(JAVA_INT,0,24);sa.set(JAVA_INT,16,1);
            MemorySegment read=arena.allocate(ADDRESS),write=arena.allocate(ADDRESS);
            ok("CreatePipe",Api.CREATE_PIPE,read,write,sa,0);
            Pipe p=new Pipe(keep(read.get(ADDRESS,0)),keep(write.get(ADDRESS,0)));
            ok("SetHandleInformation",Api.SET_HANDLE,parentReads?p.read():p.write(),HANDLE_FLAG_INHERIT,0);
            return p;
        }

        Result run(List<String> argv,Path cwd,Map<String,String> env, Duration timeout,int outputLimit)throws IOException{
            Throwable error=null;
            try {
                job=keep((MemorySegment)invoke(Api.CREATE_JOB,NULL,NULL));
                // Win64 JOBOBJECT_EXTENDED_LIMIT_INFORMATION, including IO_COUNTERS.
                MemorySegment limits=arena.allocate(144,8).fill((byte)0);
                limits.set(JAVA_INT,16,JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE);
                ok("SetInformationJobObject",Api.SET_JOB,job,JOB_OBJECT_EXTENDED_LIMIT_INFORMATION,limits,144);

                Pipe stdin=pipe(false),stdout=pipe(true),stderr=pipe(true);
                MemorySegment handles=arena.allocate(3*ADDRESS.byteSize(),8);
                handles.setAtIndex(ADDRESS,0,stdin.read());
                handles.setAtIndex(ADDRESS,1,stdout.write());
                handles.setAtIndex(ADDRESS,2,stderr.write());
                MemorySegment size=arena.allocate(JAVA_LONG);
                integer(Api.INIT_ATTR,NULL,1,0,size);
                long bytes=size.get(JAVA_LONG,0);
                if(bytes<=0||bytes>1024*1024)throw osError("Size process attribute list");
                attrs=arena.allocate(bytes,8);
                ok("InitializeProcThreadAttributeList",Api.INIT_ATTR,attrs,1,0,size);
                attributesInitialized=true;
                ok("UpdateProcThreadAttribute",Api.UPDATE_ATTR,attrs,0,PROC_THREAD_ATTRIBUTE_HANDLE_LIST,
                        handles,3*ADDRESS.byteSize(),NULL,NULL);
                // STARTUPINFOEXW and PROCESS_INFORMATION, Windows x64 ABI.
                MemorySegment info=arena.allocate(112,8).fill((byte)0);
                info.set(JAVA_INT,0,112);info.set(JAVA_INT,60,STARTF_USESTDHANDLES);
                info.set(ADDRESS,80,stdin.read()); info.set(ADDRESS,88,stdout.write());info.set(ADDRESS,96,stderr.write());
                info.set(ADDRESS,104,attrs);
                MemorySegment pi=arena.allocate(24,8).fill((byte)0);
                String command=commandLine(argv);
                if(command.length()>32766)throw new IOException("Native Windows command line exceeds UTF-16 limit");
                ok("CreateProcessW",Api.CREATE_PROCESS,wide(arena,Path.of(argv.getFirst()).toAbsolutePath().toString(),true),
                        wide(arena,command,true),NULL,NULL,1,CREATE_SUSPENDED|CREATE_UNICODE_ENVIRONMENT|EXTENDED_STARTUPINFO_PRESENT|CREATE_NO_WINDOW,
                        wide(arena,environmentBlock(env),false),wide(arena,cwd.toAbsolutePath().toString(),true),info,pi);
                root=keep(pi.get(ADDRESS,0));
                MemorySegment thread=keep(pi.get(ADDRESS,8));
                // If nested Job restrictions prevent admission, the exact *suspended* process is
                // terminated in finally. Never resume an uncontained process.
                ok("AssignProcessToJobObject",Api.ASSIGN_JOB,job,root);
                assigned=true;
                close(stdin.read());close(stdin.write());close(stdout.write());close(stderr.write());
                if(integer(Api.RESUME,thread)==-1)throw osError("ResumeThread");
                close(thread);
                String[] output=waitAndDrain(stdout.read(),stderr.read(),timeout,outputLimit);
                MemorySegment exit=arena.allocate(JAVA_INT);
                ok("GetExitCodeProcess",Api.EXIT,root,exit);
                success=true;
                return new Result(exit.get(JAVA_INT,0),output[0],output[1]);
            } catch(IOException | RuntimeException | Error e){error=e;throw e;}
            finally {
                IOException cleanup=cleanup();
                if(cleanup!=null){if(error!=null)error.addSuppressed(cleanup);else throw cleanup;}
            }
        }

        private int active(MemorySegment counters)throws IOException {
            ok("QueryInformationJobObject",Api.QUERY_JOB,job,JOB_OBJECT_BASIC_ACCOUNTING_INFORMATION,counters,48,NULL);
            return counters.get(JAVA_INT,40);
        }

        private String[] waitAndDrain(MemorySegment out,MemorySegment err,Duration timeout,int limit)throws IOException {
            final long began=System.nanoTime(),allowed=timeout.toNanos();
            long exited=0;
            MemorySegment counters=arena.allocate(48,8);
            Stream a=new Stream(out,limit),b=new Stream(err,limit);
            for(;;){
                if(Thread.currentThread().isInterrupted())throw new IOException("Interrupted while waiting for native process");
                boolean progressed=a.drain() | b.drain();
                int wait=integer(Api.WAIT,root,0);
                if(wait!=WAIT_TIMEOUT && wait!=WAIT_OBJECT_0)throw osError("WaitForSingleObject");
                long now=System.nanoTime();
                if(wait==WAIT_OBJECT_0){
                    if(exited==0)exited=now;
                    int live=active(counters);
                    if(live==0 && a.eof && b.eof)return new String[]{a.text(),b.text()};
                    if(live!=0 && now-exited>=DESCENDANT_GRACE)
                        throw new IOException("Native child process left "+Integer.toUnsignedString(live)+" Job member(s) running");
                    if(live==0 && now-exited>=PIPE_GRACE)
                        throw new IOException("Native child process left an output stream open");
                } else if(now-began>=allowed)throw new IOException("Timed out after "+timeout.toSeconds()+" seconds: native child");
                if(!progressed){
                    try{Thread.sleep(4);}catch(InterruptedException stop){Thread.currentThread().interrupt();throw new IOException("Interrupted while waiting for native process",stop);}
                }
            }
        }

        private final class Stream {
            private final MemorySegment handle,available=arena.allocate(JAVA_INT),
                    count=arena.allocate(JAVA_INT),buffer=arena.allocate(4096);
            private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            private final int limit;
            private boolean eof;
            Stream(MemorySegment h,int limit){handle=h;this.limit=limit;}
            boolean drain()throws IOException {
                if(eof)return false;
                if(integer(Api.PEEK,handle,NULL,0,NULL,available,NULL)==0){
                    int e=error();if(e==ERROR_BROKEN_PIPE||e==ERROR_NO_DATA){eof=true;return false;}
                    throw osError("PeekNamedPipe");
                }
                int n=(int)Math.min(buffer.byteSize(),Integer.toUnsignedLong(available.get(JAVA_INT,0)));
                if(n==0)return false;
                if(integer(Api.READ,handle,buffer,n,count,NULL)==0){
                    int e=error();if(e==ERROR_BROKEN_PIPE||e==ERROR_NO_DATA){eof=true;return false;}
                    throw osError("ReadFile");
                }
                int read=count.get(JAVA_INT,0);
                if(read<0||read>n||read>limit-bytes.size())throw new IOException("Native process exceeded output limit");
                bytes.writeBytes(buffer.asSlice(0,read).toArray(ValueLayout.JAVA_BYTE));
                return read>0;
            }
            String text(){return bytes.toString(StandardCharsets.UTF_8);}
        }

        private void awaitEmpty()throws IOException {
            long began=System.nanoTime();
            MemorySegment counters=arena.allocate(48,8);
            // TerminateJobObject is followed by a bounded membership check. The Job's
            // kill-on-close limit remains a backstop if the host cannot confirm promptly.
            boolean interrupted=Thread.interrupted();
            try {
                while(active(counters)!=0){
                    if(System.nanoTime()-began>=PIPE_GRACE)
                        throw new IOException("Could not confirm that the native Job is empty");
                    try{Thread.sleep(5);}catch(InterruptedException e){interrupted=true;}
                }
            }finally{if(interrupted)Thread.currentThread().interrupt();}
        }

        private IOException cleanup(){
            var failures=new ArrayList<IOException>();
            if(!success && root.address()!=0){
                try{
                    if(assigned)ok("TerminateJobObject",Api.KILL_JOB,job,1);
                    else ok("TerminateProcess (suspended child)",Api.TERMINATE,root,1);
                    if(integer(Api.WAIT,root,2000)!=WAIT_OBJECT_0)
                        throw new IOException("Could not confirm termination of native child");
                    if(assigned)awaitEmpty();
                }catch(IOException e){failures.add(e);}
            }
            if(attributesInitialized)try{invoke(Api.DELETE_ATTR,attrs);}catch(IOException e){failures.add(e);}
            // Closing a private kill-on-close Job is also a cleanup backstop for all admitted
            // descendants. Handle ownership is local; no PID lookup or unrelated kill is possible.
            var handles=new ArrayList<>(open); Collections.reverse(handles);
            for(MemorySegment h:handles)try{close(h);}catch(IOException e){failures.add(e);}
            if(failures.isEmpty())return null;
            IOException combined=new IOException("Native process handle cleanup failed");
            failures.forEach(combined::addSuppressed);return combined;
        }
    }
}

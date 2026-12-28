package dev.nxkoo.blood.reverse;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Only the tests launch this disposable JVM fixture; production containment is native. */
public final class WindowsJobFixture {
    private WindowsJobFixture(){}

    static void breakaway() throws Exception {
        // Deliberately ask Windows for CREATE_BREAKAWAY_FROM_JOB. Even if unexpectedly
        // admitted, the test child stays suspended and is terminated through its own handle.
        try(var a=java.lang.foreign.Arena.ofConfined()){
            var l=java.lang.foreign.Linker.nativeLinker();
            var kernel=java.lang.foreign.SymbolLookup.libraryLookup("Kernel32.dll",a);
            var ptr=java.lang.foreign.ValueLayout.ADDRESS;
            var i32=java.lang.foreign.ValueLayout.JAVA_INT;
            var nul=java.lang.foreign.MemorySegment.NULL;
            var stateLayout=java.lang.foreign.Linker.Option.captureStateLayout();
            var state=a.allocate(stateLayout);
            var option=java.lang.foreign.Linker.Option.captureCallState("GetLastError");
            var create=l.downcallHandle(kernel.find("CreateProcessW").orElseThrow(),
                    java.lang.foreign.FunctionDescriptor.of(i32,ptr,ptr,ptr,ptr,i32,i32,ptr,ptr,ptr,ptr),option);
            var terminate=l.downcallHandle(kernel.find("TerminateProcess").orElseThrow(),
                    java.lang.foreign.FunctionDescriptor.of(i32,ptr,i32));
            var wait=l.downcallHandle(kernel.find("WaitForSingleObject").orElseThrow(),
                    java.lang.foreign.FunctionDescriptor.of(i32,ptr,i32));
            var close=l.downcallHandle(kernel.find("CloseHandle").orElseThrow(),
                    java.lang.foreign.FunctionDescriptor.of(i32,ptr));
            String exe=Path.of(System.getProperty("java.home"),"bin","java.exe").toString();
            String cmd=WindowsJobProcess.commandLine(List.of(exe,"-version"));
            var si=a.allocate(104,8).fill((byte)0);si.set(i32,0,104);
            var pi=a.allocate(24,8).fill((byte)0);
            int rc=(int)create.invokeWithArguments(state,wide(a,exe),wide(a,cmd),nul,nul,0,
                    0x01000000|0x4|0x08000000,nul,nul,si,pi);
            if(rc==0){
                int e=state.get(i32,stateLayout.byteOffset(java.lang.foreign.MemoryLayout.PathElement.groupElement("GetLastError")));
                System.out.print("blocked:"+e);return;
            }
            var process=pi.get(ptr,0);var thread=pi.get(ptr,8);
            try {int killed=(int)terminate.invokeWithArguments(process,1);
                int gone=(int)wait.invokeWithArguments(process,2000);
                if(killed==0||gone!=0)throw new AssertionError("Could not clean test-created suspended process");
            }finally{close.invokeWithArguments(thread);close.invokeWithArguments(process);}
            throw new AssertionError("Breakaway was allowed");
        }catch(Throwable t){throw new Exception("Breakaway fixture failed",t);}
    }

    private static java.lang.foreign.MemorySegment wide(java.lang.foreign.Arena a,String s){
        var seg=a.allocate((s.length()+1L)*2,2).fill((byte)0);
        for(int k=0;k<s.length();k++)seg.setAtIndex(java.lang.foreign.ValueLayout.JAVA_CHAR,k,s.charAt(k));
        return seg;
    }
    public static void main(String[] args)throws Exception{
        switch(args[0]){
            case "sleep" -> Thread.sleep(20_000);
            case "echo-delay" -> {Thread.sleep(2500);System.out.print("survivor");}
            case "breakaway" -> breakaway();
            case "spawn","spawn-and-wait" -> {
                String java=Path.of(System.getProperty("java.home"),"bin","java.exe").toString();
                var child=new ProcessBuilder(java,"-XX:ActiveProcessorCount=1","-cp",System.getProperty("java.class.path"),
                        WindowsJobFixture.class.getName(),"sleep")
                        .redirectInput(ProcessBuilder.Redirect.PIPE)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                Files.write(Path.of(args[1]),List.of(Long.toString(child.pid()),
                        child.toHandle().info().startInstant().orElseThrow().toString()));
                if(args[0].equals("spawn-and-wait"))Thread.sleep(20_000);
            }
            case "echo" -> {
                String text=String.join("|",java.util.Arrays.copyOfRange(args,1,args.length))+"|"+System.getenv("B4J_GUARD_TEST");
                System.out.write(text.getBytes(StandardCharsets.UTF_8));System.err.write("stderr".getBytes(StandardCharsets.UTF_8));
                System.out.flush();System.err.flush();System.exit(7);
            }
            case "flood" -> {System.out.print("x".repeat(65_536));System.out.flush();Thread.sleep(20_000);}
            default -> throw new IllegalArgumentException("unknown mode");
        }
    }
}

package dev.nxkoo.blood.reverse;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class WindowsJobProcessTest {
    @TempDir Path temp;

    @Test void quotesWithoutShellInterpretationAndSortsUnicodeEnvironment() {
        assertEquals("\"C:\\Program Files\\test.exe\" \"\" \"a b\" \"a\\\"b\" \"tail\\\\\"",
                WindowsJobProcess.commandLine(List.of("C:\\Program Files\\test.exe","","a b","a\"b","tail\\")));
        assertEquals("alpha=\u00e9\0Z=\u00faltimo\0\0",WindowsJobProcess.environmentBlock(Map.of("Z","\u00faltimo","alpha","\u00e9")));
        assertEquals("\0\0",WindowsJobProcess.environmentBlock(Map.of()));
        assertThrows(IllegalArgumentException.class,()->WindowsJobProcess.commandLine(List.of("a","\0")));
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void inheritedPathUsesOneCaseInsensitiveKey() {
        var env=new java.util.HashMap<>(Map.of("Path","old","blood4j_llvm_bin","llvm"));
        NativeRunner.configureEnvironment(env);
        assertEquals("llvm;old",env.get("Path"));
        assertFalse(env.containsKey("PATH"));
        assertEquals("blood4j_llvm_bin=llvm\0Path=llvm;old\0\0",WindowsJobProcess.environmentBlock(env));
    }
    @Test @Tag("native") @EnabledOnOs(OS.WINDOWS) @Timeout(value=25,unit=TimeUnit.SECONDS)
    void genuineFastOrphanCannotEscapeAndIndependentSentinelSurvives() throws Exception {
        // Independent sentinel is *never* admitted to the Job. It uses the same executable,
        // user and almost the same start time as the admitted fixture.
        var sentinel=new ProcessBuilder(command("sleep")).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            Path receipt=temp.resolve("orphan.txt");
            IOException leak=assertThrows(IOException.class,()->WindowsJobProcess.run(
                    command("spawn",receipt.toString()),temp,System.getenv(),Duration.ofSeconds(8),256*1024));
            assertTrue(leak.getMessage().contains("Job member"),leak.toString());
            assertTrue(Files.isRegularFile(receipt),"fixture actually spawned a detached child");
            assertOriginalEnded(receipt);
            assertTrue(sentinel.isAlive(),"unrelated process survived an orphan cleanup");
        }finally {sentinel.destroyForcibly();sentinel.waitFor(5,TimeUnit.SECONDS);}
    }

    @Test @Tag("native") @EnabledOnOs(OS.WINDOWS) @Timeout(value=20,unit=TimeUnit.SECONDS)
    void timeoutTerminatesEntireJobAndDoesNotTerminateIndependentSentinel() throws Exception {
        var sentinel=new ProcessBuilder(command("sleep")).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            Path receipt=temp.resolve("timeout.txt");
            IOException timeout=assertThrows(IOException.class,()->WindowsJobProcess.run(
                    command("spawn-and-wait",receipt.toString()),temp,System.getenv(),Duration.ofSeconds(3),256*1024));
            assertTrue(timeout.getMessage().contains("Timed out"),timeout.toString());
            assertTrue(Files.isRegularFile(receipt),"fixture must actually have spawned the child");
            assertOriginalEnded(receipt);
            assertTrue(sentinel.isAlive());
        }finally {sentinel.destroyForcibly();sentinel.waitFor(5,TimeUnit.SECONDS);}
    }

    @Test @Tag("native") @EnabledOnOs(OS.WINDOWS) @Timeout(value=15,unit=TimeUnit.SECONDS)
    void normalOutputArgvEnvironmentAndExitCode() throws Exception {
        var argv=command("echo","","a b","a\"b","trail\\","s\u00e3o");
        var env=new java.util.HashMap<>(System.getenv());env.put("B4J_GUARD_TEST","valor");
        var result=WindowsJobProcess.run(argv,temp,env,Duration.ofSeconds(8),4096);
        assertEquals(7,result.exitCode());
        assertEquals("|a b|a\"b|trail\\|s\u00e3o|valor",result.stdout());
        assertEquals("stderr",result.stderr());
        assertThrows(IOException.class,()->WindowsJobProcess.run(command("flood"),temp,
                System.getenv(),Duration.ofSeconds(8),16));
    }

    @Test @Tag("native") @EnabledOnOs(OS.WINDOWS) @Timeout(value=15,unit=TimeUnit.SECONDS)
    void explicitProcessBreakawayIsDenied() throws Exception {
        var result=WindowsJobProcess.run(command("breakaway"),temp,System.getenv(),Duration.ofSeconds(8),4096);
        assertEquals(0,result.exitCode(),result.stderr());
        assertEquals("blocked:5",result.stdout(),"Windows must deny explicit CREATE_BREAKAWAY_FROM_JOB");
    }

    @Test @Tag("native") @EnabledOnOs(OS.WINDOWS) @Timeout(value=25,unit=TimeUnit.SECONDS)
    void repeatedLaunchAndFailureDoNotAccumulateProcessHandles() throws Exception {
        var env=System.getenv();
        WindowsJobProcess.run(command("echo"),temp,env,Duration.ofSeconds(8),4096);
        int before=handleCount();
        for(int i=0;i<8;i++) {
            WindowsJobProcess.run(command("echo"),temp,env,Duration.ofSeconds(8),4096);
            assertThrows(IOException.class,()->WindowsJobProcess.run(command("flood"),temp,env,Duration.ofSeconds(8),16));
        }
        int after=handleCount();
        assertTrue(after<=before+2,"handle count grew from "+before+" to "+after);
        System.out.println("Native supervisor handle count before="+before+" after="+after);
    }

    @Test @Tag("native") @EnabledOnOs(OS.WINDOWS) @Timeout(value=20,unit=TimeUnit.SECONDS)
    void concurrentJobsWithSameExecutableRemainIndependent() throws Exception {
        var first=command("spawn",temp.resolve("concurrent.txt").toString());
        var second=command("echo-delay");
        var latch=new java.util.concurrent.CountDownLatch(1);
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
            var leak=pool.submit(()->{latch.await();return assertThrows(IOException.class,()->
                    WindowsJobProcess.run(first,temp,System.getenv(),Duration.ofSeconds(8),4096));});
            var success=pool.submit(()->{latch.await();return WindowsJobProcess.run(second,temp,System.getenv(),Duration.ofSeconds(8),4096);});
            latch.countDown();
            assertTrue(leak.get(10,TimeUnit.SECONDS).getMessage().contains("Job member"));
            var result=success.get(10,TimeUnit.SECONDS);
            assertEquals(0,result.exitCode(),result.stderr());
            assertEquals("survivor",result.stdout());
            assertOriginalEnded(temp.resolve("concurrent.txt"));
        }
    }

    private static int handleCount() throws Exception {
        try(var a=java.lang.foreign.Arena.ofConfined()){
            var l=java.lang.foreign.Linker.nativeLinker();
            var k=java.lang.foreign.SymbolLookup.libraryLookup("Kernel32.dll",a);
            var ptr=java.lang.foreign.ValueLayout.ADDRESS;
            var i32=java.lang.foreign.ValueLayout.JAVA_INT;
            var current=l.downcallHandle(k.find("GetCurrentProcess").orElseThrow(),
                    java.lang.foreign.FunctionDescriptor.of(ptr));
            var count=l.downcallHandle(k.find("GetProcessHandleCount").orElseThrow(),
                    java.lang.foreign.FunctionDescriptor.of(i32,ptr,ptr));
            var output=a.allocate(i32);
            if((int)count.invokeWithArguments(current.invokeWithArguments(),output)==0)
                throw new IOException("GetProcessHandleCount failed");
            return output.get(i32,0);
        }catch(Throwable t){throw new Exception("Handle count failed",t);}
    }
    private static List<String> command(String... args) throws Exception {
        String java=Path.of(System.getProperty("java.home"),"bin","java.exe").toString();
        String cp=Path.of(WindowsJobProcess.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                +System.getProperty("path.separator")
                +Path.of(WindowsJobFixture.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var command=new ArrayList<>(List.of(java,"-XX:ActiveProcessorCount=1","-Dfile.encoding=UTF-8","--enable-native-access=ALL-UNNAMED",
                "-cp",cp,WindowsJobFixture.class.getName()));
        command.addAll(List.of(args));return command;
    }

    private static void assertOriginalEnded(Path receipt)throws Exception{
        List<String> identity=Files.readAllLines(receipt);
        long pid=Long.parseLong(identity.getFirst());Instant time=Instant.parse(identity.get(1));
        for(int attempt=0;attempt<100;attempt++){
            var h=ProcessHandle.of(pid);
            if(h.isEmpty()||!h.get().isAlive()||h.get().info().startInstant().filter(t->!time.equals(t)).isPresent())return;
            Thread.sleep(20);
        }
        fail("the fixture's original child is still alive after Job cleanup");
    }
}

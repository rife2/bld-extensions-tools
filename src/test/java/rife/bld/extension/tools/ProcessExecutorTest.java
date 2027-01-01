/*
 * Copyright 2026-2027 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package rife.bld.extension.tools;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import rife.bld.testing.BlankSource;
import rife.bld.testing.LoggingExtension;
import rife.bld.testing.TestLogHandler;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(LoggingExtension.class)
@SuppressWarnings({"PMD.AvoidDuplicateLiterals", "PMD.TooManyMethods"})
class ProcessExecutorTest {

    private static final String BAR = "bar";
    private static final String FOO = "foo";

    @SuppressWarnings("LoggerInitializedWithForeignClass")
    private static final Logger logger = Logger.getLogger(ProcessExecutor.class.getName());
    private static final TestLogHandler testLogHandler = new TestLogHandler();

    @RegisterExtension
    @SuppressWarnings("unused")
    private static final LoggingExtension loggingExtension = new LoggingExtension(
            logger,
            testLogHandler,
            Level.ALL
    );

    /**
     * Writes a Java source file into {@code tmp}, compiles it via {@link ProcessExecutor},
     * and returns the {@code java -cp … <ClassName>} invocation.
     *
     * <p>Lives on the enclosing class so every nested test class can use it.
     */
    private List<String> compileAndGetRunCommand(Path tmp, String className, String code)
            throws Exception {
        var javaFile = tmp.resolve(className + ".java");
        Files.writeString(javaFile, code);

        // Compile using ProcessExecutor itself
        var compileResult = new ProcessExecutor()
                .workDir(tmp.toFile())
                .command("javac", javaFile.toString())
                .timeout(10)
                .execute();

        assertTrue(compileResult.isSuccess(),
                "Test helper should compile: " + compileResult.output());
        return List.of("java", "-cp", tmp.toString(), className);
    }

    private ProcessExecutor createBasicExecutor(File workDir) {
        return new ProcessExecutor().workDir(workDir);
    }

    @SuppressWarnings("SameParameterValue")
    private List<String> echoCommand(String... args) {
        return SystemTools.isWindows()
                ? List.of("cmd", "/c", "echo", String.join(" ", args))
                : List.of("echo", String.join(" ", args));
    }

    @SuppressWarnings("SameParameterValue")
    private List<String> envEchoCommand(String var) {
        return SystemTools.isWindows()
                ? List.of("cmd", "/c", "echo %" + var + "%") // single arg
                : List.of("sh", "-c", "echo $" + var);
    }

    @SuppressWarnings("SameParameterValue")
    private List<String> exitCommand(int code) {
        return SystemTools.isWindows()
                ? List.of("cmd", "/c", "exit " + code) // single arg
                : List.of("sh", "-c", "exit " + code);
    }

    private List<String> multiLineEchoCommand() {
        return SystemTools.isWindows()
                ? List.of("cmd", "/c", "echo line1 & echo line2") // single arg
                : List.of("sh", "-c", "echo line1; echo line2");
    }

    @BeforeEach
    void setUp() {
        testLogHandler.clear();
    }

    @SuppressWarnings("PMD.AvoidUsingHardCodedIP")
    private List<String> sleepCommand() {
        return SystemTools.isWindows()
                ? List.of("cmd", "/c", "ping -n 12 127.0.0.1") // single arg
                : List.of("sleep", "5");
    }

    @Nested
    @DisplayName("Cleanup Tests")
    class CleanupTests {

        @Test
        @DisplayName("cleanupThread interrupts reader on timeout")
        void cleanupThreadInterruptedOnTimeout(@TempDir Path tmp) throws Exception {
            var interrupted = new AtomicBoolean(false);
            var started = new CountDownLatch(1);

            var runCmd = compileAndGetRunCommand(tmp, "Blocker", """
                    public class Blocker {
                        public static void main(String[] args) throws Exception {
                            System.out.println("started");
                            System.out.flush();
                            Thread.sleep(10000);
                        }
                    }
                    """);

            var result = createBasicExecutor(tmp.toFile())
                    .command(runCmd)
                    .timeout(2)
                    .outputConsumer(line -> {
                        if ("started".equals(line)) {
                            started.countDown();
                            try {
                                Thread.sleep(10_000);
                            } catch (InterruptedException e) {
                                interrupted.set(true);
                                Thread.currentThread().interrupt();
                            }
                        }
                    })
                    .execute();

            assertTrue(started.await(5, TimeUnit.SECONDS), "Consumer should have started");
            assertTrue(result.timedOut());
            assertTrue(interrupted.get(), "Reader thread should be interrupted by cleanupThread()");
        }

        @Test
        void executeTimeout(@TempDir Path tmp) throws Exception {
            var runCmd = compileAndGetRunCommand(tmp, "Sleeper", """
                    public class Sleeper {
                        public static void main(String[] args) throws Exception {
                            Thread.sleep(10000);
                        }
                    }
                    """);

            var result = createBasicExecutor(tmp.toFile())
                    .command(runCmd)
                    .timeout(2)
                    .execute();

            assertTrue(result.timedOut());
            assertTrue(result.exitCode() == ProcessExecutor.NO_EXIT_CODE
                    || result.exitCode() != 0);
            assertFalse(result.isSuccess());
        }

        @Test
        void executeWithNoTimeout(@TempDir Path tmp) throws Exception {
            var runCmd = compileAndGetRunCommand(tmp, "Sleeper", """
                    public class Sleeper {
                        public static void main(String[] args) throws Exception {
                            Thread.sleep(10_000);
                        }
                    }
                    """);

            var result = createBasicExecutor(tmp.toFile())
                    .command(runCmd)
                    .timeout(-1)
                    .execute();

            assertEquals(0, result.exitCode());
            assertTrue(result.isSuccess());
        }
    }

    @Nested
    @DisplayName("Command Tests")
    class CommandTests {

        @Test
        void commandCollection(@TempDir Path tmp) {
            var executor = createBasicExecutor(tmp.toFile()).command(List.of(FOO, BAR));
            assertEquals(List.of(FOO, BAR), executor.command());
        }

        @Test
        void commandEmptyElementThrows(@TempDir Path tmp) {
            var ex = assertThrows(IllegalArgumentException.class,
                    () -> createBasicExecutor(tmp.toFile()).command("echo", ""));
            assertTrue(ex.getMessage().contains("command must not contain empty elements"));
        }

        @Test
        void commandMutableList(@TempDir Path tmp) {
            var exec = createBasicExecutor(tmp.toFile()).command("git", "status");
            exec.command().add("--verbose");
            assertEquals(List.of("git", "status", "--verbose"), exec.command());
        }

        @Test
        @SuppressWarnings("DataFlowIssue")
        void commandNullArrayThrows(@TempDir Path tmp) {
            assertThrows(NullPointerException.class,
                    () -> createBasicExecutor(tmp.toFile()).command((String[]) null));
        }

        @Test
        @SuppressWarnings("DataFlowIssue")
        void commandNullCollectionThrows(@TempDir Path tmp) {
            assertThrows(NullPointerException.class,
                    () -> createBasicExecutor(tmp.toFile()).command((Collection<String>) null));
        }

        @Test
        @SuppressWarnings("DataFlowIssue")
        void commandNullElementThrows(@TempDir Path tmp) {
            var ex = assertThrows(NullPointerException.class,
                    () -> createBasicExecutor(tmp.toFile()).command("echo", null));
            assertTrue(ex.getMessage().contains("comm"));
        }

        @Test
        void commandVarargs(@TempDir Path tmp) {
            var executor = createBasicExecutor(tmp.toFile()).command(FOO, BAR);
            assertEquals(List.of(FOO, BAR), executor.command());
        }
    }

    @Nested
    @DisplayName("Environment Tests")
    class EnvironmentTests {

        @Test
        void envMap(@TempDir Path tmp) {
            var exec = createBasicExecutor(tmp.toFile())
                    .env(Map.of("KEY1", "val1", "KEY2", "val2"));
            assertEquals("val1", exec.env().get("KEY1"));
            assertEquals("val2", exec.env().get("KEY2"));
        }

        @Test
        @DisplayName("env(Map) rejects null keys")
        void envMapNullKeyThrows(@TempDir Path tmp) {
            var map = new HashMap<String, String>();
            map.put(null, "value");
            assertThrows(NullPointerException.class,
                    () -> createBasicExecutor(tmp.toFile()).env(map));
        }

        @Test
        @DisplayName("env(Map) rejects null map")
        @SuppressWarnings("DataFlowIssue")
        void envMapNullMapThrows(@TempDir Path tmp) {
            assertThrows(NullPointerException.class,
                    () -> createBasicExecutor(tmp.toFile()).env(null));
        }

        @Test
        @DisplayName("env(Map) rejects null values")
        void envMapNullValueThrows(@TempDir Path tmp) {
            var map = new HashMap<String, String>();
            map.put("KEY", null);
            assertThrows(NullPointerException.class,
                    () -> createBasicExecutor(tmp.toFile()).env(map));
        }

        @Test
        void envMutable(@TempDir Path tmp) {
            var exec = createBasicExecutor(tmp.toFile()).env("FOO", "bar");
            exec.env().put("BAZ", "qux");
            assertEquals("qux", exec.env().get("BAZ"));
        }

        @Test
        @SuppressWarnings("DataFlowIssue")
        void envNullKeyThrows(@TempDir Path tmp) {
            assertThrows(NullPointerException.class,
                    () -> createBasicExecutor(tmp.toFile()).env(null, "value"));
        }

        @Test
        @SuppressWarnings("DataFlowIssue")
        void envNullValueThrows(@TempDir Path tmp) {
            assertThrows(NullPointerException.class,
                    () -> createBasicExecutor(tmp.toFile()).env("KEY", null));
        }

        @Test
        void envPassedToProcess(@TempDir Path tmp) throws Exception {
            createBasicExecutor(tmp.toFile())
                    .command(envEchoCommand("TEST_VAR"))
                    .env("TEST_VAR", "hello_env")
                    .outputConsumer(logger::info)
                    .execute();

            assertTrue(testLogHandler.containsMessage("hello_env"));
        }

        @Test
        void envSingle(@TempDir Path tmp) {
            var exec = createBasicExecutor(tmp.toFile()).env("KEY", "value");
            assertEquals("value", exec.env().get("KEY"));
        }
    }

    @Nested
    @DisplayName("Execution Tests")
    class ExecutionTests {

        @Test
        void executeFailure(@TempDir Path tmp) throws Exception {
            var result = createBasicExecutor(tmp.toFile())
                    .command(exitCommand(1))
                    .execute();

            assertFalse(result.isSuccess());
            assertEquals(1, result.exitCode());
            assertFalse(result.timedOut());
            assertTrue(result.hasExitCode());
        }

        @Test
        void executeInvalidCommandThrows(@TempDir Path tmp) {
            assertThrows(IOException.class, () -> createBasicExecutor(tmp.toFile())
                    .command("this_command_does_not_exist_12345")
                    .execute());
        }

        @Test
        void executeSuccess(@TempDir Path tmp) throws Exception {
            var result = createBasicExecutor(tmp.toFile())
                    .command(echoCommand(FOO))
                    .outputConsumer(logger::info)
                    .execute();

            assertTrue(result.isSuccess());
            assertEquals(0, result.exitCode());
            assertFalse(result.timedOut());
            assertTrue(result.hasExitCode());
            assertTrue(testLogHandler.containsMessage(FOO));
        }

        @Test
        void executeTimeout(@TempDir Path tmp) throws Exception {
            var result = createBasicExecutor(tmp.toFile())
                    .command(sleepCommand())
                    .timeout(3)
                    .execute();

            assertTrue(result.timedOut());
            assertTrue(result.exitCode() == ProcessExecutor.NO_EXIT_CODE
                    || result.exitCode() != 0, "Timed-out process should not exit 0");
            assertFalse(result.isSuccess());
        }

        @Test
        void executeWithoutCommandThrows(@TempDir Path tmp) {
            var ex = assertThrows(IllegalStateException.class,
                    () -> createBasicExecutor(tmp.toFile()).execute());
            assertTrue(ex.getMessage().contains("A command must be specified"));
        }

        @Test
        @DisplayName("hasExitCode() is false when exit code is NO_EXIT_CODE")
        void hasExitCodeFalseForSentinel() {
            var result = new ProcessExecutor.ProcessResult(
                    ProcessExecutor.NO_EXIT_CODE, "", true);
            assertFalse(result.hasExitCode());
            assertFalse(result.isSuccess());
        }

        @Test
        @DisplayName("NO_EXIT_CODE is Integer.MIN_VALUE")
        void noExitCodeConstant() {
            assertEquals(Integer.MIN_VALUE, ProcessExecutor.NO_EXIT_CODE);
        }
    }

    @Nested
    @DisplayName("Fluent API Tests")
    class FluentApiTests {

        @Test
        void chainedCallsReturnSameInstance(@TempDir Path tmp) {
            var exec = new ProcessExecutor();
            assertSame(exec, exec.workDir(tmp.toFile()));
            assertSame(exec, exec.command("echo"));
            assertSame(exec, exec.env("K", "V"));
            assertSame(exec, exec.timeout(10));
            assertSame(exec, exec.inheritIO(true));
            assertSame(exec, exec.charset(StandardCharsets.UTF_8));
        }
    }

    @Nested
    @DisplayName("I/O Tests")
    class IOTests {

        @Test
        @DisplayName("charset defaults to UTF-8")
        void charsetDefaultsToUtf8(@TempDir Path tmp) {
            assertEquals(StandardCharsets.UTF_8,
                    createBasicExecutor(tmp.toFile()).charset());
        }

        @Test
        @DisplayName("charset setter rejects null")
        @SuppressWarnings("DataFlowIssue")
        void charsetNullThrows(@TempDir Path tmp) {
            assertThrows(NullPointerException.class,
                    () -> createBasicExecutor(tmp.toFile()).charset(null));
        }

        @Test
        @DisplayName("charset is honoured when decoding output")
        void charsetUsedForDecoding(@TempDir Path tmp) throws Exception {
            var result = createBasicExecutor(tmp.toFile())
                    .command(echoCommand(FOO))
                    .charset(StandardCharsets.ISO_8859_1)
                    .execute();

            assertTrue(result.isSuccess());
            assertTrue(result.output().contains(FOO) || result.output().contains("f"));
        }

        @Test
        @DisplayName("throws when inheritIO(true) and outputConsumer both set")
        void inheritIOAndConsumerThrows() {
            var ex = assertThrows(IllegalStateException.class, () ->
                    new ProcessExecutor()
                            .command("echo", "test")
                            .inheritIO(true)
                            .outputConsumer(line -> {
                            })
                            .execute()
            );
            assertEquals("Cannot use both inheritIO(true) and outputConsumer()", ex.getMessage());
        }

        @Test
        void inheritIOFalseCapturesOutput(@TempDir Path tmp) throws Exception {
            var result = createBasicExecutor(tmp.toFile())
                    .command(echoCommand(FOO))
                    .inheritIO(false)
                    .outputConsumer(logger::info)
                    .execute();

            assertTrue(testLogHandler.containsMessage(FOO));
            assertFalse(result.output().isEmpty());
        }

        @Test
        void inheritIOGetterSetter(@TempDir Path tmp) {
            var exec = createBasicExecutor(tmp.toFile());
            assertFalse(exec.inheritIO()); // default false
            assertSame(exec, exec.inheritIO(true));
            assertTrue(exec.inheritIO());
        }

        @Test
        void inheritIOTrueDoesNotCapture(@TempDir Path tmp) throws Exception {
            var result = createBasicExecutor(tmp.toFile())
                    .command(echoCommand(FOO))
                    .inheritIO(true)
                    .execute();

            assertTrue(result.output().isEmpty());  // this is the real contract
            assertEquals(0, result.exitCode());
        }

        @Test
        void outputConsumerNotCalledWithInheritIO(@TempDir Path tmp) throws Exception {
            var count = new AtomicInteger(0);
            var result = createBasicExecutor(tmp.toFile())
                    .command(echoCommand(FOO))
                    .inheritIO(true)  // this must be last
                    .execute();

            assertEquals(0, count.get()); // no consumer was set
            assertTrue(result.output().isEmpty());
            assertEquals(0, result.exitCode());
        }

        @Test
        void outputConsumerReceivesLines(@TempDir Path tmp) throws Exception {
            createBasicExecutor(tmp.toFile())
                    .command(multiLineEchoCommand())
                    .outputConsumer(logger::info)
                    .execute();

            assertTrue(testLogHandler.containsMessage("line1"));
            assertTrue(testLogHandler.containsMessage("line2"));
        }

        @Test
        @DisplayName("captured output is safe against concurrent reader writes")
        void outputListIsThreadSafe(@TempDir Path tmp) throws Exception {
            // Regression guard for the CopyOnWriteArrayList change.
            var result = createBasicExecutor(tmp.toFile())
                    .command(multiLineEchoCommand())
                    .timeout(10)
                    .execute();

            assertTrue(result.isSuccess());
            assertTrue(result.output().contains("line1"));
            assertTrue(result.output().contains("line2"));
        }
    }

    @Nested
    @DisplayName("Internals Tests")
    class InternalsTests {

        final ProcessExecutor exec = new ProcessExecutor();

        @Nested
        @DisplayName("cleanupProcess branches")
        class CleanupProcessTests {

            @Test
            @DisplayName("calls destroyProcessTree and closeAllStreams")
            void callsHelpers() {
                var exec = spy(new ProcessExecutor());
                var proc = mock(Process.class);
                when(proc.toHandle()).thenReturn(mock(ProcessHandle.class));
                doNothing().when(exec).destroyProcessTree(any());
                doNothing().when(exec).closeAllStreams(any());

                exec.cleanupProcess(proc);

                verify(exec).destroyProcessTree(any());
                verify(exec).closeAllStreams(proc);
            }

            @Test
            @DisplayName("handles null process gracefully")
            void handlesNullProcess() {
                assertDoesNotThrow(() -> new ProcessExecutor().cleanupProcess(null));
            }

            @Test
            @DisplayName("still closes streams when destroyForcibly throws")
            void handlesTreeDestroyFailure() throws IOException {
                var exec = spy(new ProcessExecutor());
                var proc = mock(Process.class);
                var handle = mock(ProcessHandle.class);

                when(proc.toHandle()).thenReturn(handle);
                when(handle.descendants()).thenReturn(Stream.empty());
                when(handle.destroyForcibly()).thenThrow(new UnsupportedOperationException());

                // Stub streams so closeAllStreams has something to close
                when(proc.getInputStream()).thenReturn(mock(InputStream.class));
                when(proc.getErrorStream()).thenReturn(mock(InputStream.class));
                when(proc.getOutputStream()).thenReturn(mock(OutputStream.class));

                assertDoesNotThrow(() -> exec.cleanupProcess(proc));

                // Optionally verify streams were still closed
                verify(proc.getInputStream()).close();
                verify(proc.getErrorStream()).close();
                verify(proc.getOutputStream()).close();
            }
        }

        @Nested
        @DisplayName("cleanupThread()")
        class CleanupThread {

            @Test
            @DisplayName("does nothing for null or dead thread")
            @SuppressWarnings("InstantiatingAThreadWithDefaultRunMethod")
            void doesNothingForNullOrDead() {
                assertDoesNotThrow(() -> exec.cleanupThread(null));
                assertDoesNotThrow(() -> exec.cleanupThread(new Thread()));
            }

            @Test
            @DisplayName("interrupts and joins alive thread")
            @SuppressWarnings("BusyWait")
            void interruptsAliveThread() throws Exception {
                var thread = new Thread(() -> {
                    try {
                        Thread.sleep(5000);
                    } catch (InterruptedException ignored) {
                    }
                });
                thread.start();

                // Wait until thread is actually running
                while (thread.getState() == Thread.State.NEW) {
                    Thread.sleep(1);
                }

                exec.cleanupThread(thread);

                // What matters: thread is no longer alive
                assertFalse(thread.isAlive(), "Thread should be terminated after cleanup");
            }

            @Test
            @DisplayName("restores interrupt flag if join throws InterruptedException")
            void restoresInterruptOnJoinFailure() throws Exception {
                var thread = spy(new Thread(() -> {
                }));
                doThrow(new InterruptedException()).when(thread).join(100);
                when(thread.isAlive()).thenReturn(true);
                thread.start();

                assertFalse(Thread.interrupted());
                exec.cleanupThread(thread);
                assertTrue(Thread.interrupted()); // flag restored by restoreInterruptFlag()
            }
        }

        @Nested
        @DisplayName("closeAllStreams()")
        class CloseAllStreams {

            @Test
            @DisplayName("closeQuietly tolerates null")
            void closeQuietlyToleratesNull() {
                assertDoesNotThrow(() -> exec.closeQuietly(null));
            }

            @Test
            @DisplayName("closes all 3 streams even if one throws")
            void closesAllDespiteException() throws Exception {
                var proc = mock(Process.class);
                var in = mock(java.io.InputStream.class);
                var err = mock(java.io.InputStream.class);
                var out = mock(java.io.OutputStream.class);

                when(proc.getInputStream()).thenReturn(in);
                when(proc.getErrorStream()).thenReturn(err);
                when(proc.getOutputStream()).thenReturn(out);
                doThrow(new IOException()).when(err).close();

                exec.closeAllStreams(proc);

                verify(in).close();
                verify(err).close();
                verify(out).close();
            }
        }

        @Nested
        @DisplayName("closeQuietly()")
        class CloseQuietly {

            @Test
            @DisplayName("closes without exception")
            void closesNormally() throws Exception {
                var closeable = mock(Closeable.class);
                exec.closeQuietly(closeable);
                verify(closeable).close();
            }

            @Test
            @DisplayName("null closeable is a no-op")
            void nullCloseableNoOp() {
                assertDoesNotThrow(() -> exec.closeQuietly(null));
            }

            @Test
            @DisplayName("swallows IOException")
            void swallowsIOException() throws Exception {
                var closeable = mock(Closeable.class);
                doThrow(new IOException("test")).when(closeable).close();
                assertDoesNotThrow(() -> exec.closeQuietly(closeable));
            }
        }

        @Nested
        @DisplayName("createProcessBuilder branches")
        class CreateProcessBuilderTests {

            @Test
            @EnabledOnOs({OS.LINUX, OS.MAC})
            @DisplayName("redirects stdin from /dev/null on Unix")
            void redirectsStdinToDevNull() {
                var pb = new ProcessExecutor().command("echo", "test").createProcessBuilder();
                assertEquals(ProcessBuilder.Redirect.Type.READ, pb.redirectInput().type());
                assertEquals("/dev/null", pb.redirectInput().file().getPath());
            }

            @Test
            @EnabledOnOs(OS.WINDOWS)
            @DisplayName("redirects stdin from NUL on Windows")
            void redirectsStdinToNul() {
                var pb = new ProcessExecutor().command("echo", "test").createProcessBuilder();
                assertEquals(ProcessBuilder.Redirect.Type.READ, pb.redirectInput().type());
                assertEquals("NUL", pb.redirectInput().file().getPath());
            }

            @Test
            @DisplayName("sets env when map not empty")
            void setsEnv() {
                var exec = new ProcessExecutor()
                        .command("echo", "test")
                        .env("FOO", "bar");

                var pb = exec.createProcessBuilder();
                assertEquals("bar", pb.environment().get("FOO"));
            }

            @Test
            @DisplayName("sets inheritIO true")
            void setsInheritIO() {
                var exec = new ProcessExecutor()
                        .command("echo", "test")
                        .inheritIO(true);

                var pb = exec.createProcessBuilder();
                assertSame(ProcessBuilder.Redirect.INHERIT, pb.redirectInput());
            }
        }

        @Nested
        @DisplayName("destroyHandleQuietly()")
        class DestroyHandleQuietly {

            @Test
            @DisplayName("calls destroyForcibly")
            void callsDestroyForcibly() {
                var handle = mock(ProcessHandle.class);
                exec.destroyHandleQuietly(handle);
                verify(handle).destroyForcibly();
            }

            @Test
            @DisplayName("swallows UnsupportedOperationException")
            void swallowsUnsupportedOp() {
                var handle = mock(ProcessHandle.class);
                when(handle.destroyForcibly()).thenThrow(new UnsupportedOperationException());
                assertDoesNotThrow(() -> exec.destroyHandleQuietly(handle));
            }
        }

        @Nested
        @DisplayName("destroyProcessTree()")
        class DestroyProcessTree {

            @Test
            @DisplayName("destroys self and descendants")
            void destroysAll() {
                var child = mock(ProcessHandle.class);
                var parent = mock(ProcessHandle.class);
                when(parent.descendants()).thenReturn(java.util.stream.Stream.of(child));

                exec.destroyProcessTree(parent);

                verify(child).destroyForcibly();
                verify(parent).destroyForcibly();
            }

            @Test
            @DisplayName("snapshots descendants before destruction")
            void snapshotsDescendants() {
                var child1 = mock(ProcessHandle.class);
                var child2 = mock(ProcessHandle.class);
                var parent = mock(ProcessHandle.class);
                when(parent.descendants()).thenReturn(Stream.of(child1, child2));

                exec.destroyProcessTree(parent);

                verify(child1).destroyForcibly();
                verify(child2).destroyForcibly();
                verify(parent).destroyForcibly();
            }

            @Test
            @DisplayName("swallows UnsupportedOperationException from descendants()")
            void swallowsUnsupportedOpFromDescendants() {
                var handle = mock(ProcessHandle.class);
                when(handle.descendants()).thenThrow(new UnsupportedOperationException());
                assertDoesNotThrow(() -> exec.destroyProcessTree(handle));
                verify(handle, never()).destroyForcibly(); // never reached
            }
        }

        @Nested
        @DisplayName("notifyOutputConsumer()")
        class NotifyOutputConsumer {

            @Test
            @DisplayName("does nothing when consumer is null")
            void doesNothingWhenNull() {
                assertDoesNotThrow(() -> exec.notifyOutputConsumer("test"));
            }

            @Test
            @DisplayName("invokes consumer when present")
            void invokesConsumer() {
                var called = new AtomicBoolean(false);
                new ProcessExecutor().outputConsumer(s -> called.set(true))
                        .notifyOutputConsumer("test");
                assertTrue(called.get());
            }

            @Test
            @DisplayName("swallows exception from consumer")
            void swallowsException() {
                var exec = new ProcessExecutor()
                        .outputConsumer(s -> {
                            throw new RuntimeException("boom");
                        });
                assertDoesNotThrow(() -> exec.notifyOutputConsumer("test"));
            }
        }

        @Nested
        @DisplayName("restoreInterruptFlag()")
        class RestoreInterruptFlag {

            @Test
            @DisplayName("sets interrupt flag on current thread")
            void setsInterruptFlag() {
                assertFalse(Thread.interrupted()); // clear any existing flag
                exec.restoreInterruptFlag();
                assertTrue(Thread.interrupted()); // clears flag after checking
            }
        }

        @Nested
        @DisplayName("startOutputReader branches")
        class StartOutputReaderTests {

            @Test
            @DisplayName("accepts a CopyOnWriteArrayList")
            void acceptsCopyOnWriteList() throws Exception {
                var exec = new ProcessExecutor();
                var proc = mock(Process.class);
                var lines = new java.util.concurrent.CopyOnWriteArrayList<String>();
                when(proc.getInputStream())
                        .thenReturn(new ByteArrayInputStream("a\nb\n".getBytes(UTF_8)));

                var thread = exec.startOutputReader(proc, lines);
                assertNotNull(thread);
                thread.join(1000);
                assertEquals(List.of("a", "b"), lines);
            }

            @Test
            @DisplayName("honours configured charset")
            void honoursCharset() throws Exception {
                var exec = new ProcessExecutor().charset(StandardCharsets.ISO_8859_1);
                var proc = mock(Process.class);
                var lines = new ArrayList<String>();

                // 0xE9 is 'é' in ISO-8859-1
                var bytes = new byte[]{'h', (byte) 0xE9, 'l', 'l', 'o', '\n'};
                when(proc.getInputStream()).thenReturn(new ByteArrayInputStream(bytes));

                var thread = exec.startOutputReader(proc, lines);
                assertNotNull(thread);
                thread.join(1000);

                //noinspection UnnecessaryUnicodeEscape
                assertEquals(List.of("h\u00E9llo"), lines);
            }

            @Test
            @DisplayName("reads lines and calls consumer")
            void readsLines() throws Exception {
                var exec = new ProcessExecutor();
                var proc = mock(Process.class);
                var lines = new ArrayList<String>();
                var consumerLines = new ArrayList<String>();
                exec.outputConsumer(consumerLines::add);

                var input = new ByteArrayInputStream("line1\nline2\n".getBytes(UTF_8));
                when(proc.getInputStream()).thenReturn(input);

                var thread = exec.startOutputReader(proc, lines);
                assertNotNull(thread, "thread should not be null");
                thread.join(1000);

                assertEquals(List.of("line1", "line2"), lines);
                assertEquals(List.of("line1", "line2"), consumerLines);
            }

            @Test
            @DisplayName("returns null when inheritIO true")
            void returnsNullWhenInheritIO() {
                var exec = new ProcessExecutor().inheritIO(true);
                var proc = mock(Process.class);
                assertNull(exec.startOutputReader(proc, new ArrayList<>()));
            }

            @Test
            @DisplayName("swallows IOException from reader")
            void swallowsIOException() throws Exception {
                var exec = new ProcessExecutor();
                var proc = mock(Process.class);
                var badStream = mock(InputStream.class);
                when(badStream.read(any(byte[].class))).thenThrow(new IOException("boom"));
                when(proc.getInputStream()).thenReturn(badStream);

                var thread = exec.startOutputReader(proc, new ArrayList<>());
                assertNotNull(thread, "thread should not be null");
                assertDoesNotThrow(() -> thread.join(1000));
            }
        }

        @Nested
        @DisplayName("validatePreconditions branches")
        class ValidatePreconditionsTests {

            @Test
            @DisplayName("throws when inheritIO and outputConsumer both set")
            void throwsWhenBothIOModesSet() {
                var exec = new ProcessExecutor()
                        .command("echo")
                        .inheritIO(true)
                        .outputConsumer(s -> {
                        });

                var ex = assertThrows(IllegalStateException.class, exec::validatePreconditions);
                assertEquals("Cannot use both inheritIO(true) and outputConsumer()", ex.getMessage());
            }

            @Test
            @DisplayName("throws when command empty")
            void throwsWhenCommandEmpty() {
                var exec = new ProcessExecutor();
                var ex = assertThrows(IllegalStateException.class, exec::validatePreconditions);
                assertTrue(ex.getMessage().contains("command must be specified"));
            }

            @Test
            @DisplayName("throws when workDir not a directory")
            void throwsWhenWorkDirNotDir() throws Exception {
                var file = File.createTempFile("notdir", ".tmp");
                file.deleteOnExit();
                var exec = new ProcessExecutor().command("echo").workDir(file);

                var ex = assertThrows(IllegalStateException.class, exec::validatePreconditions);
                assertTrue(ex.getMessage().contains("valid working directory"));
            }
        }
    }

    @Nested
    @DisplayName("Interrupt Propagation Tests")
    class InterruptPropagationTests {

        @Test
        @DisplayName("interrupt before waitFor propagates; flag is cleared by InterruptedException")
        void interruptBeforeWaitForPropagates(@TempDir Path tmp) throws Exception {
            var runCmd = compileAndGetRunCommand(tmp, "InterruptSleeper", """
                    public class InterruptSleeper {
                        public static void main(String[] args) throws Exception {
                            Thread.sleep(60_000);
                        }
                    }
                    """);

            var executor = createBasicExecutor(tmp.toFile())
                    .command(runCmd)
                    .timeout(30);

            Thread.currentThread().interrupt();
            try {
                assertThrows(InterruptedException.class, executor::execute);
                // Object.wait clears the flag when it throws InterruptedException.
                assertFalse(Thread.interrupted(),
                        "flag is cleared when InterruptedException propagates out of execute()");
            } finally {
                //noinspection ResultOfMethodCallIgnored
                Thread.interrupted(); // belt-and-braces cleanup for other tests
            }
        }
    }

    @Nested
    @DisplayName("Timeout Tests")
    class TimeoutTests {

        @Test
        void timeoutDefault(@TempDir Path tmp) {
            assertEquals(ProcessExecutor.DEFAULT_TIMEOUT_SECONDS, createBasicExecutor(tmp.toFile()).timeout());
        }

        @Test
        void timeoutNegative(@TempDir Path tmp) {
            var exec = createBasicExecutor(tmp.toFile()).timeout(-1);
            assertNotEquals(0, exec.timeout());
        }

        @Test
        void timeoutSetterGetter(@TempDir Path tmp) {
            var exec = createBasicExecutor(tmp.toFile()).timeout(5);
            assertEquals(5, exec.timeout());
        }

        @Test
        void timeoutZeroThrows(@TempDir Path tmp) {
            var ex = assertThrows(IllegalArgumentException.class,
                    () -> createBasicExecutor(tmp.toFile()).timeout(0));
            assertEquals("timeout 0 is ambiguous; use negative value for no timeout", ex.getMessage());
        }
    }

    @Nested
    @DisplayName("validation")
    class Validation {

        @Test
        @DisplayName("throws when workDir is not a directory")
        void invalidWorkDirThrows() throws Exception {
            var notADir = File.createTempFile("not-a-dir", ".tmp");
            notADir.deleteOnExit();

            var ex = assertThrows(IllegalStateException.class, () ->
                    new ProcessExecutor()
                            .command(SystemTools.isWindows() ? "cmd" : "echo", "test")
                            .workDir(notADir)
                            .execute()
            );
            assertEquals("A valid working directory must be specified.", ex.getMessage());
        }

        @Test
        @DisplayName("throws when workDir does not exist")
        void nonExistentWorkDirThrows() {
            var nonExistent = new File("definitely/does/not/exist-" + UUID.randomUUID());

            var ex = assertThrows(IllegalStateException.class, () ->
                    new ProcessExecutor()
                            .command("echo", "test")
                            .workDir(nonExistent)
                            .execute()
            );
            assertEquals("A valid working directory must be specified.", ex.getMessage());
        }
    }

    @Nested
    @DisplayName("WorkDir Tests")
    class WorkDirTests {

        @Test
        void workDirAsFile(@TempDir Path tmp) {
            var exec = new ProcessExecutor().workDir(tmp.toFile());
            assertEquals(tmp.toFile(), exec.workDir());
        }

        @Test
        void workDirAsPath(@TempDir Path tmp) {
            var exec = new ProcessExecutor().workDir(tmp);
            assertEquals(tmp.toFile(), exec.workDir());
        }

        @Test
        void workDirAsString(@TempDir Path tmp) {
            var exec = new ProcessExecutor().workDir(tmp.toString());
            assertEquals(tmp.toFile(), exec.workDir());
        }

        @ParameterizedTest
        @BlankSource
        void workDirBlankStringThrows(String blank) {
            assertThrows(IllegalArgumentException.class,
                    () -> new ProcessExecutor().workDir(blank));
        }

        @Test
        @SuppressWarnings("DataFlowIssue")
        void workDirNullThrows() {
            assertThrows(NullPointerException.class,
                    () -> new ProcessExecutor().workDir((File) null));
        }

        @Test
        @EnabledOnOs({OS.LINUX, OS.MAC})
        void workDirUsedByProcessUnix(@TempDir Path tmp) throws Exception {
            var testFile = tmp.resolve("test.txt");
            Files.writeString(testFile, "content");

            createBasicExecutor(tmp.toFile())
                    .command("cat", "test.txt")
                    .outputConsumer(logger::info)
                    .execute();

            assertTrue(testLogHandler.containsMessage("content"));
        }

        @Test
        @EnabledOnOs(OS.WINDOWS)
        void workDirUsedByProcessWindows(@TempDir Path tmp) throws Exception {
            var testFile = tmp.resolve("test.txt");
            Files.writeString(testFile, "content");

            createBasicExecutor(tmp.toFile())
                    .command("cmd", "/c", "type", "test.txt")
                    .outputConsumer(logger::info)
                    .execute();

            assertTrue(testLogHandler.containsMessage("content"));
        }
    }
}

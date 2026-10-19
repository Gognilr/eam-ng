package com.plant.eam.print.infra;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.common.api.BizException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.*;

class PdfProcessRunnerTest {
    @org.junit.jupiter.api.io.TempDir Path directory;

    @Test
    @DisplayName("PDF 子进程整体超时终止，不返回部分输出；命令不包含票面正文")
    void timeoutRejectsIncompleteOutputAndReapsWorker() throws Exception {
        var pidFile = directory.resolve("controlled-worker.pid");
        var executable =
                Path.of(
                                System.getProperty("java.home"),
                                "bin",
                                System.getProperty("os.name").startsWith("Windows")
                                        ? "java.exe"
                                        : "java")
                        .toString();
        var command =
                List.of(
                        executable,
                        "-cp",
                        System.getProperty("java.class.path"),
                        BlockingWorker.class.getName(),
                        pidFile.toString());
        long started = System.nanoTime();
        assertThatThrownBy(
                        () ->
                                new PdfProcessRunner()
                                        .execute(
                                                command,
                                                "controlled-html"
                                                        .getBytes(
                                                                java.nio.charset.StandardCharsets
                                                                        .UTF_8),
                                                3))
                .isInstanceOf(BizException.class);
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - started))
                .isLessThan(java.time.Duration.ofSeconds(10));
        assertThat(pidFile).exists();
        long pid = Long.parseLong(java.nio.file.Files.readString(pidFile));
        assertThat(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false)).isFalse();
    }

    public static class BlockingWorker {
        public static void main(String[] args) throws Exception {
            java.nio.file.Files.writeString(
                    Path.of(args[0]), Long.toString(ProcessHandle.current().pid()));
            System.out.write("partial".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            System.out.flush();
            Thread.sleep(30000);
        }
    }
}

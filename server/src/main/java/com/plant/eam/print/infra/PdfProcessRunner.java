package com.plant.eam.print.infra;

import com.plant.eam.common.api.BizException;
import com.plant.eam.print.domain.PrintErrors;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** 父进程只使用标准管道，子进程及其浏览器受整体截止时间约束。 */
class PdfProcessRunner {
    static final int INPUT_LIMIT = 64 * 1024 * 1024; // hardcode-ok: Q-202 渲染输入资源上限
    private static final int OUTPUT_LIMIT = 20 * 1024 * 1024; // hardcode-ok: Q-202 PRINT_PDF 类别资源上限
    private static final int PDF_HEADER_LENGTH = 5; // hardcode-ok: PDF 文件格式固定头长度

    byte[] execute(List<String> command, byte[] input, int seconds) {
        if (input.length > INPUT_LIMIT || seconds <= 0) throw failed();
        Process process = null;
        var pipes = Executors.newVirtualThreadPerTaskExecutor();
        try {
            process =
                    new ProcessBuilder(command)
                            .redirectError(ProcessBuilder.Redirect.DISCARD)
                            .start();
            Process child = process;
            var writer =
                    pipes.submit(
                            () -> {
                                try (var out = child.getOutputStream()) {
                                    out.write(input);
                                }
                                return null;
                            });
            var reader =
                    pipes.submit(
                            () -> {
                                try (var in = child.getInputStream()) {
                                    var bytes = in.readNBytes(OUTPUT_LIMIT + 1);
                                    if (bytes.length > OUTPUT_LIMIT) throw failed();
                                    return bytes;
                                }
                            });
            if (!child.waitFor(seconds, TimeUnit.SECONDS)) throw failed();
            if (child.exitValue() != 0) throw failed();
            writer.get();
            byte[] output = reader.get();
            if (output.length < PDF_HEADER_LENGTH
                    || !new String(
                                    output,
                                    0,
                                    PDF_HEADER_LENGTH,
                                    java.nio.charset.StandardCharsets.US_ASCII)
                            .equals("%PDF-")) throw failed();
            return output;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw failed();
        } catch (IOException | ExecutionException ex) {
            throw failed();
        } finally {
            if (process != null) {
                var descendants = process.descendants().toList();
                descendants.reversed().forEach(ProcessHandle::destroyForcibly);
                if (process.isAlive()) process.destroyForcibly();
                try {
                    process.getOutputStream().close();
                    process.getInputStream().close();
                    process.waitFor();
                } catch (IOException ex) {
                    /* 管道关闭不回显票面或路径。 */
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            pipes.shutdownNow();
        }
    }

    private BizException failed() {
        return new BizException(PrintErrors.PDF_UNAVAILABLE);
    }
}

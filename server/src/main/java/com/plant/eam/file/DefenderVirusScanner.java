package com.plant.eam.file;

import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.file.domain.FileErrors;
import com.plant.eam.file.spi.VirusScanner;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Component
@Profile("!dev & !test")
class DefenderVirusScanner implements VirusScanner {

    private static final TypeReference<List<String>> ARGUMENTS_TYPE = new TypeReference<>() {};

    private final ParamApi paramApi;
    private final ObjectMapper objectMapper;

    DefenderVirusScanner(ParamApi paramApi, ObjectMapper objectMapper) {
        this.paramApi = paramApi;
        this.objectMapper = objectMapper;
    }

    @Override
    public void scan(Path file) {
        List<String> configured;
        int timeoutSeconds;
        try {
            configured =
                    objectMapper.readValue(
                            paramApi.requiredValue("file.av.command"), ARGUMENTS_TYPE);
            timeoutSeconds = paramApi.requiredInteger("file.av.timeout-seconds");
        } catch (RuntimeException exception) {
            throw new BizException(FileErrors.VIRUS_SCANNER_UNAVAILABLE);
        } catch (Exception exception) {
            throw new BizException(FileErrors.VIRUS_SCANNER_UNAVAILABLE);
        }
        if (configured == null
                || configured.size() < 2 // hardcode-ok: 扫描命令至少由可执行文件和一个扫描参数组成（P3 第 3.2 节）。
                || configured.stream().anyMatch(value -> value == null || value.isBlank())
                || timeoutSeconds <= 0) {
            throw new BizException(FileErrors.VIRUS_SCANNER_UNAVAILABLE);
        }

        List<String> command = new ArrayList<>(configured);
        int fileArguments = 0;
        for (int index = 1; index < command.size(); index++) {
            String argument = command.get(index);
            if (argument.equals("{file}")) {
                command.set(index, file.toAbsolutePath().toString());
                fileArguments++;
            } else if (argument.contains("{file}")) {
                throw new BizException(FileErrors.VIRUS_SCANNER_UNAVAILABLE);
            }
        }
        if (fileArguments != 1) {
            throw new BizException(FileErrors.VIRUS_SCANNER_UNAVAILABLE);
        }
        command.set(0, resolveExecutable(command.getFirst()));

        Process process;
        try {
            process =
                    new ProcessBuilder(command)
                            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                            .redirectError(ProcessBuilder.Redirect.DISCARD)
                            .start();
        } catch (IOException | RuntimeException exception) {
            throw new BizException(FileErrors.VIRUS_SCANNER_UNAVAILABLE);
        }
        try {
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new BizException(FileErrors.VIRUS_SCANNER_UNAVAILABLE);
            }
            if (process.exitValue() != 0) {
                throw new BizException(FileErrors.VIRUS_SCAN_REJECTED);
            }
        } catch (InterruptedException exception) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new BizException(FileErrors.VIRUS_SCANNER_UNAVAILABLE);
        }
    }

    private static String resolveExecutable(String executable) {
        Path configured = Path.of(executable);
        if (Files.isRegularFile(configured)) {
            return configured.toString();
        }
        if (!"MpCmdRun.exe".equalsIgnoreCase(configured.getFileName().toString())) {
            return executable;
        }
        Path latest = latestPlatformCommand();
        if (latest != null) {
            return latest.toString();
        }
        String programFiles = System.getenv("ProgramFiles");
        if (programFiles != null && !programFiles.isBlank()) {
            Path fallback = Path.of(programFiles, "Windows Defender", "MpCmdRun.exe");
            if (Files.isRegularFile(fallback)) {
                return fallback.toString();
            }
        }
        return executable;
    }

    private static Path latestPlatformCommand() {
        String programData = System.getenv("ProgramData");
        if (programData == null || programData.isBlank()) {
            return null;
        }
        Path platform = Path.of(programData, "Microsoft", "Windows Defender", "Platform");
        if (!Files.isDirectory(platform)) {
            return null;
        }
        try (var versions = Files.list(platform)) {
            return versions.filter(Files::isDirectory)
                    .map(path -> path.resolve("MpCmdRun.exe"))
                    .filter(Files::isRegularFile)
                    .max(Comparator.comparingLong(DefenderVirusScanner::lastModified))
                    .orElse(null);
        } catch (IOException exception) {
            return null;
        }
    }

    private static long lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException exception) {
            return Long.MIN_VALUE;
        }
    }
}

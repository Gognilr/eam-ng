package com.plant.eam.iam.infra;

import com.plant.eam.iam.spi.LocalBootstrapOperator;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** Q-281：只在无 Web 的离线组合中注册，通过系统进程取得真实启用的管理员令牌。 */
public final class WindowsLocalBootstrapOperator implements LocalBootstrapOperator {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_SID_SATURATION_BYTES = 185;

    // hardcode-ok: Q-281 锁定系统二进制位置，不能由请求或进程环境变量替换。
    private static final Path POWERSHELL =
            Path.of("C:/Windows/System32/WindowsPowerShell/v1.0/powershell.exe");
    private static final String TOKEN_QUERY =
            "$ErrorActionPreference='Stop';"
                    + "$i=[Security.Principal.WindowsIdentity]::GetCurrent();"
                    + "try { $p=New-Object Security.Principal.WindowsPrincipal($i);"
                    + "if ($i.IsSystem -or -not $p.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { exit 1 };"
                    + "$s=$i.User.Value; if ($s -notmatch '^S-1-5-21-\\d+-\\d+-\\d+-\\d+$') { exit 1 };"
                    + "[Console]::Write($s) } finally { $i.Dispose() }";

    @Override
    public String requireAdministratorSid() {
        Process process = null;
        try {
            if (!Files.isRegularFile(POWERSHELL) || Files.isSymbolicLink(POWERSHELL)) {
                throw new IllegalStateException("可信本机管理员令牌不可用");
            }
            process =
                    new ProcessBuilder(
                                    POWERSHELL.toString(),
                                    "-NoProfile",
                                    "-NonInteractive",
                                    "-Command",
                                    TOKEN_QUERY)
                            .redirectError(ProcessBuilder.Redirect.DISCARD)
                            .start();
            if (!process.waitFor(10, TimeUnit.SECONDS))
                throw new IllegalStateException("本机管理员令牌读取超时");
            byte[] bytes = process.getInputStream().readNBytes(185);
            String sid = new String(bytes, StandardCharsets.US_ASCII);
            // hardcode-ok: Q-281/Q-416：185为SID读取饱和拒绝预算，非业务策略。
            if (process.exitValue() != 0
                    || bytes.length == PROTOCOL_SID_SATURATION_BYTES
                    || !sid.matches("S-1-5-21-[0-9]+-[0-9]+-[0-9]+-[0-9]+")) {
                throw new IllegalStateException("可信本机管理员令牌不可用");
            }
            return sid;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("本机管理员身份读取被中断");
        } catch (java.io.IOException exception) {
            throw new IllegalStateException("可信本机管理员令牌不可用");
        } finally {
            if (process != null) {
                if (process.isAlive()) process.destroyForcibly();
                try {
                    process.getInputStream().close();
                    process.getOutputStream().close();
                } catch (java.io.IOException ignored) {
                }
            }
        }
    }
}

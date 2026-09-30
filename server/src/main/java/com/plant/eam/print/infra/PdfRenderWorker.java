package com.plant.eam.print.infra;

import com.microsoft.playwright.*;
import com.microsoft.playwright.options.ServiceWorkerPolicy;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** 仅由本机渲染父进程启动；无 HTTP 接口、磁盘正文或输出日志。 */
public final class PdfRenderWorker {
    private PdfRenderWorker() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("渲染参数无效");
        double timeout = Integer.parseInt(args[0]) * 1000.0;
        byte[] source = System.in.readNBytes(PdfProcessRunner.INPUT_LIMIT + 1);
        if (source.length > PdfProcessRunner.INPUT_LIMIT)
            throw new IllegalArgumentException("渲染输入过大");
        try (Playwright playwright =
                        Playwright.create(
                                new Playwright.CreateOptions()
                                        .setEnv(
                                                Map.of(
                                                        "PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD",
                                                        "1",
                                                        "PLAYWRIGHT_SKIP_BROWSER_GC",
                                                        "1")));
                Browser browser =
                        playwright
                                .chromium()
                                .launch(
                                        new BrowserType.LaunchOptions()
                                                .setHeadless(true)
                                                .setTimeout(timeout));
                BrowserContext context =
                        browser.newContext(
                                new Browser.NewContextOptions()
                                        .setJavaScriptEnabled(false)
                                        .setServiceWorkers(ServiceWorkerPolicy.BLOCK))) {
            context.route("**/*", route -> route.abort());
            Page page = context.newPage();
            page.setDefaultTimeout(timeout);
            page.setDefaultNavigationTimeout(timeout);
            page.setContent(new String(source, StandardCharsets.UTF_8));
            page.evaluate("() => document.fonts.ready");
            byte[] pdf =
                    page.pdf(
                            new Page.PdfOptions()
                                    .setPreferCSSPageSize(true)
                                    .setPrintBackground(true));
            System.out.write(pdf);
            System.out.flush();
        }
    }
}

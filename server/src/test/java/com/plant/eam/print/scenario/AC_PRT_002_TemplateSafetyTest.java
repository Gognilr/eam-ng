package com.plant.eam.print.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.print.app.PrintTemplateEngine;
import java.util.*;
import org.junit.jupiter.api.*;

class AC_PRT_002_TemplateSafetyTest {
    private final PrintTemplateEngine engine = new PrintTemplateEngine();

    @Test
    @DisplayName("AC-PRT-002 发布运行 classpath 不含 Nashorn 脚本引擎，只使用 Java 白名单函数")
    void scriptEngineIsNotPackaged() {
        assertThatThrownBy(
                        () ->
                                Class.forName(
                                        "org.openjdk.nashorn.api.scripting.NashornScriptEngineFactory"))
                .isInstanceOf(ClassNotFoundException.class);
    }

    @Test
    @DisplayName("AC-PRT-002 保存时剔除脚本、事件、外链及主动内容，渲染默认转义业务数据")
    void activeContentIsRemovedAndValuesAreEscaped() {
        var saved =
                engine.sanitize(
                        "<script>alert(1)</script><p onclick='run()'>{{name}}</p><iframe src='https://invalid.example'></iframe><img src='https://invalid.example/image'><a href='javascript:run()'>link</a>",
                        "p { color: black; }");
        assertThat(saved.html())
                .doesNotContain("script", "onclick", "iframe", "https://", "javascript:");
        assertThat(
                        engine.render(
                                saved.html(),
                                saved.css(),
                                Map.of("name", "<img src=x onerror=run()>")))
                .contains("&lt;img")
                .doesNotContain("<img src=x");
    }

    @Test
    @DisplayName("AC-PRT-002 三重花括号、部分模板、未声明函数及资源型 CSS 被拒绝")
    void unsafeTemplateGrammarAndCssAreRejected() {
        for (String template :
                List.of(
                        "{{{name}}}",
                        "{{& name}}",
                        "{{> other}}",
                        "{{lookup model key}}",
                        "{{log name}}",
                        "{{unknown name}}",
                        "{{#unknown}}x{{/unknown}}"))
            assertThatThrownBy(() -> engine.sanitize(template, "")).hasMessageContaining("模板");
        for (String css :
                List.of(
                        "@import 'https://invalid.example';",
                        "p{background:url(https://invalid.example)}",
                        "p{background:u\\72l(x)}",
                        "</style><script>run()</script>",
                        "p{background:image-set('https://invalid.example')}"))
            assertThatThrownBy(() -> engine.sanitize("<p>safe</p>", css))
                    .hasMessageContaining("模板");
    }

    @Test
    @DisplayName("AC-PRT-002 表格 each 和条件保留结构，日期数字字典及二维码使用受限辅助函数")
    void structuredTemplateHelpersRemainUsable() {
        var template =
                engine.sanitize(
                        "<table><tbody>{{#each rows}}<tr><td>{{name}}</td></tr>{{/each}}</tbody></table>{{#if (eq state 'READY')}}ready{{/if}}|{{date when}}|{{number amount 2}}|{{dict 'MECH'}}|{{check true}}|{{qr code}}",
                        "");
        var model =
                Map.<String, Object>of(
                        "rows",
                        List.of(Map.of("name", "one"), Map.of("name", "two")),
                        "state",
                        "READY",
                        "when",
                        "2026-09-30T00:00:00Z",
                        "amount",
                        12.345,
                        "dictionaries",
                        Map.of("MECH", "机械"),
                        "code",
                        "CONTROLLED-QR");
        var rendered = engine.render(template.html(), template.css(), model);
        assertThat(rendered)
                .contains(
                        "one",
                        "two",
                        "ready",
                        "2026-09-30",
                        "12.35",
                        "机械",
                        "data:image/png;base64,");
        assertThat(rendered.split("<tr>", -1)).hasSize(3);
    }
}

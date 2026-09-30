package com.plant.eam.print.app;

import com.github.jknack.handlebars.Context;
import com.github.jknack.handlebars.Handlebars;
import com.github.jknack.handlebars.Options;
import com.github.jknack.handlebars.context.MapValueResolver;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.qrcode.QRCodeWriter;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.springframework.stereotype.Component;

/** 规格：P3 第 5 节及 Q-190。模板只处理结构化数据和离线资源。 */
@Component
public class PrintTemplateEngine {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Set<String> TAGS =
            Set.of(
                    "p", "div", "span", "h1", "h2", "h3", "h4", "h5", "h6", "table", "thead",
                    "tbody", "tfoot", "tr", "th", "td", "br", "hr", "strong", "b", "em", "i", "u",
                    "ul", "ol", "li", "img", "a");
    private static final Set<String> DROP =
            Set.of(
                    "script",
                    "style",
                    "iframe",
                    "object",
                    "embed",
                    "svg",
                    "math",
                    "template",
                    "form",
                    "input",
                    "button",
                    "link",
                    "meta",
                    "base",
                    "video",
                    "audio",
                    "source");
    private static final Set<String> HELPERS =
            Set.of(
                    "date",
                    "datetime",
                    "number",
                    "money",
                    "dict",
                    "check",
                    "qr",
                    "eq",
                    "ne",
                    "gt",
                    "lt",
                    "and",
                    "or",
                    "each",
                    "if",
                    "unless",
                    "with",
                    "pageBreak");
    private static final Pattern TAG = Pattern.compile("\\{\\{(.*?)}}", Pattern.DOTALL);
    private static final Pattern EXPRESSION = Pattern.compile("\\(([A-Za-z][A-Za-z0-9]*)\\s");
    private static final Pattern PATH =
            Pattern.compile("(?:[A-Za-z_@][A-Za-z0-9_@.-]*|this|\\.)(?:\\.[A-Za-z0-9_]+)*");
    private final Handlebars handlebars;

    public PrintTemplateEngine() {
        handlebars = new Handlebars();
        handlebars.registerHelperMissing(
                (value, options) -> {
                    throw invalid();
                });
        handlebars.registerHelper(
                "lookup",
                (value, options) -> {
                    throw invalid();
                });
        handlebars.registerHelper(
                "log",
                (value, options) -> {
                    throw invalid();
                });
        handlebars.registerHelper("date", (value, options) -> temporal(value, false));
        handlebars.registerHelper("datetime", (value, options) -> temporal(value, true));
        handlebars.registerHelper("number", (value, options) -> decimal(value, options));
        handlebars.registerHelper("money", (value, options) -> decimal(value, options));
        handlebars.registerHelper(
                "dict",
                (value, options) -> {
                    Object names = options.context.get("dictionaries");
                    return names instanceof Map<?, ?> map
                            ? map.getOrDefault(String.valueOf(value), null)
                            : "";
                });
        handlebars.registerHelper(
                "check", (value, options) -> Boolean.TRUE.equals(value) ? "☑" : "☐");
        handlebars.registerHelper("qr", (value, options) -> qr(value));
        handlebars.registerHelper(
                "pageBreak",
                (value, options) ->
                        new Handlebars.SafeString("<div class=\"print-page-break\"></div>"));
        handlebars.registerHelper(
                "eq", (value, options) -> java.util.Objects.equals(value, options.param(0, null)));
        handlebars.registerHelper(
                "ne", (value, options) -> !java.util.Objects.equals(value, options.param(0, null)));
        handlebars.registerHelper(
                "gt", (value, options) -> compare(value, options.param(0, null)) > 0);
        handlebars.registerHelper(
                "lt", (value, options) -> compare(value, options.param(0, null)) < 0);
        handlebars.registerHelper(
                "and",
                (value, options) ->
                        truth(value)
                                && java.util.Arrays.stream(options.params)
                                        .allMatch(PrintTemplateEngine::truth));
        handlebars.registerHelper(
                "or",
                (value, options) ->
                        truth(value)
                                || java.util.Arrays.stream(options.params)
                                        .anyMatch(PrintTemplateEngine::truth));
    }

    public record SanitizedTemplate(String html, String css) {}

    public SanitizedTemplate sanitize(String html, String css) {
        if (html == null || css == null) throw invalid();
        validateGrammar(html);
        String lowered = css.toLowerCase(Locale.ROOT);
        if (css.chars()
                        .anyMatch(
                                c ->
                                        c == '@'
                                                || c == '\\'
                                                || c == '<'
                                                || c == '>'
                                                || c == '\''
                                                || c == '"'
                                                || (Character.isISOControl(c)
                                                        && c != '\n'
                                                        && c != '\r'
                                                        && c != '\t'))
                || List.of("url", "expression", "image-set", "behavior", "-moz-binding").stream()
                        .anyMatch(lowered::contains)) throw invalid();
        Document document = Jsoup.parse(html, "", Parser.xmlParser());
        document.outputSettings().prettyPrint(false).syntax(Document.OutputSettings.Syntax.html);
        for (Element element : List.copyOf(document.getAllElements())) {
            if (element == document) continue;
            String name = element.normalName();
            if (DROP.contains(name)) {
                element.remove();
                continue;
            }
            if (!TAGS.contains(name)) {
                element.unwrap();
                continue;
            }
            element.tagName(name);
            for (Attribute attribute : List.copyOf(element.attributes().asList())) {
                String key = attribute.getKey().toLowerCase(Locale.ROOT);
                String value = attribute.getValue();
                boolean allowed =
                        (key.equals("class") && value.matches("[A-Za-z0-9_ -]*"))
                                || ((key.equals("colspan") || key.equals("rowspan"))
                                        && (name.equals("td") || name.equals("th"))
                                        && value.matches("[1-9][0-9]?"))
                                || (key.equals("href")
                                        && name.equals("a")
                                        && value.matches("#[A-Za-z][A-Za-z0-9_-]*"))
                                || ((key.equals("alt") || key.equals("title"))
                                        && !value.contains("{{"));
                if (!allowed) element.removeAttr(attribute.getKey());
            }
            // 用户图片不作为模板输入；二维码由受信辅助函数在渲染阶段生成。
            if (name.equals("img")) element.remove();
        }
        String cleaned = document.html();
        validateGrammar(cleaned);
        return new SanitizedTemplate(cleaned, css);
    }

    public String render(String html, String css, Map<String, Object> model) {
        SanitizedTemplate template = sanitize(html, css);
        validateData(model);
        Context context = Context.newBuilder(model).resolver(MapValueResolver.INSTANCE).build();
        try {
            return handlebars.compileInline(template.html()).apply(context);
        } catch (IOException | RuntimeException ex) {
            throw invalid();
        } finally {
            context.destroy();
        }
    }

    private void validateGrammar(String html) {
        if (html.contains("{{{") || html.contains("}}}")) throw invalid();
        var matcher = TAG.matcher(html);
        while (matcher.find()) {
            String expression = matcher.group(1).strip();
            if (expression.isEmpty()
                    || expression.startsWith("&")
                    || expression.startsWith(">")
                    || expression.startsWith("*")
                    || expression.contains("=")
                    || expression.contains("[")
                    || expression.contains("!")) throw invalid();
            if (expression.equals("else")) continue;
            boolean block =
                    expression.startsWith("#")
                            || expression.startsWith("/")
                            || expression.startsWith("^");
            String content = block ? expression.substring(1).strip() : expression;
            String name = content.split("\\s+", 2)[0];
            if (block || !content.equals(name)) {
                if (!HELPERS.contains(name)) throw invalid();
            } else if (!HELPERS.contains(name) && !PATH.matcher(name).matches()) throw invalid();
            var nested = EXPRESSION.matcher(content);
            while (nested.find()) if (!HELPERS.contains(nested.group(1))) throw invalid();
        }
        try {
            handlebars.compileInline(html);
        } catch (IOException | RuntimeException ex) {
            throw invalid();
        }
    }

    private static void validateData(Object value) {
        if (value == null
                || value instanceof String
                || value instanceof Boolean
                || value instanceof Number) return;
        if (value instanceof Map<?, ?> map) {
            for (var entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String)) throw invalid();
                validateData(entry.getValue());
            }
        } else if (value instanceof Collection<?> values)
            values.forEach(PrintTemplateEngine::validateData);
        else throw invalid();
    }

    private static String temporal(Object value, boolean time) {
        if (value == null) return "";
        String text = String.valueOf(value);
        LocalDateTime local;
        try {
            local = OffsetDateTime.parse(text).atZoneSameInstant(ZONE).toLocalDateTime();
        } catch (java.time.format.DateTimeParseException ex) {
            try {
                local = LocalDateTime.parse(text);
            } catch (java.time.format.DateTimeParseException other) {
                local = LocalDate.parse(text).atStartOfDay();
            }
        }
        return local.format(DateTimeFormatter.ofPattern(time ? "yyyy-MM-dd HH:mm" : "yyyy-MM-dd"));
    }

    private static String decimal(Object value, Options options) {
        if (value == null) return "";
        if (options.params.length != 1) throw invalid();
        Object precisionValue = options.param(0);
        int precision = new BigDecimal(String.valueOf(precisionValue)).intValueExact();
        if (precision < 0 || precision > 12) throw invalid(); // hardcode-ok: Q-190 模板数值精度资源上限
        return new BigDecimal(String.valueOf(value))
                .setScale(precision, RoundingMode.HALF_UP)
                .toPlainString();
    }

    private static int compare(Object left, Object right) {
        if (left == null || right == null) throw invalid();
        return new BigDecimal(String.valueOf(left))
                .compareTo(new BigDecimal(String.valueOf(right)));
    }

    private static boolean truth(Object value) {
        return value != null
                && !Boolean.FALSE.equals(value)
                && !"".equals(value)
                && !(value instanceof Collection<?> c && c.isEmpty());
    }

    private static Handlebars.SafeString qr(Object value) throws IOException {
        if (value == null) return new Handlebars.SafeString("");
        try {
            var bits =
                    new QRCodeWriter()
                            .encode(String.valueOf(value), BarcodeFormat.QR_CODE, 192, 192);
            var image =
                    new BufferedImage(
                            bits.getWidth(), bits.getHeight(), BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < bits.getHeight(); y++)
                for (int x = 0; x < bits.getWidth(); x++)
                    image.setRGB(x, y, bits.get(x, y) ? 0 : 0xffffff);
            var output = new ByteArrayOutputStream();
            ImageIO.write(image, "png", output);
            return new Handlebars.SafeString(
                    "<img alt=\"二维码\" src=\"data:image/png;base64,"
                            + Base64.getEncoder().encodeToString(output.toByteArray())
                            + "\">");
        } catch (com.google.zxing.WriterException ex) {
            throw invalid();
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("打印模板格式或内容不安全");
    }
}

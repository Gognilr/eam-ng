package com.plant.eam.print.app;

import com.plant.eam.iam.spi.QrCardPdfRenderer;
import com.plant.eam.print.infra.OfflinePdfRenderer;
import java.util.Map;
import org.springframework.stereotype.Component;

/** print 实现 IAM 的一次性 CR80 卡片渲染端口，不创建打印任务或文件。 */
@Component
public class PrintQrCardPdfRenderer implements QrCardPdfRenderer {
    private static final String HTML =
            "<div class=\"qr-card\"><div class=\"identity\"><div class=\"person-name\">{{name}}</div>"
                    + "<div class=\"employee-no\">{{employeeNo}}</div></div>"
                    + "<div class=\"qr-code\">{{qr payload}}</div></div>";
    private static final String CSS =
            "html,body{width:85.6mm;height:54mm;margin:0;padding:0;overflow:hidden;}"
                    + "body{font-family:EamChinese,EamLatin,sans-serif;font-size:12px;}"
                    + ".qr-card{box-sizing:border-box;width:85.6mm;height:54mm;display:flex;"
                    + "align-items:center;justify-content:space-between;padding:3mm 4mm;}"
                    + ".identity{max-width:43mm;overflow:hidden;}"
                    + ".person-name{font-size:17pt;line-height:1.3;overflow-wrap:anywhere;}"
                    + ".employee-no{margin-top:2mm;font-size:10pt;overflow-wrap:anywhere;}"
                    // Q-680：让两个定位图形同处下方，减少逐行反扫时把数据区误认成第三个定位点。
                    + ".qr-code img{display:block;width:34mm;height:34mm;transform:rotate(180deg);}";

    private final PrintTemplateEngine templates;
    private final OfflinePdfRenderer pdfRenderer;

    public PrintQrCardPdfRenderer(PrintTemplateEngine templates, OfflinePdfRenderer pdfRenderer) {
        this.templates = templates;
        this.pdfRenderer = pdfRenderer;
    }

    @Override
    public byte[] render(QrCard card) {
        String html =
                templates.render(
                        HTML,
                        "",
                        Map.of(
                                "payload", card.payload(),
                                "name", card.name(),
                                "employeeNo", card.employeeNo()));
        return pdfRenderer.renderTransientQrCard(html, CSS);
    }
}

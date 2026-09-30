package com.plant.eam.search.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.file.api.*;
import com.plant.eam.search.infra.AttachmentTextExtractor;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.*;

class AC_SRCH_001_AttachmentTextTest {
    @Test
    @DisplayName("AC-SRCH-001 真实 Tika 提取 PDF/Office 正文；读取仍走 FileApi，范围外错误不被吞掉")
    void realParsersAndFileAccessBoundary() throws Exception {
        FileApi files = mock(FileApi.class);
        var extractor = new AttachmentTextExtractor(files);
        UUID pdfId = UUID.randomUUID(), officeId = UUID.randomUUID(), deniedId = UUID.randomUUID();
        var pdf = new ByteArrayOutputStream();
        try (var doc = new PDDocument()) {
            var page = new PDPage();
            doc.addPage(page);
            try (var text = new PDPageContentStream(doc, page)) {
                text.beginText();
                text.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                text.newLineAtOffset(30, 700);
                text.showText("CONTROLLED MECHANICAL SEAL");
                text.endText();
            }
            doc.save(pdf);
        }
        var office = new ByteArrayOutputStream();
        try (var doc = new XWPFDocument()) {
            doc.createParagraph().createRun().setText("机械密封检修规程 CONTROLLED OFFICE");
            doc.write(office);
        }
        when(files.content(pdfId, false))
                .thenReturn(
                        new FilePayload(pdf.toByteArray(), "application/pdf", "controlled.pdf"));
        when(files.content(officeId, false))
                .thenReturn(
                        new FilePayload(
                                office.toByteArray(),
                                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                                "controlled.docx"));
        when(files.content(deniedId, false)).thenThrow(new IllegalStateException("受控范围拒绝"));
        assertThat(extractor.extract(pdfId)).contains("CONTROLLED MECHANICAL SEAL");
        assertThat(extractor.extract(officeId)).contains("机械密封检修规程", "CONTROLLED OFFICE");
        assertThatThrownBy(() -> extractor.extract(deniedId)).hasMessage("受控范围拒绝");
    }

    @Test
    @DisplayName("AC-SRCH-001 文本上限按 UTF-8 字节计算，不拆中文或代理对")
    void textBudgetDoesNotSplitUnicode() {
        String result = AttachmentTextExtractor.limitUtf8("机械密封😀tail", 13);
        assertThat(result).isEqualTo("机械密封");
        assertThat(result.getBytes(StandardCharsets.UTF_8)).hasSize(12);
        assertThat(AttachmentTextExtractor.limitUtf8("😀abc", 4)).isEqualTo("😀");
    }
}

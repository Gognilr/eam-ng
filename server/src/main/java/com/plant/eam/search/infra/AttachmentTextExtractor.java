package com.plant.eam.search.infra;

import com.plant.eam.common.api.BizException;
import com.plant.eam.file.api.FileApi;
import com.plant.eam.search.domain.SearchErrors;
import java.io.*;
import java.util.*;
import org.apache.tika.exception.*;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.*;
import org.apache.tika.parser.pdf.PDFParserConfig;
import org.apache.tika.sax.BodyContentHandler;
import org.springframework.stereotype.Component;
import org.xml.sax.*;

@Component
public class AttachmentTextExtractor implements com.plant.eam.search.api.SourceTextApi {
    private static final int TEXT_BYTES = 5 * 1024 * 1024; // hardcode-ok: P3 6 单文件正文最多 5 MB
    private final FileApi files;

    public AttachmentTextExtractor(FileApi files) {
        this.files = files;
    }

    public String extract(UUID fileId) {
        var payload = files.content(fileId, false);
        Set<String> formats =
                Set.of(
                        "application/pdf",
                        "application/msword",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                        "application/vnd.ms-excel",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        "application/vnd.ms-powerpoint",
                        "application/vnd.openxmlformats-officedocument.presentationml.presentation");
        if (!formats.contains(payload.mimeType()))
            throw new BizException(SearchErrors.EXTRACTION_FAILED);
        var handler = new BodyContentHandler(TEXT_BYTES);
        var context = new ParseContext();
        var pdf = new PDFParserConfig();
        pdf.setOcrStrategy(PDFParserConfig.OCR_STRATEGY.NO_OCR);
        pdf.setExtractInlineImages(false);
        pdf.setExtractActions(false);
        context.set(PDFParserConfig.class, pdf);
        context.set(
                EmbeddedDocumentExtractor.class,
                new EmbeddedDocumentExtractor() {
                    public boolean shouldParseEmbedded(Metadata metadata) {
                        return false;
                    }

                    public void parseEmbedded(
                            InputStream stream,
                            ContentHandler content,
                            Metadata metadata,
                            boolean outputHtml) {}
                });
        try (var input = new ByteArrayInputStream(payload.content())) {
            new AutoDetectParser().parse(input, handler, new Metadata(), context);
        } catch (SAXException ex) {
            if (!WriteLimitReachedException.isWriteLimitReached(ex))
                throw new BizException(SearchErrors.EXTRACTION_FAILED);
        } catch (IOException | TikaException | RuntimeException ex) {
            throw new BizException(SearchErrors.EXTRACTION_FAILED);
        }
        return limitUtf8(handler.toString(), TEXT_BYTES);
    }

    public static String limitUtf8(String text, int limit) {
        int bytes = 0, end = 0;
        while (end < text.length()) {
            int cp = text.codePointAt(end);
            int count = cp <= 0x7f ? 1 : cp <= 0x7ff ? 2 : cp <= 0xffff ? 3 : 4;
            if (bytes + count > limit) break;
            bytes += count;
            end += Character.charCount(cp);
        }
        return text.substring(0, end);
    }
}

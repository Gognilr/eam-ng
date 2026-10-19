package com.plant.eam.ops.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.ops.domain.OpsErrors;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.ObjectMapper;

/** Q-341：仅解析既有ops通知参数，不读取参数、不选择收件人或提供默认文案。 */
final class OpsNoticeParser {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_NOTICE_FIELD_COUNT = 2;

    private static final int MAXIMUM_BYTES = 65536; // hardcode-ok: 运维通知JSON技术预算
    private static final JsonFactory STRICT_JSON =
            JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

    private OpsNoticeParser() {}

    static Notice parse(ObjectMapper mapper, String configured) {
        try {
            byte[] bytes = utf8(configured);
            try (var parser = STRICT_JSON.createParser(bytes)) {
                if (parser.nextToken() != JsonToken.START_OBJECT)
                    throw new IllegalArgumentException();
                parser.skipChildren();
                if (parser.nextToken() != null) throw new IllegalArgumentException();
            }
            var json = mapper.readTree(bytes);
            // hardcode-ok: Q-416：公告协议恰好title/body两字段。
            if (json == null
                    || !json.isObject()
                    || json.size() != PROTOCOL_NOTICE_FIELD_COUNT
                    || !json.path("title").isString()
                    || !json.path("body").isString()) throw new IllegalArgumentException();
            String title = json.path("title").asString(), body = json.path("body").asString();
            // hardcode-ok: Q-416：公告title200/body4000为输入长度预算。
            if (title.isBlank() || title.length() > 200 || body.isBlank() || body.length() > 4000)
                throw new IllegalArgumentException();
            // 转义形式的孤立代理字符也必须在最终文本中拒绝，不让编码器替换成问号。
            utf8(title);
            utf8(body);
            return new Notice(title, body);
        } catch (CharacterCodingException | RuntimeException exception) {
            // 配置正文和底层解析异常不得进入ProblemDetail或日志。
            throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        }
    }

    private static byte[] utf8(String text) throws CharacterCodingException {
        if (text == null || text.isEmpty() || text.length() > MAXIMUM_BYTES)
            throw new IllegalArgumentException();
        var buffer =
                StandardCharsets.UTF_8
                        .newEncoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .encode(CharBuffer.wrap(text));
        if (buffer.remaining() > MAXIMUM_BYTES) throw new IllegalArgumentException();
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        return bytes;
    }

    record Notice(String title, String body) {}
}

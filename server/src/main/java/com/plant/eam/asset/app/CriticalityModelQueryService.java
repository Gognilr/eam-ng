package com.plant.eam.asset.app;

import com.plant.eam.asset.domain.CriticalityModel;
import com.plant.eam.asset.domain.CriticalityModel.Scores;
import com.plant.eam.asset.domain.CriticalityModel.Weights;
import com.plant.eam.config.api.ParamApi;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** B01 §3.3：只计算本次评估，快照来源与参与计算的模型共用同一次参数读取。 */
@Service
public class CriticalityModelQueryService {
    private static final String CODE = "asset.criticality.model";
    private static final Set<String> FIELDS =
            Set.of("allowedScores", "weights", "aThreshold", "bThreshold", "directS", "directE");
    private static final Set<String> DIMENSIONS = Set.of("s", "e", "p", "m", "f");
    private static final JsonMapper JSON =
            JsonMapper.builder(
                            JsonFactory.builder()
                                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                                    .build())
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .build();

    private final ParamApi parameters;

    public CriticalityModelQueryService(ParamApi parameters) {
        this.parameters = parameters;
    }

    public record Evaluation(String modelSnapshot, CriticalityModel.Result result) {}

    public Evaluation evaluate(Scores scores, String localForcedLevel) {
        return current().evaluate(scores, localForcedLevel);
    }

    record Snapshot(String source, CriticalityModel model) {
        Evaluation evaluate(Scores scores, String localForcedLevel) {
            return new Evaluation(source, model.evaluate(scores, localForcedLevel));
        }
    }

    // 预览仅隔离参数读取，缺失时由导入中心保存行错误；确认仍在原分批事务内复核。
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    Snapshot preview() {
        return current();
    }

    // 供导入按列校验分值。本次计算和回执始终共用同一次读取。
    Snapshot current() {
        String source = parameters.requiredValue(CODE);
        return new Snapshot(source, parse(source));
    }

    private static CriticalityModel parse(String source) {
        if (source == null || source.isBlank()) throw invalid();
        JsonNode model;
        try {
            model = JSON.readTree(source);
        } catch (JacksonException | NumberFormatException | ArithmeticException exception) {
            throw invalid();
        }
        if (!model.isObject() || !FIELDS.equals(model.propertyNames())) throw invalid();
        var weights = model.get("weights");
        var allowed = model.get("allowedScores");
        if (!weights.isObject()
                || !DIMENSIONS.equals(weights.propertyNames())
                || !allowed.isArray()) {
            throw invalid();
        }
        var points = new HashSet<Integer>();
        for (var value : allowed) {
            if (!points.add(integer(value))) throw invalid();
        }
        return new CriticalityModel(
                points,
                new Weights(
                        decimal(weights.get("s")),
                        decimal(weights.get("e")),
                        decimal(weights.get("p")),
                        decimal(weights.get("m")),
                        decimal(weights.get("f"))),
                decimal(model.get("aThreshold")),
                decimal(model.get("bThreshold")),
                integer(model.get("directS")),
                integer(model.get("directE")));
    }

    private static int integer(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToInt()) throw invalid();
        return value.intValue();
    }

    private static BigDecimal decimal(JsonNode value) {
        if (!value.isIntegralNumber() && !value.isBigDecimal()) throw invalid();
        var number = value.decimalValue();
        // hardcode-ok: model_snapshot 的 jsonb 数值表示边界，避免极端指数在精确加法中展开。
        if (number.scale() > 16383 || (long) number.precision() - number.scale() > 131072)
            throw invalid();
        return number;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("关键性评估模型参数格式无效：" + CODE);
    }
}

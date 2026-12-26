package com.plant.eam.maint.spi;

import java.math.BigDecimal;
import java.util.*;

/**
 * Q-647 责任方实时读取并核验自己持有的业务原件。不得凭请求合成结论。 无命令只预览可用动作。有命令时必须核实原文、对应轮次，持有原件有效性至当前事务结束。 未确认、撤销、原件不匹配均返回
 * empty，签认来源还须校验签名的单据、用途和内容。
 */
public interface WorkFactSource {
    enum Kind {
        EXECUTOR,
        START_GATE,
        RESUME_GATE,
        COMPLETE_GATE,
        QUALITY,
        PHOTO,
        MATERIALS,
        COST,
        DOWNTIME,
        FEEDBACK,
        ACCEPTOR,
        SIGN_OFF
    }

    sealed interface Value {}

    record Confirmed() implements Value {}

    /** Q-664 责任方完整适用清单中的 H 点，以及本轮已核结果原件。 */
    record HoldPoint(UUID step, boolean measurementRequired) {}

    record HoldResult(
            UUID step,
            UUID round,
            String status,
            String measurement,
            WorkEvidence.Reference record) {}

    record Quality(UUID round, List<HoldPoint> required, List<HoldResult> results)
            implements Value {
        public Quality {
            required = required == null ? null : List.copyOf(required);
            results = results == null ? null : List.copyOf(results);
        }
    }

    record Photo(UUID id) implements Value {}

    record Consumption(List<WorkEvidence.Material> changes) implements Value {
        public Consumption {
            changes = changes == null ? null : List.copyOf(changes);
        }
    }

    record Cost(BigDecimal total) implements Value {}

    record Downtime(long minutes) implements Value {}

    record SignOff(UUID signature, List<Integer> ratings) implements Value {
        public SignOff {
            ratings = ratings == null ? null : List.copyOf(ratings);
        }
    }

    record Fact(
            Kind kind, WorkEvidence.Check binding, WorkEvidence.Reference original, Value value) {}

    Set<Kind> supports();

    Optional<Fact> read(Kind kind, WorkEvidence.Check check);
}

package com.plant.eam.asset.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Set;

/** B01 第 3.3 节。模型由调用方显式提供，计算不读取配置或历史评估。 */
public record CriticalityModel(
        Set<Integer> allowedScores,
        Weights weights,
        BigDecimal aThreshold,
        BigDecimal bThreshold,
        int directS,
        int directE) {

    public CriticalityModel {
        if (allowedScores == null
                || allowedScores.isEmpty()
                || allowedScores.stream()
                        .anyMatch(
                                score ->
                                        score == null
                                                || score < Short.MIN_VALUE
                                                || score > Short.MAX_VALUE)) {
            throw new IllegalArgumentException("模型必须提供有效的可选分值");
        }
        allowedScores = Set.copyOf(allowedScores);
        if (!allowedScores.contains(directS) || !allowedScores.contains(directE)) {
            throw new IllegalArgumentException("安全、环保直接定为 A 级的分值必须属于模型可选分值");
        }
        if (weights == null
                || aThreshold == null
                || bThreshold == null
                || aThreshold.compareTo(bThreshold) <= 0) {
            throw new IllegalArgumentException("模型必须提供权重和由高到低的 A、B 级下限");
        }
    }

    /** Q-484、Q-552：仅传入本子类节点已有的强制等级，无配置时传 null。 */
    public Result evaluate(Scores scores, String localForcedLevel) {
        if (scores == null || !scores.validFor(allowedScores)) {
            throw new IllegalArgumentException("五项原始分数必须齐全且属于模型可选分值");
        }
        var exact = weights.total(scores);
        if (localForcedLevel != null) {
            if (!Set.of("A", "B", "C").contains(localForcedLevel)) {
                throw new IllegalArgumentException("子类强制等级只能为 A、B 或 C");
            }
            return new Result(scores, exact, localForcedLevel, Basis.CLASSIFICATION);
        }
        if (scores.s == directS || scores.e == directE) {
            return new Result(scores, exact, "A", Basis.DIRECT_A);
        }
        String level =
                exact.compareTo(aThreshold) >= 0
                        ? "A"
                        : exact.compareTo(bThreshold) >= 0 ? "B" : "C";
        return new Result(scores, exact, level, Basis.WEIGHTED);
    }

    public record Scores(Integer s, Integer e, Integer p, Integer m, Integer f) {
        private boolean validFor(Set<Integer> allowed) {
            return s != null
                    && e != null
                    && p != null
                    && m != null
                    && f != null
                    && allowed.contains(s)
                    && allowed.contains(e)
                    && allowed.contains(p)
                    && allowed.contains(m)
                    && allowed.contains(f);
        }
    }

    public record Weights(BigDecimal s, BigDecimal e, BigDecimal p, BigDecimal m, BigDecimal f) {
        public Weights {
            boolean hasPositive = false;
            for (var weight : new BigDecimal[] {s, e, p, m, f}) {
                if (weight == null || weight.signum() < 0) {
                    throw new IllegalArgumentException("五项权重必须齐全且非负");
                }
                hasPositive |= weight.signum() > 0;
            }
            if (!hasPositive) {
                throw new IllegalArgumentException("权重不能全部为零");
            }
        }

        private BigDecimal total(Scores scores) {
            return s.multiply(BigDecimal.valueOf(scores.s))
                    .add(e.multiply(BigDecimal.valueOf(scores.e)))
                    .add(p.multiply(BigDecimal.valueOf(scores.p)))
                    .add(m.multiply(BigDecimal.valueOf(scores.m)))
                    .add(f.multiply(BigDecimal.valueOf(scores.f)));
        }
    }

    public enum Basis {
        CLASSIFICATION,
        DIRECT_A,
        WEIGHTED
    }

    public record Result(Scores scores, BigDecimal exactScore, String level, Basis basis) {
        /** Q-552②：仅保存和显示时取两位，定级始终使用原始精确总分。 */
        public BigDecimal weightedScore() {
            return exactScore.setScale(2, RoundingMode.HALF_UP);
        }
    }
}

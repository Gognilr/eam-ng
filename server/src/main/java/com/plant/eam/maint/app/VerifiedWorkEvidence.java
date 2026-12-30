package com.plant.eam.maint.app;

import static com.plant.eam.maint.spi.WorkFactSource.Kind.*;

import com.plant.eam.audit.api.SignatureApi;
import com.plant.eam.file.api.FileApi;
import com.plant.eam.maint.spi.WorkEvidence;
import com.plant.eam.maint.spi.WorkFactSource;
import com.plant.eam.maint.spi.WorkFactSource.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Component;

/** Q-647 汇集出具方当前核实的结论。无缺省放行来源，不缓存查询时的决定。 */
@Component
final class VerifiedWorkEvidence implements WorkEvidence {
    private final List<WorkFactSource> sources;
    private final FileApi files;
    private final SignatureApi signatures;
    private final Clock clock;
    private final CompletionRecords records;
    private final WorkSignatures signed;
    private final WorkQuality quality;

    VerifiedWorkEvidence(
            List<WorkFactSource> sources,
            FileApi files,
            SignatureApi signatures,
            Clock clock,
            CompletionRecords records,
            WorkSignatures signed,
            WorkQuality quality) {
        this.signed = signed;
        this.quality = quality;
        this.sources = List.copyOf(sources);
        this.files = files;
        this.signatures = signatures;
        this.clock = clock;
        this.records = records;
    }

    @Override
    public Optional<Proof> verified(Check check) {
        List<Kind> needed =
                switch (check.action()) {
                    case "resume" -> List.of(RESUME_GATE);
                    case "start" -> List.of(EXECUTOR, START_GATE);
                    case "complete" ->
                            List.of(COMPLETE_GATE, QUALITY, PHOTO, MATERIALS, COST, DOWNTIME);
                    case "feedback" -> List.of(FEEDBACK);
                    case "accept", "accept-fail" -> List.of(ACCEPTOR, SIGN_OFF);
                    default -> List.of();
                };
        if (needed.isEmpty() || check.acceptanceRule() == null) return Optional.empty();
        Map<Kind, Value> values = new EnumMap<>(Kind.class);
        Map<String, Reference> refs = new TreeMap<>();
        for (Kind kind : needed) {
            var matched =
                    sources.stream().filter(source -> source.supports().contains(kind)).toList();
            if (matched.size() > 1) return Optional.empty();
            var query =
                    new Check(
                            check.order(),
                            check.equipment(),
                            check.actor(),
                            check.version(),
                            check.action(),
                            check.acceptanceRule(),
                            check.command() == null ? null : check.command().deepCopy());
            var fact =
                    (matched.isEmpty()
                                    ? kind == QUALITY
                                            ? quality.read(query)
                                            : signed.read(kind, query)
                                    : matched.getFirst().read(kind, query))
                            .orElse(null);
            if (fact == null
                    || kind != fact.kind()
                    || !check.equals(fact.binding())
                    || fact.original() == null
                    || fact.original().id() == null
                    || !validValue(check, kind, fact.value())) return Optional.empty();
            if (kind == QUALITY && !checkPoints(check, (Quality) fact.value(), refs))
                return Optional.empty();
            values.put(kind, fact.value());
            refs.put(kind.name(), fact.original());
        }
        var now = clock.instant();
        for (var ref : refs.values()) {
            if (ref.validFrom() == null
                    || ref.validFrom().isAfter(now)
                    || ref.validUntil() == null
                    || !now.isBefore(ref.validUntil())) return Optional.empty();
        }
        var sign = (SignOff) values.get(SIGN_OFF);
        return Optional.of(
                new Proof(
                        refs.get(needed.getFirst().name()).id(),
                        values.get(PHOTO) instanceof Photo p ? p.id() : null,
                        sign == null ? null : sign.signature(),
                        values.get(COST) instanceof Cost c ? c.total() : null,
                        values.get(DOWNTIME) instanceof Downtime d ? d.minutes() : null,
                        values.get(MATERIALS) instanceof Consumption materials
                                ? materials.changes()
                                : null,
                        sign == null ? null : sign.ratings(),
                        refs));
    }

    private boolean validValue(Check check, Kind kind, Value value) {
        return switch (kind) {
            case QUALITY -> value instanceof Quality;
            case PHOTO ->
                    value instanceof Photo p
                            && p.id() != null
                            && files.forDocument("WO", check.order()).stream()
                                    .anyMatch(
                                            f ->
                                                    p.id().equals(f.id())
                                                            && f.mimeType() != null
                                                            && f.mimeType().startsWith("image/"));
            case COST -> value instanceof Cost c && exactCost(c.total());
            case DOWNTIME -> value instanceof Downtime d && d.minutes() >= 0;
            case MATERIALS -> value instanceof Consumption c && validLines(c.changes());
            case SIGN_OFF ->
                    value instanceof SignOff s
                            && s.signature() != null
                            && (!"accept".equals(check.action())
                                    || WorkExecution.validRatings(s.ratings()))
                            && currentSignature(check, s.signature());
            default -> value instanceof Confirmed;
        };
    }

    private boolean currentSignature(Check check, UUID id) {
        var status = signatures.verify(id);
        return status != null
                && status.valid()
                && id.equals(status.id())
                && check.actor().equals(status.signerUserId());
    }

    private boolean validLines(List<Material> lines) {
        if (lines == null) return false;
        Set<UUID> seen = new HashSet<>();
        for (var line : lines) {
            if (line.change() == null
                    || !seen.add(line.change())
                    || line.line() == null
                    || line.store() == null
                    || line.item() == null
                    || line.quantity() == null
                    || line.quantity().signum() <= 0) return false;
        }
        return true;
    }

    // 清单和结果分别核对，不能以相同条数替代逐项匹配。有效期由外层统一复核。
    private boolean checkPoints(Check check, Quality quality, Map<String, Reference> refs) {
        if (quality.required() == null
                || quality.results() == null
                || !records.round(check.order(), check.version()).equals(quality.round()))
            return false;
        var required = new HashMap<UUID, HoldPoint>();
        for (var step : quality.required()) {
            if (step.step() == null || required.put(step.step(), step) != null) return false;
        }
        var seen = new HashSet<UUID>();
        for (var item : quality.results()) {
            var step = required.remove(item.step());
            if (step == null
                    || !quality.round().equals(item.round())
                    || !"PASSED".equals(item.status())
                    || item.record() == null
                    || item.record().id() == null
                    || !seen.add(item.record().id())
                    || (step.measurementRequired()
                            && (item.measurement() == null || item.measurement().isBlank())))
                return false;
            refs.put("QUALITY." + step.step(), item.record());
        }
        return required.isEmpty();
    }

    // B04 act_cost_total numeric(14,2)，不截断、不舍入，不从预估反推。
    private static final int COST_PRECISION = 14;
    private static final int COST_SCALE = 2;

    private static boolean exactCost(java.math.BigDecimal amount) {
        if (amount == null || amount.signum() < 0) return false;
        var exact = amount.stripTrailingZeros();
        return exact.scale() <= COST_SCALE
                && (long) exact.precision() - exact.scale() <= COST_PRECISION - COST_SCALE;
    }
}

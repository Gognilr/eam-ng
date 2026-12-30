package com.plant.eam.maint.app;

import static com.plant.eam.maint.app.WorkOrderService.*;

import com.plant.eam.config.api.DictionaryApi;
import com.plant.eam.maint.app.ExecutionDesk.ExecutionInput;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
public class WorkCosts {
    public record RateInput(
            @NotBlank @Pattern(regexp = "LABOR|MACHINE") String kind,
            @NotBlank @Size(max = 32) String code,
            @Size(max = 10) String unitKind,
            @Size(max = 100) String name,
            @Size(max = 10) String unit,
            @NotNull @PositiveOrZero @Digits(integer = 8, fraction = 2) BigDecimal price,
            @NotNull LocalDate fromDate,
            LocalDate toDate) {}

    public record RateVersion(
            UUID id,
            String kind,
            String code,
            String unitKind,
            String name,
            String unit,
            BigDecimal price,
            LocalDate fromDate,
            LocalDate toDate) {}

    public record ActualCost(
            RateVersion rate,
            LocalDate workDate,
            BigDecimal quantity,
            BigDecimal price,
            String coefficientCode,
            BigDecimal coefficient,
            BigDecimal amount,
            String basis) {}

    private final JdbcTemplate db;
    private final DictionaryApi dictionary;
    private final ObjectMapper json;

    WorkCosts(JdbcTemplate db, DictionaryApi dictionary, ObjectMapper json) {
        this.db = db;
        this.dictionary = dictionary;
        this.json = json;
    }

    List<RateVersion> rates() {
        return db.query(
                """
                select id,kind,code,unit_kind,name,unit,price,effective_from,effective_to
                from maint.work_rate order by kind,code,unit_kind,effective_from desc
                """,
                (r, n) ->
                        new RateVersion(
                                r.getObject(1, UUID.class),
                                r.getString(2),
                                r.getString(3),
                                r.getString(4),
                                r.getString(5),
                                r.getString(6),
                                r.getBigDecimal(7),
                                r.getObject(8, LocalDate.class),
                                r.getObject(9, LocalDate.class)));
    }

    UUID publish(UUID actor, RateInput input, OffsetDateTime now) {
        if (input == null || input.toDate() != null && input.toDate().isBefore(input.fromDate()))
            throw bad();
        var code = input.code().strip();
        String name = input.name(), unit = input.unit(), type = "";
        if ("LABOR".equals(input.kind())) {
            if (blank(input.unitKind())
                    || !Set.of("INTERNAL", "RESIDENT", "OUTSOURCE").contains(input.unitKind()))
                throw bad();
            type = input.unitKind();
            name = dictionary.requireEnabledForReference("WO_TRADE", code).name();
            unit = "小时";
        } else if (blank(name) || blank(unit)) throw bad();
        db.queryForList(
                "select pg_advisory_xact_lock(hashtextextended(?,4))",
                input.kind() + "/" + code + "/" + type);
        if (Boolean.TRUE.equals(
                db.queryForObject(
                        """
                select exists(select 1 from maint.work_rate where kind=? and code=? and unit_kind=?
                    and daterange(effective_from,effective_to,'[]') && daterange(?,?,'[]'))
                """,
                        Boolean.class,
                        input.kind(),
                        code,
                        type,
                        input.fromDate(),
                        input.toDate()))) throw missing("单价生效区间重叠");
        return db.queryForObject(
                """
                insert into maint.work_rate(created_at,created_by,updated_at,updated_by,kind,code,unit_kind,
                    name,unit,price,effective_from,effective_to) values(?,?,?,?,?,?,?,?,?,?,?,?) returning id
                """,
                UUID.class,
                now,
                actor,
                now,
                actor,
                input.kind(),
                code,
                type,
                name.strip(),
                unit.strip(),
                input.price(),
                input.fromDate(),
                input.toDate());
    }

    ActualCost calculate(ExecutionInput input, OffsetDateTime now) {
        var date = input.workDate();
        if (date == null || date.isAfter(now.toLocalDate()) || input.quantity() == null)
            throw bad();
        var rate =
                rates().stream()
                        .filter(
                                r ->
                                        r.id().equals(input.original())
                                                && !date.isBefore(r.fromDate())
                                                && (r.toDate() == null
                                                        || !date.isAfter(r.toDate())))
                        .findFirst()
                        .orElseThrow(() -> missing("工作日的单价版本"));
        var price = input.price() == null ? rate.price() : input.price();
        if (price.compareTo(rate.price()) != 0 && blank(input.text())) throw missing("改价原因");
        var coefficient = BigDecimal.ONE;
        if (!blank(input.coefficient())) {
            if (!"LABOR".equals(rate.kind())) throw bad();
            var item = dictionary.requireEnabledForReference("WO_LABOR_COEF", input.coefficient());
            try {
                coefficient = new BigDecimal(Objects.toString(item.extra().get("coef"), ""));
            } catch (NumberFormatException ex) {
                throw missing("有效工时系数");
            }
            if (coefficient.signum() <= 0) throw missing("有效工时系数");
        }
        return new ActualCost(
                rate,
                date,
                input.quantity(),
                price,
                input.coefficient(),
                coefficient,
                price.multiply(coefficient).multiply(input.quantity()),
                input.text());
    }

    List<ActualCost> entries(UUID order) {
        return db.query(
                "select details::text from maint.wo_action where wo_id=? and action='cost' order by version",
                (r, n) -> json.readValue(r.getString(1), ActualCost.class),
                order);
    }
}

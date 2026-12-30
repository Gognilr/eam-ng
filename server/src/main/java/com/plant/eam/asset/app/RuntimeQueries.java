package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.RunEventAccess.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.api.RuntimeView.*;
import com.plant.eam.asset.domain.*;
import com.plant.eam.asset.domain.RuntimeTimeline.Total;
import com.plant.eam.common.PageResult;
import com.plant.eam.common.api.BizException;
import com.plant.eam.lifecycle.api.ActionInfo;
import java.math.BigDecimal;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.BiFunction;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Transactional(readOnly = true)
public class RuntimeQueries implements RuntimeApi {
    private static final int MAX_PAGE_SIZE = 500;

    private final RunEventAccess access;
    private final RunEventStore events;
    private final RunEventCommands commands;
    private final Clock clock;

    RuntimeQueries(
            RunEventAccess access, RunEventStore events, RunEventCommands commands, Clock clock) {
        this.access = access;
        this.events = events;
        this.commands = commands;
        this.clock = clock;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordRunEvent(RunEventCmd cmd) {
        commands.fromSource(cmd);
    }

    private <T> T read(UUID id, BiFunction<Access, RuntimeTimeline, T> query) {
        var before = access.read(id);
        var value = query.apply(before, events.timeline(id));
        access.unchanged(before);
        return value;
    }

    public PageResult<RunEventView> list(UUID id, int page, int size) {
        if (page < 1 || size < 1 || size > MAX_PAGE_SIZE) throw bad();
        return read(
                id,
                (current, line) -> {
                    var rows =
                            events.page(id, (page - 1L) * size, size).stream()
                                    .map(
                                            row ->
                                                    row.view(
                                                            current.parent(),
                                                            current.writable(),
                                                            line.needsReview()))
                                    .toList();
                    return new PageResult<>(rows, events.count(id), page, size);
                });
    }

    public RuntimeView statistics(UUID id, OffsetDateTime from, OffsetDateTime to) {
        return read(
                id,
                (current, line) -> {
                    var end = cutoff(to);
                    var period = line.range(cutoff(from), end);
                    var aggregate = period.total();
                    var cumulative = line.cumulative(end);
                    var months = new TreeMap<YearMonth, Total>();
                    var days = new ArrayList<RuntimeDay>();
                    period.days()
                            .forEach(
                                    (day, value) -> {
                                        months.merge(YearMonth.from(day), value, Total::plus);
                                        days.add(
                                                new RuntimeDay(
                                                        day,
                                                        value.micros(),
                                                        value.hours(),
                                                        value.starts()));
                                    });
                    var monthly = new ArrayList<RuntimeMonth>();
                    months.forEach(
                            (month, value) ->
                                    monthly.add(
                                            new RuntimeMonth(
                                                    month.toString(),
                                                    value.micros(),
                                                    value.hours(),
                                                    value.starts())));
                    var parent = current.parent();
                    var actions = new ArrayList<ActionInfo>();
                    if (current.writable() && RuntimeProjection.operating(parent)) {
                        if (!parent.usageBlocked())
                            actions.add(new ActionInfo("start", "登记启动", "按实物登记启动时刻", false));
                        if (line.needsReview() || line.runningAt(clock.instant()))
                            actions.add(new ActionInfo("stop", "登记停止", "按实物登记停止时刻", false));
                    }
                    return new RuntimeView(
                            id,
                            parent.version(),
                            from,
                            to,
                            line.runningAt(end),
                            line.needsReview(),
                            aggregate.micros(),
                            aggregate.hours(),
                            aggregate.starts(),
                            cumulative.micros(),
                            cumulative.hours(),
                            List.copyOf(days),
                            List.copyOf(monthly),
                            events.segments(id, line, cutoff(from), end),
                            List.copyOf(actions));
                });
    }

    @Override
    public BigDecimal cumulativeHours(UUID id, OffsetDateTime at) {
        return read(id, (current, line) -> checked(line).cumulative(cutoff(at)).hours());
    }

    @Override
    public BigDecimal hoursBetween(UUID id, OffsetDateTime from, OffsetDateTime to) {
        return read(
                id,
                (current, line) -> checked(line).range(cutoff(from), cutoff(to)).total().hours());
    }

    @Override
    public boolean isRunning(UUID id) {
        return read(id, (current, line) -> checked(line).runningAt(clock.instant()));
    }

    private RuntimeTimeline checked(RuntimeTimeline line) {
        if (line.needsReview()) throw new BizException(AssetErrors.RUN_SEQUENCE_INVALID);
        return line;
    }

    private Instant cutoff(OffsetDateTime at) {
        if (at == null || at.toInstant().isAfter(clock.instant())) throw bad();
        return at.toInstant().truncatedTo(ChronoUnit.MICROS);
    }
}

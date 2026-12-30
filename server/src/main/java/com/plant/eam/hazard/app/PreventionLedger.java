package com.plant.eam.hazard.app;

import static com.plant.eam.hazard.api.HazardModel.*;
import static com.plant.eam.hazard.api.PreventionModel.*;
import static com.plant.eam.hazard.app.HazardAccess.*;
import static com.plant.eam.hazard.app.PreventionStore.*;
import static com.plant.eam.hazard.domain.GovernanceRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.hazard.spi.HazardRecipients;
import com.plant.eam.notify.api.*;
import com.plant.eam.rule.api.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "快照只在服务端归档，交付前逐单核当前数据范围；督办按责任人和已发布规则解析")
public class PreventionLedger {
    private static final int SCORE_SCALE = 2;
    private static final int YEAR_LENGTH = 4;

    private final PreventionStore s;
    private final RuleMatchesApi rules;
    private final ObjectProvider<HazardRecipients> recipients;

    PreventionLedger(
            PreventionStore s, RuleMatchesApi rules, ObjectProvider<HazardRecipients> recipients) {
        this.s = s;
        this.rules = rules;
        this.recipients = recipients;
    }

    Set<UUID> resolve(UUID version, Object policy, UUID owner, UUID org) {
        var resolver = recipients.getIfUnique();
        if (policy == null || resolver == null || version == null) return Set.of();
        var found = resolver.resolve(version, policy, owner, org);
        return found == null || found.isEmpty() ? Set.of() : s.users.activeAccountIds(found);
    }

    private BigDecimal points(DictionaryItemView option, String key) {
        var v = option.extra().get(key);
        if (v == null && "majorBonus".equals(key)) return BigDecimal.ZERO;
        if (!(v instanceof Number n)) throw changed();
        var amount = new BigDecimal(n.toString());
        check(amount.signum() >= 0 && amount.stripTrailingZeros().scale() <= SCORE_SCALE);
        return amount;
    }

    private void credit(HazardView row, UUID actor, String reason, BigDecimal delta) {
        s.db.update(
                """
            insert into hazard.act_point(created_at,created_by,hazard_id,user_id,doc_version,reason,points,period)
            select ?,?,id,created_by,?,?,?,? from hazard.hazard where id=? and source='SNAPSHOT'
            """,
                s.now(),
                actor,
                row.version() + 1,
                reason,
                delta,
                YearMonth.from(s.now()).toString(),
                row.id());
    }

    void major(HazardView row, UUID actor) {
        if (!"SNAPSHOT".equals(row.source()) || !s.switches.enabledForWrite(ACT)) return;
        s.db.update("update hazard.hazard set bonus_eligible=true where id=?", row.id());
        var rating =
                s.db.queryForObject(
                        "select act_rating from hazard.hazard where id=?", String.class, row.id());
        if (rating != null)
            extra(row, actor, s.catalog.requireEnabledForReference("ACT_LEVEL", rating));
    }

    private void extra(HazardView row, UUID actor, DictionaryItemView option) {
        boolean eligible =
                Boolean.TRUE.equals(
                        s.db.queryForObject(
                                "select major and bonus_eligible from hazard.hazard where id=?",
                                Boolean.class,
                                row.id()));
        boolean paid =
                !s.db.queryForList(
                                "select id from hazard.act_point where hazard_id=? and reason='MAJOR_BONUS'",
                                UUID.class,
                                row.id())
                        .isEmpty();
        if (bonus(true, eligible, paid)) {
            var amount = points(option, "majorBonus");
            if (amount.signum() > 0) credit(row, actor, "MAJOR_BONUS", amount);
            s.db.update("update hazard.hazard set bonus_eligible=false where id=?", row.id());
        }
    }

    void rate(HazardView row, UUID actor, Governance cmd) {
        if (!s.switches.enabledForWrite(ACT) || !"SNAPSHOT".equals(row.source())) throw denied();
        var option = s.catalog.requireEnabledForReference("ACT_LEVEL", text(cmd.level()));
        var before =
                s.db.queryForMap(
                        "select act_rating,act_points from hazard.hazard where id=?", row.id());
        boolean rated = before.get("act_rating") != null;
        if (rated) text(cmd.note());
        check(!option.code().equals(before.get("act_rating")));
        var amount = points(option, "points");
        credit(
                row,
                actor,
                rated ? "ADJUST" : "RATING",
                adjust(amount, (BigDecimal) before.get("act_points")));
        extra(row, actor, option);
        s.db.update(
                "update hazard.hazard set act_rating=?,act_points=? where id=?",
                option.code(),
                amount,
                row.id());
    }

    BigDecimal mine(UUID user) {
        var year = String.valueOf(s.now().getYear());
        return s.db.queryForObject(
                "select coalesce(sum(points),0) from hazard.act_point where user_id=? and left(period,4)=?",
                BigDecimal.class,
                user,
                year);
    }

    private record Period(YearMonth from, YearMonth to) {}

    private Period range(String period) {
        check(period != null && period.matches("[1-9][0-9]{3}(-Q[1-4]|-0[1-9]|-1[0-2])?"));
        int y = Integer.parseInt(period.substring(0, 4));
        if (period.length() == YEAR_LENGTH)
            return new Period(YearMonth.of(y, 1), YearMonth.of(y, 12));
        if (period.contains("Q")) {
            int end = Integer.parseInt(period.substring(6)) * 3;
            return new Period(YearMonth.of(y, end - 2), YearMonth.of(y, end));
        }
        return new Period(YearMonth.parse(period), YearMonth.parse(period));
    }

    private void archive(String period) {
        var r = range(period);
        check(r.to().isBefore(YearMonth.from(s.now())));
        var rows =
                s.db.query(
                        """
            select p.user_id,sum(p.points) as total,count(distinct p.hazard_id),
                count(distinct p.hazard_id) filter(where h.status not in ('NOT_HAZARD','DUPLICATE','DRAFT','PENDING_VERIFY'))
            from hazard.act_point p join hazard.hazard h on h.id=p.hazard_id
            where period between ? and ? group by p.user_id order by total desc,p.user_id
            """,
                        (q, n) ->
                                new ActRow(
                                        q.getObject(1, UUID.class),
                                        q.getBigDecimal(2),
                                        q.getLong(3),
                                        q.getLong(4)),
                        r.from().toString(),
                        r.to().toString());
        s.db.update(
                "insert into hazard.act_ranking(period,created_at,rows) values(?,?,?::jsonb) on conflict do nothing",
                period,
                s.now(),
                s.encode(rows));
    }

    public void archive() {
        if (!s.switches.enabledForWrite(ACT)) return;
        var end = YearMonth.from(s.now()).minusMonths(1);
        archive(end.toString());
        if (end.getMonth().firstMonthOfQuarter().plus(2) == end.getMonth())
            archive(end.getYear() + "-Q" + end.get(java.time.temporal.IsoFields.QUARTER_OF_YEAR));
        if (end.getMonth() == java.time.Month.DECEMBER) archive(String.valueOf(end.getYear()));
    }

    public ActSheet ranking(String period, boolean generate) {
        var actor = s.actor(false, RANK);
        if (!s.access.has(actor, VIEW)) throw denied();
        var r = range(period);
        if (generate) {
            if (!s.access.has(actor, RATE) || !s.switches.enabledForWrite(ACT)) throw denied();
            archive(period);
        }
        for (var id :
                s.db.queryForList(
                        "select distinct hazard_id from hazard.act_point where period between ? and ?",
                        UUID.class,
                        r.from().toString(),
                        r.to().toString())) if (!s.access.visible(actor, id)) throw missing();
        var sheet =
                s
                        .db
                        .query(
                                "select rows,created_at from hazard.act_ranking where period=?",
                                (q, n) ->
                                        new ActSheet(
                                                period,
                                                List.of(
                                                        s.json.readValue(
                                                                q.getString(1), ActRow[].class)),
                                                q.getObject(2, OffsetDateTime.class)),
                                period)
                        .stream()
                        .findFirst()
                        .orElseThrow(HazardAccess::missing);
        s.log(actor.userId(), null, "act.ranking", Map.of("period", period));
        return sheet;
    }

    private void send(
            UUID id,
            OffsetDateTime due,
            UUID recipient,
            String key,
            String message,
            boolean early) {
        if (s.db.update(
                        """
            insert into hazard.deadline_notice(hazard_id,due_at,recipient,kind)
            values(?,?,?,?) on conflict do nothing
            """,
                        id,
                        due,
                        recipient,
                        key)
                == 1)
            s.notify.publish(
                    new NotifyCommand(
                            recipient,
                            early ? "hazard.hazard.due-soon" : "hazard.hazard.overdue",
                            "DUE",
                            early ? "隐患即将到期" : "隐患整改超期",
                            message,
                            DOC,
                            id));
    }

    public void deadlines() {
        var now = s.now();
        s.db.query(
                """
            select id,due_at,level_code,owner_org_id,resp_org_id,resp_person_id from hazard.hazard
            where status in ('PENDING_RECTIFY','RECTIFYING','PENDING_PLAN','PLAN_APPROVAL','PENDING_MAJOR_CONFIRM')
            and due_at<=? order by id for update skip locked
            """,
                q -> {
                    var id = q.getObject(1, UUID.class);
                    var due = q.getObject(2, OffsetDateTime.class);
                    var level = q.getString(3);
                    var owner = q.getObject(4, UUID.class);
                    var unit = q.getObject(5, UUID.class);
                    boolean early = !due.isBefore(now);
                    s.users
                            .userOfPerson(q.getObject(6, UUID.class))
                            .filter(u -> u.active())
                            .ifPresent(
                                    u ->
                                            send(
                                                    id,
                                                    due,
                                                    u.id(),
                                                    early ? "DUE" : "OVERDUE",
                                                    "请核对原单整改期限及落实情况",
                                                    early));
                    if (!early)
                        rules.matchingRows(
                                        "HAZARD_ESCALATION",
                                        new Facts(
                                                Map.of(
                                                        "hazard.level",
                                                        level,
                                                        "hazard.overdueDays",
                                                        days(due, now))))
                                .ifPresent(
                                        matches -> {
                                            for (var row : matches.rows())
                                                for (var user :
                                                        resolve(
                                                                matches.versionId(),
                                                                row.get("escalateTo"),
                                                                owner,
                                                                unit)) {
                                                    String message =
                                                            text((String) row.get("message"));
                                                    send(
                                                            id,
                                                            due,
                                                            user,
                                                            s.hash("escalate", row),
                                                            message,
                                                            false);
                                                }
                                        });
                },
                now.plusHours(1));
    }
}

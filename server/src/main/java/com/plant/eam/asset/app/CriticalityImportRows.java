package com.plant.eam.asset.app;

import com.plant.eam.asset.app.CriticalityImportAccess.Target;
import com.plant.eam.asset.app.CriticalityImportDef.*;
import com.plant.eam.asset.app.CriticalityModelQueryService.Evaluation;
import com.plant.eam.asset.domain.CriticalityModel.Scores;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.*;
import com.plant.eam.common.security.NoDataScope;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;
import tools.jackson.databind.ObjectMapper;

/** Q-686、Q-687：锁定原实物后按上海自然日顺序追加，按原创建人及业务行识别重传。 */
@Component
@NoDataScope(reason = "评估只能经原设备 READ 和 WRITE、位置 READ、人员可见及定义权限核对；来源限本人，提交前再核")
final class CriticalityImportRows {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate jdbc;
    private final CriticalityImportAccess access;
    private final CriticalityModelQueryService models;
    private final AuditApi audit;
    private final ObjectMapper mapper;
    private final Clock clock;

    CriticalityImportRows(
            JdbcTemplate jdbc,
            CriticalityImportAccess access,
            CriticalityModelQueryService models,
            AuditApi audit,
            ObjectMapper mapper,
            Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.models = models;
        this.audit = audit;
        this.mapper = mapper;
        this.clock = clock;
    }

    boolean visible(UUID actor, String employee) {
        access.require(actor);
        return access.person(actor, employee, false).isPresent();
    }

    boolean readable(UUID actor, UUID job, String source) {
        return access.readable(actor, job, source);
    }

    private record History(
            UUID id,
            OffsetDateTime at,
            UUID assessor,
            String level,
            BigDecimal score,
            String basis,
            String snapshot,
            Scores scores,
            UUID actor,
            int version) {}

    private record Receipt(
            UUID origin,
            UUID equipment,
            UUID location,
            UUID installation,
            int version,
            UUID assessment,
            LocalDate date) {}

    record Plan(
            Input input,
            Target target,
            RowResult checked,
            History previous,
            Evaluation evaluation) {}

    Plan plan(ImportRow row, ImportContext context, Input input) {
        if (context.jobId() == null || context.sourceHash() == null)
            throw new BizException(CommonErrors.ACCESS_DENIED);
        var actor = context.operatorId();
        if (input.date().isAfter(LocalDate.ofInstant(clock.instant(), SHANGHAI)))
            throw new Invalid("assessmentDate", "评估日期不能晚于上海本地今天");
        var target = access.resolve(actor, input, context.confirming());
        var device = target.device();
        var previous = latest(device.id());
        var receipt = receipt(actor, input.hash());
        Evaluation evaluation = null;
        if (receipt != null) {
            if (!Objects.equals(receipt.origin(), target.origin())
                    || !device.id().equals(receipt.equipment())
                    || !device.location().equals(receipt.location())
                    || !target.installation().id().equals(receipt.installation())
                    || device.version() != receipt.version()
                    || previous == null
                    || !previous.id().equals(receipt.assessment())
                    || !previous.assessor().equals(target.assessor())
                    || !actor.equals(previous.actor())
                    || !receipt.date().equals(input.date())
                    || !previous.at().equals(instant(input.date()))
                    || !previous.level().equals(device.level())
                    || !previous.at().equals(device.assessedAt()))
                throw new Invalid("equipmentVersion", "原评估的人员、安装、版本或最新结论已变化，请核对历史");
        } else {
            if (target.expected() != device.version())
                throw new Invalid("equipmentVersion", "请核对原设备及当前版本");
            if ((previous != null && !input.date().isAfter(day(previous.at())))
                    || (device.assessedAt() != null
                            && !input.date().isAfter(day(device.assessedAt()))))
                throw new Invalid("assessmentDate", "评估日须晚于最新评估，同日只允许原成功行回读");
            evaluation = evaluate(row, target.device().forced(), context.confirming());
        }
        var binding =
                ImportFingerprint.of(
                        input.hash(),
                        mapper.writeValueAsString(target),
                        mapper.writeValueAsString(previous),
                        mapper.writeValueAsString(receipt),
                        evaluation == null ? null : evaluation.modelSnapshot());
        access.require(actor);
        return new Plan(
                input,
                target,
                new RowResult(List.of(), receipt == null ? "CREATED" : "REPLAYED", binding),
                previous,
                evaluation);
    }

    private LocalDate day(OffsetDateTime at) {
        return at.atZoneSameInstant(SHANGHAI).toLocalDate();
    }

    private OffsetDateTime instant(LocalDate date) {
        return date.atStartOfDay(SHANGHAI).toInstant().atOffset(ZoneOffset.UTC);
    }

    private Receipt receipt(UUID actor, String hash) {
        var rows =
                jdbc.query(
                        """
            select t07_receipt_id,equipment_id,location_id,installation_id,equipment_version,assessment_id,assessment_date
            from asset.criticality_import_receipt where created_by=? and row_sha256=?
            """,
                        (r, n) ->
                                new Receipt(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        r.getObject(3, UUID.class),
                                        r.getObject(4, UUID.class),
                                        r.getInt(5),
                                        r.getObject(6, UUID.class),
                                        r.getObject(7, LocalDate.class)),
                        actor,
                        hash);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private History latest(UUID equipment) {
        var rows =
                jdbc.query(
                        """
            select id,assessed_at,assessor_id,result_level,weighted_score,basis,model_snapshot::text,
                s_score,e_score,p_score,m_score,f_score,created_by,version
            from asset.criticality_assessment where equipment_id=? order by assessed_at desc,id desc limit 1
            """,
                        (r, n) ->
                                new History(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, OffsetDateTime.class),
                                        r.getObject(3, UUID.class),
                                        r.getString(4),
                                        r.getBigDecimal(5),
                                        r.getString(6),
                                        r.getString(7),
                                        new Scores(
                                                r.getInt(8),
                                                r.getInt(9),
                                                r.getInt(10),
                                                r.getInt(11),
                                                r.getInt(12)),
                                        r.getObject(13, UUID.class),
                                        r.getInt(14)),
                        equipment);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private Evaluation evaluate(ImportRow row, String forced, boolean confirming) {
        try {
            var current = confirming ? models.current() : models.preview();
            var allowed = current.model().allowedScores();
            var result =
                    current.evaluate(
                            new Scores(
                                    score(row, "sScore", allowed),
                                    score(row, "eScore", allowed),
                                    score(row, "pScore", allowed),
                                    score(row, "mScore", allowed),
                                    score(row, "fScore", allowed)),
                            forced);
            // hardcode-ok: B01 §9 weighted_score 为 numeric(5,2)。
            if (result.result().weightedScore().precision() > 5)
                throw new Invalid(null, "加权总分超出可保存范围，请核对模型");
            return result;
        } catch (IllegalArgumentException | BizException ex) {
            throw new Invalid(null, "请核对当前评估模型与子类强制等级");
        }
    }

    private int score(ImportRow row, String key, Set<Integer> allowed) {
        String value = CriticalityImportDef.cell(row, key);
        if (value != null && value.matches("-?[0-9]{1,5}")) {
            int number = Integer.parseInt(value);
            if (allowed.contains(number)) return number;
        }
        throw new Invalid(key, "请填写当前模型允许的整数分值");
    }

    private String basis(Evaluation evaluation) {
        var result = evaluation.result();
        return switch (result.basis()) {
            case CLASSIFICATION -> "设备子类本节点强制定为 " + result.level() + " 级";
            case DIRECT_A -> "安全或环保分值命中模型直接定为 A 级条件";
            case WEIGHTED -> "按未舍入加权总分与模型阈值比较，定为 " + result.level() + " 级";
        };
    }

    UpsertResult write(ImportRow row, ImportContext context, Plan plan) {
        UUID actor = context.operatorId();
        if (!context.confirming()
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly())
            throw changed();
        access.require(actor);
        var target = plan.target();
        var previous = plan.previous();
        if (plan.evaluation() == null) {
            // 只关联新私有结果的范围，原文件、业务回执、评估与设备均不改。
            jdbc.update(
                    """
                insert into asset.criticality_import_result_ref(created_at,created_by,job_id,receipt_id)
                select ?,created_by,?,id from asset.criticality_import_receipt
                where created_by=? and row_sha256=? and assessment_id=? and source_sha256<>?
                """,
                    OffsetDateTime.now(clock),
                    context.jobId(),
                    actor,
                    plan.input().hash(),
                    previous.id(),
                    context.sourceHash());
            verifyUntilCommit(actor, plan, target, previous);
            return result(target, previous, true);
        }
        var device = target.device();
        var evaluation = plan.evaluation();
        var result = evaluation.result();
        var scores = result.scores();
        var date = plan.input().date();
        var assessed = instant(date);
        var now = OffsetDateTime.now(clock);
        var explanation = basis(evaluation);
        var id =
                jdbc.queryForObject(
                        """
            insert into asset.criticality_assessment(created_at,created_by,equipment_id,
                s_score,e_score,p_score,m_score,f_score,weighted_score,result_level,basis,model_snapshot,
                assessor_id,assessed_at)
            values(?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?) returning id
            """,
                        UUID.class,
                        now,
                        actor,
                        device.id(),
                        scores.s(),
                        scores.e(),
                        scores.p(),
                        scores.m(),
                        scores.f(),
                        result.weightedScore(),
                        result.level(),
                        explanation,
                        evaluation.modelSnapshot(),
                        target.assessor(),
                        assessed);
        if (id == null
                || jdbc.update(
                                """
            update asset.equipment set criticality=?,criticality_at=?,updated_at=?,updated_by=?,version=version+1
            where id=? and version=? and location_id=? and class_id=?
            """,
                                result.level(),
                                assessed,
                                now,
                                actor,
                                device.id(),
                                device.version(),
                                device.location(),
                                device.classification())
                        != 1) throw changed();
        var saved = target.written(result.level(), assessed);
        UUID auditId =
                audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "asset.equipment.assess-criticality",
                                "asset",
                                "EQUIPMENT",
                                device.id(),
                                actor,
                                null,
                                "导入设备关键性评估",
                                Map.of(
                                        "assessmentId",
                                        id,
                                        "jobId",
                                        context.jobId(),
                                        "sheetIndex",
                                        row.sheetIndex(),
                                        "rowNumber",
                                        row.rowNumber(),
                                        "equipmentVersion",
                                        saved.device().version())));
        if (auditId == null
                || jdbc.update(
                                """
            insert into asset.criticality_import_receipt(
                created_at,created_by,job_id,source_sha256,sheet_index,sheet_name,row_no,row_sha256,
                t07_receipt_id,equipment_id,location_id,installation_id,equipment_version,assessment_id,
                assessment_date,class_id,class_version,force_criticality,audit_id)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """,
                                now,
                                actor,
                                context.jobId(),
                                context.sourceHash(),
                                row.sheetIndex(),
                                row.sheetName(),
                                row.rowNumber(),
                                plan.input().hash(),
                                target.origin(),
                                device.id(),
                                device.location(),
                                target.installation().id(),
                                saved.device().version(),
                                id,
                                date,
                                device.classification(),
                                device.classVersion(),
                                device.forced(),
                                auditId)
                        != 1) throw changed();

        var history = latest(device.id());
        if (history == null
                || !id.equals(history.id())
                || !assessed.equals(history.at())
                || !actor.equals(history.actor())
                || !scores.equals(history.scores())
                || !target.assessor().equals(history.assessor())
                || !result.weightedScore().equals(history.score())
                || !result.level().equals(history.level())
                || !explanation.equals(history.basis())
                || !Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                "select ?::jsonb=?::jsonb",
                                Boolean.class,
                                evaluation.modelSnapshot(),
                                history.snapshot()))) throw changed();
        verifyUntilCommit(actor, plan, saved, history);
        return result(saved, history, false);
    }

    private void verifyUntilCommit(UUID actor, Plan plan, Target expected, History history) {
        var d = expected.device();
        var source =
                new Receipt(
                        expected.origin(),
                        d.id(),
                        d.location(),
                        expected.installation().id(),
                        d.version(),
                        history.id(),
                        plan.input().date());
        var auth = SecurityContextHolder.getContext().getAuthentication();
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly
                                || auth != SecurityContextHolder.getContext().getAuthentication()
                                || !expected.equals(access.resolve(actor, plan.input(), false))
                                || !history.equals(latest(d.id()))
                                || !source.equals(receipt(actor, plan.input().hash()))
                                || plan.input()
                                        .date()
                                        .isAfter(LocalDate.ofInstant(clock.instant(), SHANGHAI))
                                || (plan.evaluation() != null
                                        && !plan.evaluation()
                                                .modelSnapshot()
                                                .equals(models.current().source())))
                            throw changed();
                    }
                });
    }

    private UpsertResult result(Target target, History history, boolean replay) {
        var device = target.device();
        return new UpsertResult(
                history.id(),
                !replay,
                Map.of(
                        "action",
                        replay ? "REPLAYED" : "CREATED",
                        "equipCode",
                        device.code(),
                        "tagNo",
                        device.tag(),
                        "equipmentVersion",
                        device.version(),
                        "assessmentId",
                        history.id().toString(),
                        "assessmentDate",
                        day(history.at()).toString(),
                        "resultLevel",
                        history.level(),
                        "weightedScore",
                        history.score().toPlainString(),
                        "basis",
                        history.basis()),
                replay);
    }

    private static BizException changed() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }
}

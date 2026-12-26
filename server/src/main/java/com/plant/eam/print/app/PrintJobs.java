package com.plant.eam.print.app;

import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.MaintenanceGate;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.file.api.FileApi;
import com.plant.eam.print.api.*;
import com.plant.eam.print.domain.PrintErrors;
import com.plant.eam.print.infra.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.concurrent.DelegatingSecurityContextRunnable;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Service
public class PrintJobs implements LabelJobApi {
    private final JdbcTemplate jdbc;
    private final PrintService print;
    private final OfflinePdfRenderer renderer;
    private final FileApi files;
    private final PrintJobOwner owner;
    private final ParamApi parameters;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final AuditApi audit;
    private final AsyncTaskExecutor executor;
    private final MaintenanceGate maintenanceGate;
    private final TransactionTemplate transactions;

    public PrintJobs(
            JdbcTemplate jdbc,
            PrintService print,
            OfflinePdfRenderer renderer,
            FileApi files,
            PrintJobOwner owner,
            ParamApi parameters,
            Ids ids,
            Clock clock,
            ObjectMapper mapper,
            AuditApi audit,
            @Qualifier("applicationTaskExecutor") AsyncTaskExecutor executor,
            PlatformTransactionManager manager,
            MaintenanceGate maintenanceGate) {
        this.jdbc = jdbc;
        this.print = print;
        this.renderer = renderer;
        this.files = files;
        this.owner = owner;
        this.parameters = parameters;
        this.ids = ids;
        this.clock = clock;
        this.mapper = mapper;
        this.audit = audit;
        this.executor = executor;
        this.maintenanceGate = maintenanceGate;
        this.transactions = new TransactionTemplate(manager);
    }

    public PrintJobView create(String templateCode, List<UUID> docIds) {
        return create(templateCode, docIds, null);
    }

    @Override
    public PrintJobView createLabels(
            LabelPdfRenderer.Template template, LabelPdfRenderer.Paper paper, List<UUID> docIds) {
        if (template == null || paper == null) throw new BizException(PrintErrors.INVALID_TEMPLATE);
        return create(template.name(), docIds, paper);
    }

    private PrintJobView create(
            String templateCode, List<UUID> docIds, LabelPdfRenderer.Paper paper) {
        UUID actor = actor();
        int limit = parameters.requiredInteger("print.pdf.max-batch-size");
        if (limit <= 0
                || docIds == null
                || docIds.isEmpty()
                || docIds.size() > limit
                || docIds.stream().anyMatch(Objects::isNull)
                || docIds.stream().distinct().count() != docIds.size())
            throw new BizException(PrintErrors.INVALID_TEMPLATE);
        List<UUID> documents = List.copyOf(docIds);
        var initialModels = documents.stream().map(doc -> print.model(templateCode, doc)).toList();
        if (paper != null
                && initialModels.stream().anyMatch(model -> !paper.name().equals(model.paper())))
            throw new BizException(PrintErrors.INVALID_TEMPLATE);
        UUID frozenVersion = initialModels.getFirst().versionId();
        if (initialModels.stream().anyMatch(model -> !frozenVersion.equals(model.versionId())))
            throw new BizException(PrintErrors.STATE_CONFLICT);
        // Q-405：记录创建、排队和真实PDF写入均纳入维护排空。
        var admission = maintenanceGate.tryAcquireWrite();
        if (admission == null) throw new BizException(PrintErrors.MAINTENANCE_LOCKED);
        boolean submitted = false;
        try {
            UUID id = ids.newId();
            transactions.executeWithoutResult(
                    status ->
                            jdbc.update(
                                    "insert into sys.prt_job(id,created_at,created_by,template_code,template_version_id,doc_ids,status) values(?,?,?,?,?,?::jsonb,'RUNNING')",
                                    id,
                                    OffsetDateTime.now(clock),
                                    actor,
                                    templateCode,
                                    frozenVersion,
                                    mapper.writeValueAsString(documents)));
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(SecurityContextHolder.getContext().getAuthentication());
            try {
                executor.execute(
                        new DelegatingSecurityContextRunnable(
                                () -> {
                                    try {
                                        perform(id, templateCode, frozenVersion, documents, actor);
                                    } finally {
                                        admission.close();
                                    }
                                },
                                context));
                submitted = true;
            } catch (RuntimeException ex) {
                fail(id, actor);
            }
            return job(id);
        } finally {
            if (!submitted) admission.close();
        }
    }

    public PrintJobView job(UUID id) {
        UUID actor = actor();
        if (!owner.canAccess(actor, id)) throw new BizException(PrintErrors.NOT_FOUND);
        var found =
                jdbc.query(
                        "select id,status,version,file_id,created_at,finished_at from sys.prt_job where id=? and created_by=?",
                        (rs, row) ->
                                new PrintJobView(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("status"),
                                        rs.getInt("version"),
                                        rs.getObject("file_id", UUID.class),
                                        rs.getObject("created_at", OffsetDateTime.class),
                                        rs.getObject("finished_at", OffsetDateTime.class)),
                        id,
                        actor);
        if (found.size() != 1) throw new BizException(PrintErrors.NOT_FOUND);
        return found.getFirst();
    }

    private void perform(
            UUID id, String templateCode, UUID frozenVersion, List<UUID> documents, UUID creator) {
        try {
            if (!creator.equals(actor()) || !owner.canAccess(creator, id))
                throw new BizException(PrintErrors.NOT_FOUND);
            List<PrintModelView> models =
                    documents.stream().map(doc -> print.model(templateCode, doc)).toList();
            if (models.stream().anyMatch(model -> !frozenVersion.equals(model.versionId())))
                throw new BizException(PrintErrors.STATE_CONFLICT);
            byte[] pdf = renderer.render(models);
            transactions.executeWithoutResult(
                    status -> {
                        if (!owner.canAccess(creator, id))
                            throw new BizException(PrintErrors.NOT_FOUND);
                        UUID currentVersion =
                                jdbc.queryForObject(
                                        "select current_version_id from sys.prt_template where code=? and enabled for share",
                                        UUID.class,
                                        templateCode);
                        if (!frozenVersion.equals(currentVersion))
                            throw new BizException(PrintErrors.STATE_CONFLICT);
                        var file = files.upload(new PrintOutputFile(pdf), "PRINT_PDF");
                        files.attachPrivate(file.id(), "PRINT_JOB", id, "PRINT_PDF");
                        for (var model : models)
                            jdbc.update(
                                    "insert into sys.prt_log(id,template_code,version_no,doc_type,doc_id,output,file_id,copies,printed_by,printed_at) values(?,?,?,?,?,'PDF',?,1,?,?)",
                                    ids.newId(),
                                    model.templateCode(),
                                    model.versionNo(),
                                    model.docType(),
                                    model.docId(),
                                    file.id(),
                                    creator,
                                    OffsetDateTime.now(clock));
                        int changed =
                                jdbc.update(
                                        "update sys.prt_job set status='DONE',file_id=?,finished_at=?,updated_at=?,updated_by=?,version=version+1 where id=? and status='RUNNING'",
                                        file.id(),
                                        OffsetDateTime.now(clock),
                                        OffsetDateTime.now(clock),
                                        creator,
                                        id);
                        if (changed != 1) throw new BizException(PrintErrors.STATE_CONFLICT);
                        UUID receipt =
                                audit.log(
                                        new AuditCommand(
                                                "OPERATION",
                                                "print.pdf.done",
                                                "print",
                                                "PRINT_JOB",
                                                id,
                                                creator,
                                                null,
                                                "批量 PDF 已生成",
                                                Map.of("count", models.size())));
                        if (LabelFields.isLabel(templateCode)
                                && (receipt == null || !owner.canAccess(creator, id)))
                            throw new BizException(PrintErrors.STATE_CONFLICT);
                    });
        } catch (RuntimeException ex) {
            fail(id, creator);
        }
    }

    private void fail(UUID id, UUID creator) {
        transactions.executeWithoutResult(
                status ->
                        jdbc.update(
                                "update sys.prt_job set status='FAILED',finished_at=?,updated_at=?,updated_by=?,version=version+1 where id=? and created_by=? and status='RUNNING'",
                                OffsetDateTime.now(clock),
                                OffsetDateTime.now(clock),
                                creator,
                                id,
                                creator));
    }

    private UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p))
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p.userId();
    }
}

package com.plant.eam.lifecycle.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.lifecycle.api.DocLink;
import com.plant.eam.lifecycle.api.DocLinkApi;
import com.plant.eam.lifecycle.api.DocLinkView;
import com.plant.eam.lifecycle.api.DocLinked;
import com.plant.eam.lifecycle.api.DocRef;
import com.plant.eam.lifecycle.api.DocSummary;
import com.plant.eam.lifecycle.api.LinkType;
import com.plant.eam.lifecycle.domain.LifecycleErrors;
import com.plant.eam.lifecycle.infra.JdbcDocLinkRepository;
import com.plant.eam.lifecycle.spi.DocLinkPermissionProvider;
import com.plant.eam.lifecycle.spi.DocSummaryProvider;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DocLinkService implements DocLinkApi {

    private final JdbcDocLinkRepository repository;
    private final DataScopeChecker dataScopeChecker;
    private final CurrentUserApi currentUserApi;
    private final AuditApi auditApi;
    private final ApplicationEventPublisher eventPublisher;
    private final Ids ids;
    private final Clock clock;
    private final Map<String, DocSummaryProvider> summaryProviders;
    private final Map<String, DocLinkPermissionProvider> permissionProviders;

    public DocLinkService(
            JdbcTemplate jdbcTemplate,
            JdbcDocLinkRepository repository,
            DataScopeChecker dataScopeChecker,
            CurrentUserApi currentUserApi,
            AuditApi auditApi,
            ApplicationEventPublisher eventPublisher,
            Ids ids,
            Clock clock,
            List<DocSummaryProvider> summaryProviders,
            List<DocLinkPermissionProvider> permissionProviders) {
        this.repository = repository;
        this.dataScopeChecker = dataScopeChecker;
        this.currentUserApi = currentUserApi;
        this.auditApi = auditApi;
        this.eventPublisher = eventPublisher;
        this.ids = ids;
        this.clock = clock;
        this.summaryProviders = uniqueBy(summaryProviders, DocSummaryProvider::docType);
        this.permissionProviders =
                uniqueBy(permissionProviders, DocLinkPermissionProvider::docType);
    }

    @Override
    @Transactional
    public void link(DocRef from, DocRef to, LinkType type) {
        if (from == null
                || to == null
                || type == null
                || from.docType().isBlank()
                || to.docType().isBlank()) {
            throw new BizException(CommonErrors.VALIDATION_FAILED);
        }
        requireDocType(from.docType());
        requireDocType(to.docType());
        dataScopeChecker.requireRead(from.docType(), from.docId());
        dataScopeChecker.requireWrite(from.docType(), from.docId());
        dataScopeChecker.requireRead(to.docType(), to.docId());

        DocRef source = resolve(from.docType(), from.docId());
        DocRef target = resolve(to.docType(), to.docId());
        CurrentUser current = currentUserApi.current();
        DocLinkPermissionProvider permissionProvider = permissionProviders.get(source.docType());
        String requiredPermission =
                permissionProvider == null ? null : permissionProvider.permissionCode(source);
        if (requiredPermission == null || !current.permissions().contains(requiredPermission)) {
            throw new BizException(CommonErrors.ACCESS_DENIED);
        }

        OffsetDateTime now = OffsetDateTime.now(clock);
        DocLink link = new DocLink(ids.newId(), source, target, type, now, current.id());
        if (!repository.insert(link)) {
            throw new BizException(LifecycleErrors.LINK_ALREADY_EXISTS);
        }
        eventPublisher.publishEvent(
                new DocLinked(
                        source.docType(),
                        source.docId(),
                        source.docNo(),
                        target.docType(),
                        target.docId(),
                        target.docNo(),
                        type,
                        now));
    }

    @Override
    @Transactional(readOnly = true)
    public List<DocLink> linksFrom(String docType, UUID docId) {
        requireDocType(docType);
        dataScopeChecker.requireRead(docType, docId);
        List<DocLink> links = repository.from(docType, docId);
        links.forEach(link -> dataScopeChecker.requireRead(link.to().docType(), link.to().docId()));
        return links;
    }

    @Override
    @Transactional(readOnly = true)
    public List<DocLink> linksTo(String docType, UUID docId) {
        requireDocType(docType);
        dataScopeChecker.requireRead(docType, docId);
        List<DocLink> links = repository.to(docType, docId);
        links.forEach(
                link -> dataScopeChecker.requireRead(link.from().docType(), link.from().docId()));
        return links;
    }

    @Transactional(readOnly = true)
    public List<DocLinkView> views(String docType, UUID docId) {
        Map<UUID, DocLink> links = new LinkedHashMap<>();
        linksFrom(docType, docId).forEach(link -> links.put(link.id(), link));
        linksTo(docType, docId).forEach(link -> links.put(link.id(), link));
        List<DocLinkView> views = new ArrayList<>(links.size());
        for (DocLink link : links.values()) {
            DocRef other = isFrom(link, docType, docId) ? link.to() : link.from();
            views.add(new DocLinkView(link, summary(other)));
        }
        return List.copyOf(views);
    }

    @Transactional
    public void remove(UUID linkId, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new BizException(LifecycleErrors.LINK_REASON_REQUIRED);
        }
        DocLink link =
                repository.find(linkId).orElseThrow(() -> new BizException(CommonErrors.NOT_FOUND));
        requireDocType(link.from().docType());
        requireDocType(link.to().docType());
        dataScopeChecker.requireRead(link.from().docType(), link.from().docId());
        dataScopeChecker.requireRead(link.to().docType(), link.to().docId());

        CurrentUser current = currentUserApi.current();
        OffsetDateTime removedAt = OffsetDateTime.now(clock);
        if (!repository.archive(link, removedAt, current.id(), reason)) {
            throw new BizException(CommonErrors.NOT_FOUND);
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("fromType", link.from().docType());
        detail.put("fromId", link.from().docId());
        detail.put("fromNo", link.from().docNo());
        detail.put("toType", link.to().docType());
        detail.put("toId", link.to().docId());
        detail.put("toNo", link.to().docNo());
        detail.put("linkType", link.linkType().name());
        detail.put("reason", reason);
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        "lifecycle.doc-link.remove",
                        "lifecycle",
                        null,
                        link.id(),
                        current.id(),
                        current.username(),
                        "已解除单据关联",
                        detail));
    }

    private DocRef resolve(String docType, UUID docId) {
        DocSummary summary = summary(docType, docId);
        return new DocRef(docType, docId, summary.docNo());
    }

    private DocSummary summary(DocRef docRef) {
        return summary(docRef.docType(), docRef.docId());
    }

    private DocSummary summary(String docType, UUID docId) {
        DocSummaryProvider provider = summaryProviders.get(docType);
        if (provider == null) {
            throw new BizException(LifecycleErrors.SUMMARY_PROVIDER_UNAVAILABLE);
        }
        DocSummary summary = provider.summary(docId);
        if (summary == null) {
            throw new BizException(CommonErrors.NOT_FOUND);
        }
        return summary;
    }

    private void requireDocType(String docType) {
        if (docType == null || docType.isBlank() || !repository.docTypeExists(docType)) {
            throw new BizException(CommonErrors.NOT_FOUND);
        }
    }

    private static boolean isFrom(DocLink link, String docType, UUID docId) {
        return link.from().docType().equals(docType) && link.from().docId().equals(docId);
    }

    private static <T> Map<String, T> uniqueBy(List<T> items, Function<T, String> key) {
        Map<String, T> result =
                items.stream()
                        .collect(
                                Collectors.toMap(
                                        key,
                                        Function.identity(),
                                        (left, right) -> {
                                            throw new IllegalStateException("单据类型存在重复的生命周期提供方");
                                        }));
        return Map.copyOf(result);
    }
}

package com.plant.eam.search.app;

import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.MaintenanceGate;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.search.api.*;
import com.plant.eam.search.domain.SearchErrors;
import com.plant.eam.search.infra.AttachmentTextExtractor;
import com.plant.eam.search.spi.SearchSourceProvider;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.security.concurrent.DelegatingSecurityContextRunnable;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

@Service
class SearchAttachmentIndexer implements SearchAttachmentApi {
    private final List<SearchSourceProvider> sources;
    private final AttachmentTextExtractor extractor;
    private final SearchIndexApi index;
    private final AsyncTaskExecutor executor;
    private final MaintenanceGate maintenanceGate;

    SearchAttachmentIndexer(
            List<SearchSourceProvider> sources,
            AttachmentTextExtractor extractor,
            SearchIndexApi index,
            @Qualifier("applicationTaskExecutor") AsyncTaskExecutor executor,
            MaintenanceGate maintenanceGate) {
        this.sources = sources;
        this.extractor = extractor;
        this.index = index;
        this.executor = executor;
        this.maintenanceGate = maintenanceGate;
    }

    public CompletionStage<Void> indexAttachment(SearchDocument metadata, UUID fileId) {
        require(metadata);
        var future = new CompletableFuture<Void>();
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(SecurityContextHolder.getContext().getAuthentication());
        var admission = maintenanceGate.tryAcquireWrite();
        if (admission == null) throw new BizException(SearchErrors.MAINTENANCE_LOCKED);
        boolean submitted = false;
        try {
            executor.execute(
                    new DelegatingSecurityContextRunnable(
                            () -> {
                                RuntimeException failure = null;
                                try {
                                    require(metadata);
                                    String text = extractor.extract(fileId);
                                    require(metadata);
                                    index.upsert(
                                            new SearchDocument(
                                                    metadata.docType(),
                                                    metadata.docId(),
                                                    metadata.title(),
                                                    text,
                                                    metadata.ownerOrgId(),
                                                    metadata.specialtyCode(),
                                                    metadata.domainCode(),
                                                    metadata.visibility(),
                                                    metadata.sourceUpdatedAt()));
                                } catch (RuntimeException ex) {
                                    failure =
                                            ex instanceof BizException
                                                    ? ex
                                                    : new BizException(
                                                            SearchErrors.EXTRACTION_FAILED);
                                } finally {
                                    admission.close();
                                }
                                // Q-403：真实写入结束并释放后，才触发可能同步执行的完成订阅者。
                                if (failure == null) future.complete(null);
                                else future.completeExceptionally(failure);
                            },
                            context));
            submitted = true;
        } catch (RuntimeException ex) {
            admission.close();
            future.completeExceptionally(new BizException(SearchErrors.EXTRACTION_FAILED));
        } finally {
            if (!submitted) admission.close();
        }
        return future;
    }

    private void require(SearchDocument doc) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p))
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        if (doc == null) throw new BizException(SearchErrors.INVALID_DOCUMENT);
        var matches = sources.stream().filter(s -> doc.docType().equals(s.docType())).toList();
        if (matches.size() != 1 || !matches.getFirst().canRead(p.userId(), doc.docId()))
            throw new BizException(SearchErrors.SOURCE_UNAVAILABLE);
    }
}

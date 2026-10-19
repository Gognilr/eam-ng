package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.DictionaryApi;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@NoDataScope(reason = "Q-458：创建按可信身份及独立域/专业WRITE关联grant复核，根到父行锁及配置归属模块引用锁")
public class ClassificationCreationService {
    // hardcode-ok: B01分类表列容量与主数据标准第5节固定三层骨架。
    private static final int MAX_NAME_LENGTH = 100, MAX_SCOPE_CODE_LENGTH = 32, MAX_CLASS_LEVEL = 3;
    private final JdbcTemplate jdbc;
    private final ClassificationApi classes;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final DictionaryApi dictionary;
    private final AssetDomainConfiguration domains;
    private final AuditApi audit;
    private final Ids ids;
    private final Clock clock;

    public ClassificationCreationService(
            JdbcTemplate jdbc,
            ClassificationApi classes,
            PermissionApi permissions,
            UserScopeApi scopes,
            DictionaryApi dictionary,
            AssetDomainConfiguration domains,
            AuditApi audit,
            Ids ids,
            Clock clock) {
        this.jdbc = jdbc;
        this.classes = classes;
        this.permissions = permissions;
        this.scopes = scopes;
        this.dictionary = dictionary;
        this.domains = domains;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    public ClassificationRef create(ClassificationCreateRequest request) {
        var actor = actor();
        editor(actor);
        if (request == null
                || request.name() == null
                || request.name().isBlank()
                || request.name().length() > MAX_NAME_LENGTH
                || request.sort() == null) throw new BizException(CommonErrors.BAD_REQUEST);
        var parent = request.parentId() == null ? null : classes.get(request.parentId());
        editor(actor);
        if (request.parentId() != null
                && (parent == null || !request.parentId().equals(parent.id())))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        String domain = parent == null ? request.domainCode() : parent.domainCode(),
                specialty = parent == null ? request.specialtyCode() : parent.specialtyCode();
        if (domain == null
                || domain.isBlank()
                || specialty == null
                || specialty.isBlank()
                || domain.length() > MAX_SCOPE_CODE_LENGTH
                || specialty.length() > MAX_SCOPE_CODE_LENGTH
                || (parent != null
                        && ((request.domainCode() != null && !domain.equals(request.domainCode()))
                                || (request.specialtyCode() != null
                                        && !specialty.equals(request.specialtyCode())))))
            throw new BizException(AssetErrors.CLASSIFICATION_INPUT_INVALID);
        check(actor, domain, specialty);
        if (parent != null) {
            if (!request.parentId().equals(parent.id()))
                throw new BizException(CommonErrors.ACCESS_DENIED);
            ClassificationAvailability.lock(jdbc, classes, parent.id());
            parent = classes.get(parent.id());
            editor(actor);
            if (parent.level() >= MAX_CLASS_LEVEL)
                throw new BizException(AssetErrors.CLASSIFICATION_INPUT_INVALID);
            if (!domain.equals(parent.domainCode()) || !specialty.equals(parent.specialtyCode()))
                throw new BizException(AssetErrors.CLASSIFICATION_INPUT_INVALID);
            ClassificationAvailability.requireEnabled(jdbc, parent.id(), true);
        }
        domains.requireEnabled(domain);
        var configured = dictionary.requireEnabledForReference("SPECIALTY", specialty);
        if (configured == null || !specialty.equals(configured.code()) || !configured.enabled())
            throw new BizException(AssetErrors.CLASSIFICATION_INPUT_INVALID);
        check(actor, domain, specialty);
        UUID id = ids.newId();
        String code = "CLASS_" + id.toString().replace("-", "");
        String path = (parent == null ? "/" : parent.path()) + id + "/";
        jdbc.update(
                "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code,sort,created_at,created_by) values(?,?,?,?,?,?,?,?,?,?,?)",
                id,
                parent == null ? null : parent.id(),
                path,
                parent == null ? 1 : parent.level() + 1,
                code,
                request.name(),
                domain,
                specialty,
                request.sort(),
                OffsetDateTime.now(clock),
                actor.userId());
        check(actor, domain, specialty);
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "asset.class.create",
                                "asset",
                                "ASSET_CLASS",
                                id,
                                actor.userId(),
                                actor.getUsername(),
                                "创建分类",
                                Map.of(
                                        "code",
                                        code,
                                        "name",
                                        request.name(),
                                        "domain",
                                        domain,
                                        "specialty",
                                        specialty)))
                == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
        check(actor, domain, specialty);
        ClassificationAvailability.requireEnabled(jdbc, id, true);
        var result = classes.get(id);
        check(actor, domain, specialty);
        if (result == null || !id.equals(result.id()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return result;
    }

    private void check(UserPrincipal actor, String domain, String specialty) {
        editor(actor);
        var scope = scopes.scopeOf(actor.userId(), "ASSET_CLASS", true);
        editor(actor);
        if (scope == null
                || !actor.userId().equals(scope.userId())
                || !"ASSET_CLASS".equals(scope.docType()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        var owned = new DocumentScope(Set.of(), specialty, domain, false, true, true);
        if (!scope.grants().stream().anyMatch(g -> g.includesDocument(owned)))
            throw new BizException(CommonErrors.NOT_FOUND);
    }

    private void editor(UserPrincipal actor) {
        if (!actor.userId().equals(actor().userId())
                || !permissions.has(actor.userId(), "asset:class:view")
                || !permissions.has(actor.userId(), "asset:class:edit")
                || !actor.userId().equals(actor().userId()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    private UserPrincipal actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p;
    }
}

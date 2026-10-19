package com.plant.eam.search.app;

import com.hankcs.hanlp.HanLP;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.search.api.*;
import com.plant.eam.search.domain.SearchErrors;
import com.plant.eam.search.spi.SearchSourceProvider;
import java.time.*;
import java.util.*;
import org.jsoup.nodes.Entities;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class SearchService implements SearchIndexApi {
    private static final int QUERY_LIMIT = 200; // hardcode-ok: 搜索输入资源上限
    private static final int CHUNK_SIZE = 200; // hardcode-ok: 内部分页读取骨架，不是业务策略
    private final JdbcTemplate jdbc;
    private final List<SearchSourceProvider> providers;
    private final UserScopeApi scopes;
    private final PermissionApi permissions;
    private final ObjectMapper mapper;
    private final Ids ids;
    private final Clock clock;
    private final AuditApi audit;

    public SearchService(
            JdbcTemplate jdbc,
            List<SearchSourceProvider> providers,
            UserScopeApi scopes,
            PermissionApi permissions,
            ObjectMapper mapper,
            Ids ids,
            Clock clock,
            AuditApi audit) {
        this.jdbc = jdbc;
        this.providers = providers;
        this.scopes = scopes;
        this.permissions = permissions;
        this.mapper = mapper;
        this.ids = ids;
        this.clock = clock;
        this.audit = audit;
    }

    @Transactional
    public void upsert(SearchDocument doc) {
        lock();
        write(doc);
    }

    private void write(SearchDocument doc) {
        if (doc == null
                || doc.docType() == null
                || doc.docId() == null
                || doc.title() == null
                || doc.title().length() > 300 // hardcode-ok: srch_document.title 列长
                || doc.body() == null
                || doc.sourceUpdatedAt() == null
                || !("PUBLIC".equals(doc.visibility()) || "SCOPED".equals(doc.visibility())))
            throw new BizException(SearchErrors.INVALID_DOCUMENT);
        provider(doc.docType());
        OffsetDateTime now = OffsetDateTime.now(clock);
        String snippet = doc.body().substring(0, Math.min(500, doc.body().length()));
        jdbc.update(
                """
            insert into sys.srch_doc(id,created_at,updated_at,doc_type,doc_id,title,tokens,snippet,owner_org_id,specialty_code,domain_code,visibility,source_updated_at,enabled)
            values(?,?,?,?,?,?,to_tsvector('simple',?),?,?,?,?,?,?,true)
            on conflict(doc_type,doc_id) do update set title=excluded.title,tokens=excluded.tokens,snippet=excluded.snippet,owner_org_id=excluded.owner_org_id,specialty_code=excluded.specialty_code,domain_code=excluded.domain_code,visibility=excluded.visibility,source_updated_at=excluded.source_updated_at,enabled=true,updated_at=excluded.updated_at,version=sys.srch_doc.version+1
            where sys.srch_doc.source_updated_at<=excluded.source_updated_at
            """,
                ids.newId(),
                now,
                now,
                doc.docType(),
                doc.docId(),
                doc.title(),
                String.join(" ", terms(doc.title() + "\n" + doc.body())),
                snippet,
                doc.ownerOrgId(),
                doc.specialtyCode(),
                doc.domainCode(),
                doc.visibility(),
                doc.sourceUpdatedAt());
    }

    @Transactional
    public int rebuildNow() {
        UUID actor = actor();
        if (!permissions.has(actor, "sys:search:admin"))
            throw new BizException(SearchErrors.PERMISSION_DENIED);
        lock();
        int count = 0;
        for (var source : providers) {
            provider(source.docType());
            Collection<SearchDocument> snapshot = List.copyOf(source.documents());
            jdbc.update(
                    "update sys.srch_doc set enabled=false,updated_at=?,version=version+1 where doc_type=? and enabled",
                    OffsetDateTime.now(clock),
                    source.docType());
            for (var doc : snapshot) {
                if (!source.docType().equals(doc.docType()))
                    throw new BizException(SearchErrors.INVALID_DOCUMENT);
                write(doc);
                count++;
            }
        }
        audit.log(
                new AuditCommand(
                        "OPERATION",
                        "search.rebuild",
                        "search",
                        null,
                        null,
                        actor,
                        null,
                        "检索索引已重建",
                        Map.of("count", count)));
        return count;
    }

    @Transactional(readOnly = true)
    public SearchPage query(String query, List<String> types, int page, int size) {
        UUID actor = actor();
        if (query == null
                || query.length() > QUERY_LIMIT
                || page < 0
                || size < 1
                || size > 100) // hardcode-ok: 搜索输入及分页资源上限
        throw new BizException(SearchErrors.INVALID_DOCUMENT);
        List<String> words = terms(query);
        if (words.isEmpty()) return new SearchPage(List.of(), 0, page, size);
        String tokenQuery = String.join(" ", words),
                typeFilter = mapper.writeValueAsString(types == null ? List.of() : types);
        Map<String, ScopeFilter> filters = new HashMap<>();
        List<SearchPage.Hit> hits = new ArrayList<>();
        long total = 0, skip = (long) page * size;
        int offset = 0;
        while (true) {
            var candidates =
                    jdbc.query(
                            """
                select doc_type,doc_id,title,snippet,owner_org_id,specialty_code,domain_code,visibility,source_updated_at
                from sys.srch_doc where enabled and tokens @@ plainto_tsquery('simple',?)
                  and (?::jsonb='[]'::jsonb or ?::jsonb @> jsonb_build_array(doc_type))
                order by ts_rank(tokens,plainto_tsquery('simple',?)) desc,source_updated_at desc,doc_type,doc_id
                limit ? offset ?
                """,
                            (rs, row) ->
                                    new Candidate(
                                            rs.getString("doc_type"),
                                            rs.getObject("doc_id", UUID.class),
                                            rs.getString("title"),
                                            rs.getString("snippet"),
                                            rs.getObject("owner_org_id", UUID.class),
                                            rs.getString("specialty_code"),
                                            rs.getString("domain_code"),
                                            rs.getString("visibility"),
                                            rs.getObject(
                                                    "source_updated_at", OffsetDateTime.class)),
                            tokenQuery,
                            typeFilter,
                            typeFilter,
                            tokenQuery,
                            CHUNK_SIZE,
                            offset);
            for (var candidate : candidates) {
                var matches =
                        providers.stream()
                                .filter(p -> candidate.type().equals(p.docType()))
                                .toList();
                if (matches.size() != 1 || matches.getFirst().group() == null) continue;
                if (!candidate.visibility().equals("PUBLIC")) {
                    ScopeFilter filter =
                            filters.computeIfAbsent(
                                    candidate.type(), type -> scopes.scopeOf(actor, type, false));
                    if (!filter.includesDocument(
                            candidate.id(),
                            new DocumentScope(
                                    candidate.org() == null ? Set.of() : Set.of(candidate.org()),
                                    candidate.specialty(),
                                    candidate.domain(),
                                    true,
                                    candidate.specialty() != null,
                                    candidate.domain() != null),
                            false)) continue;
                }
                if (!matches.getFirst().canRead(actor, candidate.id())) continue;
                Optional<String> detailRoute =
                        detailRoute(providers, candidate.type(), candidate.id());
                if (detailRoute.isEmpty()) continue;
                if (total >= skip && hits.size() < size)
                    hits.add(
                            new SearchPage.Hit(
                                    matches.getFirst().group(),
                                    candidate.type(),
                                    candidate.id(),
                                    candidate.title(),
                                    candidate.snippet(),
                                    highlight(candidate.snippet(), words),
                                    detailRoute.get(),
                                    candidate.updated()));
                total++;
            }
            if (candidates.size() < CHUNK_SIZE) break;
            offset += CHUNK_SIZE;
        }
        return new SearchPage(List.copyOf(hits), total, page, size);
    }

    private record Candidate(
            String type,
            UUID id,
            String title,
            String snippet,
            UUID org,
            String specialty,
            String domain,
            String visibility,
            OffsetDateTime updated) {}

    private SearchSourceProvider provider(String type) {
        var matches = providers.stream().filter(p -> type.equals(p.docType())).toList();
        if (matches.size() != 1 || matches.getFirst().group() == null)
            throw new BizException(SearchErrors.SOURCE_UNAVAILABLE);
        return matches.getFirst();
    }

    static Optional<String> detailRoute(
            List<SearchSourceProvider> providers, String docType, UUID docId) {
        List<SearchSourceProvider> matches =
                providers.stream().filter(provider -> docType.equals(provider.docType())).toList();
        if (matches.size() != 1) return Optional.empty();
        Optional<String> providedRoute = matches.getFirst().detailRoute(docId);
        if (providedRoute == null || providedRoute.isEmpty()) return Optional.empty();
        String route = providedRoute.get();
        if (route.isBlank()
                || !route.startsWith("/")
                || route.startsWith("//")
                || route.contains("\\")
                || route.chars().anyMatch(Character::isISOControl)) return Optional.empty();
        return Optional.of(route);
    }

    private List<String> terms(String value) {
        return HanLP.segment(value).stream()
                .map(t -> t.word)
                .filter(w -> w.codePoints().anyMatch(Character::isLetterOrDigit))
                .distinct()
                .toList();
    }

    private String highlight(String value, List<String> words) {
        String text = value == null ? "" : value;
        StringBuilder out = new StringBuilder();
        List<String> sorted =
                words.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList();
        for (int i = 0; i < text.length(); ) {
            String found = null;
            for (String word : sorted)
                if (text.regionMatches(true, i, word, 0, word.length())) {
                    found = word;
                    break;
                }
            if (found != null) {
                out.append("<mark>")
                        .append(Entities.escape(text.substring(i, i + found.length())))
                        .append("</mark>");
                i += found.length();
            } else {
                int end = i + Character.charCount(text.codePointAt(i));
                out.append(Entities.escape(text.substring(i, end)));
                i = end;
            }
        }
        return out.toString();
    }

    private void lock() {
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended('search.index',0))", Object.class);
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

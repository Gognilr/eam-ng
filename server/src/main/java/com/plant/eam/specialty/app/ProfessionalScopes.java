package com.plant.eam.specialty.app;

import com.plant.eam.common.security.*;
import java.time.*;
import java.util.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
@NoDataScope(reason = "只向统一鉴权提供单据归属。检测版本另外核对原始泄漏记录")
class ProfessionalScopes {
    @Bean
    DocScopeApi professionalScope(JdbcTemplate db) {
        return new Scope(db, "PROFESSIONAL");
    }

    @Bean
    DocScopeApi relayScope(JdbcTemplate db) {
        return new Scope(db, "RELAY_SETTING");
    }

    @Bean
    DocScopeApi interlockScope(JdbcTemplate db) {
        return new Scope(db, "INTERLOCK");
    }

    @Bean
    DocScopeApi ldarScope(JdbcTemplate db) {
        return new Scope(db, "LDAR_READING");
    }

    @Bean
    DocScopeApi ndtScope(JdbcTemplate db) {
        return new Scope(db, "NDT_REQUEST");
    }

    private record Scope(JdbcTemplate db, String docType) implements DocScopeApi {
        public Optional<DocumentScope> scopeOf(UUID id) {
            return db
                    .query(
                            "LDAR_READING".equals(docType)
                                    ? """
                select p.owner_org_id,p.specialty_code,p.domain_code from specialty.professional p
                join specialty.professional_entry e on e.doc_id=p.id
                where e.id=? and p.kind='LDAR' and e.snapshot->>'leak'=cast(e.id as text)
                """
                                    : """
                select owner_org_id,specialty_code,domain_code from specialty.professional where id=?
                and (case ? when 'PROFESSIONAL' then true when 'RELAY_SETTING' then kind='RELAY'
                    when 'NDT_REQUEST' then kind in ('WELD','NDT') when 'INTERLOCK' then kind='INTERLOCK' else false end)
                """,
                            (r, n) ->
                                    new DocumentScope(
                                            Set.of(r.getObject(1, UUID.class)),
                                            r.getString(2),
                                            r.getString(3),
                                            true,
                                            true,
                                            true),
                            "LDAR_READING".equals(docType)
                                    ? new Object[] {id}
                                    : new Object[] {id, docType})
                    .stream()
                    .findFirst();
        }
    }
}

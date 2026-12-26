package com.plant.eam.imports.app;

import com.plant.eam.common.imports.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Q-670：任务回读和私有文件直读走同一次序。不能通过再下载原件取得错误行，否则会递归授权。 */
@Component
final class ImportIssueSource {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    ImportIssueSource(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    ImportDef.Review review(ImportDef def, UUID actor, UUID job, String hash, int errors) {
        var original = def.review(actor, job, hash);
        if (!original.readable() || errors == 0 || !(def instanceof ImportIssueReview reviewer))
            return original;
        // 按工作表和物理行精确匹配。核完全部错误行再提供文件，不受在线前 100 处问题限制。
        var sources =
                jdbc.query(
                        """
                with task as (
                    select params,preview,row_intents from sys.imp_job where id=? and created_by=?
                ), inputs as (
                    select p as src,params from task,jsonb_array_elements(preview) p
                    where row_intents->((p->>'sheetIndex') || ':' || (p->>'rowNumber'))->'issueSource' is null
                    union all
                    select i.value->'issueSource',null from task,jsonb_each(row_intents) i
                    where i.value->'issueSource' is not null
                )
                select src::text,params::text from inputs
                where exists(select 1 from sys.imp_error e where e.job_id=?
                    and e.sheet_name=src->>'sheetName' and e.row_no=(src->>'rowNumber')::integer)
                """,
                        (rs, n) -> {
                            var row = mapper.readValue(rs.getString(1), ImportRow.class);
                            var params = rs.getString(2);
                            return params == null
                                    ? row
                                    : reviewer.issueSource(
                                            row,
                                            mapper.readValue(params, new TypeReference<>() {}));
                        },
                        job,
                        actor,
                        job);
        if (sources.size() != errors) return new ImportDef.Review(false, Map.of());
        return reviewer.reviewIssues(actor, sources);
    }
}

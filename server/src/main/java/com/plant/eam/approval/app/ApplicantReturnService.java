package com.plant.eam.approval.app;

import com.plant.eam.approval.api.ApplicantReturnApi;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.iam.api.CurrentUserApi;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** P2 §2.5：只读待办投影，不替代 Q-583 回调所需的事务内完成证明。 */
@Service
@NoDataScope(reason = "审批内部按当前登录申请人、实例及退回目标核对最小事实；不提供单据内容、意见或全量列表")
public class ApplicantReturnService implements ApplicantReturnApi {
    private final JdbcTemplate jdbc;
    private final CurrentUserApi currentUser;

    public ApplicantReturnService(JdbcTemplate jdbc, CurrentUserApi currentUser) {
        this.jdbc = jdbc;
        this.currentUser = currentUser;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, UUID> returnedToMe(
            String docType, String gateCode, Collection<UUID> instanceIds) {
        if (instanceIds.isEmpty()) return Map.of();
        var result = new HashMap<UUID, UUID>();
        jdbc.query(
                """
                select i.id,i.doc_id
                from wf.apv_instance i
                join wf.apv_completion c on c.instance_id=i.id and c.doc_type=i.doc_type
                    and c.doc_id=i.doc_id and c.gate_code=i.gate_code and c.completed_at=i.ended_at
                where i.id=any(cast(? as uuid[])) and i.doc_type=? and i.gate_code=?
                    and i.applicant_user_id=? and i.status='RETURNED' and c.result='RETURNED'
                    and exists (
                        select 1 from wf.apv_action_log a
                        join wf.apv_task t on t.id=a.task_id and t.instance_id=a.instance_id
                        where a.instance_id=i.id and a.action='RETURN' and a.target_node_code is null
                            and a.target_user_ids=array[i.applicant_user_id] and a.occurred_at=i.ended_at
                            and t.status='DONE' and t.action='RETURN' and t.assignee_user_id=a.operator_id
                            and t.done_at=i.ended_at and a.opinion=c.last_opinion and t.opinion=c.last_opinion)
                """,
                rs -> {
                    result.put(rs.getObject("id", UUID.class), rs.getObject("doc_id", UUID.class));
                },
                instanceIds.toArray(UUID[]::new),
                docType,
                gateCode,
                currentUser.current().id());
        return Map.copyOf(result);
    }
}

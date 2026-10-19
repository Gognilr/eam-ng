package com.plant.eam.asset.app;

import com.plant.eam.asset.api.ClassificationApi;
import com.plant.eam.asset.api.ClassificationRef;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 规格：Q-457。维护读取保留停用记录；新引用与启用沿整条祖先链校验。 */
@NoDataScope(reason = "Q-457：asset内部祖先状态校验，调用者已核目标对象范围；不暴露祖先数据")
final class ClassificationAvailability {
    private ClassificationAvailability() {}

    static List<ClassificationRef> lock(JdbcTemplate jdbc, ClassificationApi classes, UUID id) {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new BizException(com.plant.eam.common.CommonErrors.ACCESS_DENIED);
        var chain = new ArrayList<ClassificationRef>();
        var seen = new HashSet<UUID>();
        UUID current = id;
        while (current != null) {
            if (!seen.add(current)) throw invalidTree();
            var row = classes.get(current);
            if (row == null || !current.equals(row.id())) throw invalidTree();
            chain.add(row);
            current = row.parentId();
        }
        Collections.reverse(chain);
        for (var row : chain) {
            var locked =
                    jdbc.query(
                            "select id from asset.equip_class where id=? for update",
                            (rs, n) -> rs.getObject("id", UUID.class),
                            row.id());
            if (locked.isEmpty()) throw invalidTree();
        }
        var result = new ArrayList<ClassificationRef>();
        ClassificationRef parent = null;
        for (var old : chain) {
            var row = classes.get(old.id());
            if (row == null
                    || !old.id().equals(row.id())
                    || !Objects.equals(old.parentId(), row.parentId())
                    || row.level() != result.size() + 1
                    || (parent != null
                            && (!parent.id().equals(row.parentId())
                                    || !Objects.equals(parent.domainCode(), row.domainCode())
                                    || !Objects.equals(
                                            parent.specialtyCode(), row.specialtyCode()))))
                throw invalidTree();
            result.add(row);
            parent = row;
        }
        return List.copyOf(result);
    }

    static boolean enabled(JdbcTemplate jdbc, UUID id, boolean includeTarget) {
        Boolean result =
                jdbc.queryForObject(
                        """
            with recursive chain as (
              select id,parent_id,level,domain_code,specialty_code,enabled,array[id] as visited from asset.equip_class where id=?
              union all
              select p.id,p.parent_id,p.level,p.domain_code,p.specialty_code,p.enabled,c.visited || p.id
              from asset.equip_class p join chain c on p.id=c.parent_id where not p.id=any(c.visited)
            )
            select count(*)=(select level from chain where id=?)
              and count(*) filter(where parent_id is null and level=1)=1
              and count(distinct domain_code)=1 and count(distinct specialty_code)=1
              and count(distinct level)=count(*)
              and coalesce(bool_and(enabled) filter(where ? or id<>?),true)
            from chain
            """,
                        Boolean.class,
                        id,
                        id,
                        includeTarget,
                        id);
        return Boolean.TRUE.equals(result);
    }

    static void requireEnabled(JdbcTemplate jdbc, UUID id, boolean includeTarget) {
        if (!enabled(jdbc, id, includeTarget))
            throw new BizException(AssetErrors.CLASSIFICATION_ACTION_INVALID);
    }

    private static BizException invalidTree() {
        return new BizException(AssetErrors.CLASSIFICATION_TREE_INVALID);
    }
}

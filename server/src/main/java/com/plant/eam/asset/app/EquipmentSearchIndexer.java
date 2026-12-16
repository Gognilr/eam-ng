package com.plant.eam.asset.app;

import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.search.api.SearchIndexApi;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 模块内部同步通知，不是对外领域事件。索引写入与设备命令使用同一事务，任一失败共同回滚。 */
@Component
@NoDataScope(reason = "仅从本模块已授权写命令按主键读取设备索引投影，不向发起人返回数据")
class EquipmentSearchIndexer {
    record Changed(UUID id) {}

    private final JdbcTemplate jdbc;
    private final SearchIndexApi index;

    EquipmentSearchIndexer(JdbcTemplate jdbc, SearchIndexApi index) {
        this.jdbc = jdbc;
        this.index = index;
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void refresh(Changed event) {
        index.upsert(
                jdbc.queryForObject(
                        """
                select id,equip_code,name,location_id,tag_no,owner_org_id,specialty_code,domain_code,
                       coalesce(updated_at,created_at) as changed_at
                from asset.equipment where id=?
                """,
                        EquipmentSearchSource::document,
                        event.id()));
    }
}

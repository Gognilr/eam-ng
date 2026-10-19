package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.asset.app.LocationOrganizationAdapter;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
class AC_ASSET_002_LocationPersistenceTest extends PostgresTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired LocationOrganizationAdapter locations;

    private UUID insert(String code, String tag, String status) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "insert into asset.location(id,path,depth,node_type,code,tag_no,name,status) values (?, ?, 1, 'TAG', ?, ?, '测试位置', ?)",
                id,
                "/" + id + "/",
                code,
                tag,
                status);
        return id;
    }

    @Test
    @DisplayName("AC-ASSET-002 启用位号数据库唯一，停用记录保留且同步序号递增")
    void activeTagsAreUniqueAndDisabledRecordsRemain() {
        UUID first = insert("LOC-A", "P-2101A", "ACTIVE");
        long before =
                jdbc.queryForObject(
                        "select sync_seq from asset.location where id = ?", Long.class, first);
        jdbc.update(
                "update asset.location set status='DISABLED', version=version+1 where id=?", first);
        long after =
                jdbc.queryForObject(
                        "select sync_seq from asset.location where id = ?", Long.class, first);
        assertThat(after).isGreaterThan(before);
        insert("LOC-B", "P-2101A", "ACTIVE");
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from asset.location where tag_no = ?",
                                Long.class,
                                "P-2101A"))
                .isEqualTo(2L);
        assertThatThrownBy(() -> insert("LOC-C", "P-2101A", "ACTIVE"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("AC-ASSET-002 小写位号由数据库约束拒绝")
    void lowercaseTagIsRejectedByDatabase() {
        assertThatThrownBy(() -> insert("LOC-A", "p-2101a", "ACTIVE"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void orgOwnedSpiOnlyAcceptsActiveLocationsAndPreservesExactCodes() {
        UUID active = insert("LOC-A", "P-2101A", "ACTIVE");
        UUID disabled = insert("LOC-B", "P-2101B", "DISABLED");
        assertThat(locations.allLocationsExist(List.of(active))).isTrue();
        assertThat(locations.allLocationsExist(List.of(active, disabled))).isFalse();
        assertThat(locations.allLocationsExist(List.of(UUID.randomUUID()))).isFalse();
        assertThat(locations.allLocationsExist(List.of())).isFalse();
        assertThat(locations.resolveActiveLocationCodes(List.of("LOC-A", "LOC-B")))
                .containsExactly(active);
        assertThat(locations.resolveActiveLocationCodes(List.of("loc-a"))).isEmpty();
        assertThat(locations.usedAsLocationOwner(UUID.randomUUID())).isFalse();
    }
}

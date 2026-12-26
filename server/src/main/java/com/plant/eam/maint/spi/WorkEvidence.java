package com.plant.eam.maint.spi;

import java.math.BigDecimal;
import java.util.*;

/** Q-645 由原责任模块按实际场景核验资格、许可、当日作业、H点、照片、反馈归属与验收签名。 无可核依据必须返回 empty，不能由请求自行提供通过标志。 */
public interface WorkEvidence {
    record Check(
            UUID order,
            UUID equipment,
            UUID actor,
            int version,
            String action,
            UUID acceptanceRule,
            tools.jackson.databind.JsonNode command) {}

    record Material(
            UUID change, UUID line, UUID store, UUID item, BigDecimal quantity, UUID original) {}

    record Reference(UUID id, java.time.Instant validFrom, java.time.Instant validUntil) {}

    record Proof(
            UUID id,
            UUID photo,
            UUID signature,
            BigDecimal actualCost,
            Long downtimeMinutes,
            List<Material> materials,
            List<Integer> ratings,
            Map<String, Reference> sources) {
        public Proof(
                UUID id,
                UUID photo,
                UUID signature,
                BigDecimal actualCost,
                Long downtimeMinutes,
                List<Material> materials,
                List<Integer> ratings) {
            this(id, photo, signature, actualCost, downtimeMinutes, materials, ratings, Map.of());
        }

        public Proof {
            sources = sources == null ? Map.of() : Map.copyOf(sources);
            ratings = ratings == null ? null : List.copyOf(ratings);
            materials = materials == null ? null : List.copyOf(materials);
        }
    }

    Optional<Proof> verified(Check request);
}

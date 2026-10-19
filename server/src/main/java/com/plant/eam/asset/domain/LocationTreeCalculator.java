package com.plant.eam.asset.domain;

import com.plant.eam.common.api.BizException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Q-429：在可信完整快照上计算；事务、授权、组织有效性及历史由应用层承担。 */
public final class LocationTreeCalculator {
    private static final int MAX_PATH_LENGTH = 1000;

    private LocationTreeCalculator() {}

    public record Node(UUID id, UUID parentId, LocationNodeType type, UUID ownerOrgId) {}

    public record Computed(
            UUID id, UUID effectiveOwnerOrgId, UUID unitId, String path, int depth) {}

    public static Map<UUID, Computed> calculate(List<Node> snapshot) {
        if (snapshot == null) {
            throw new BizException(AssetErrors.LOCATION_TREE_INVALID);
        }
        Map<UUID, Node> nodes = new LinkedHashMap<>();
        for (Node node : snapshot) {
            if (node == null
                    || node.id() == null
                    || node.type() == null
                    || nodes.putIfAbsent(node.id(), node) != null) {
                throw new BizException(AssetErrors.LOCATION_TREE_INVALID);
            }
        }
        Map<UUID, List<Node>> children = new HashMap<>();
        var queue = new ArrayDeque<Node>();
        for (Node node : nodes.values()) {
            if (node.parentId() == null) {
                queue.add(node);
            } else {
                if (!nodes.containsKey(node.parentId())) {
                    throw new BizException(AssetErrors.LOCATION_TREE_INVALID);
                }
                children.computeIfAbsent(node.parentId(), ignored -> new ArrayList<>()).add(node);
            }
        }
        Map<UUID, Computed> result = new LinkedHashMap<>();
        while (!queue.isEmpty()) {
            Node node = queue.remove();
            Computed parent = result.get(node.parentId());
            String path = (parent == null ? "/" : parent.path()) + node.id() + "/";
            if (path.length() > MAX_PATH_LENGTH) {
                throw new BizException(AssetErrors.LOCATION_PATH_TOO_LONG);
            }
            UUID owner =
                    node.ownerOrgId() != null
                            ? node.ownerOrgId()
                            : parent == null ? null : parent.effectiveOwnerOrgId();
            UUID unit =
                    node.type() == LocationNodeType.UNIT
                            ? node.id()
                            : parent == null ? null : parent.unitId();
            result.put(
                    node.id(),
                    new Computed(
                            node.id(), owner, unit, path, parent == null ? 1 : parent.depth() + 1));
            queue.addAll(children.getOrDefault(node.id(), List.of()));
        }
        if (result.size() != nodes.size()) {
            throw new BizException(AssetErrors.LOCATION_TREE_INVALID);
        }
        return Map.copyOf(result);
    }
}

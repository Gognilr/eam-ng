package com.plant.eam.asset.domain;

import com.plant.eam.common.api.BizException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 规格：主数据标准第5节、B01分类表；Q-438。只计算可信快照，不代替域授权。 */
public final class ClassificationTreeCalculator {
    // hardcode-ok: 主数据标准第5节固定专业、大类、子类三层骨架，不是业务可调阈值。
    private static final int MAX_CLASS_LEVEL = 3;

    private ClassificationTreeCalculator() {}

    public record Node(
            UUID id, UUID parentId, int level, String domainCode, String specialtyCode) {}

    public record Computed(
            UUID id, int level, String domainCode, String specialtyCode, String path) {}

    public static Map<UUID, Computed> calculate(List<Node> snapshot) {
        if (snapshot == null) {
            throw new BizException(AssetErrors.CLASSIFICATION_TREE_INVALID);
        }
        Map<UUID, Node> nodes = new LinkedHashMap<>();
        for (Node node : snapshot) {
            if (node == null || node.id() == null || nodes.putIfAbsent(node.id(), node) != null) {
                throw new BizException(AssetErrors.CLASSIFICATION_TREE_INVALID);
            }
        }
        Map<UUID, List<Node>> children = new HashMap<>();
        var queue = new ArrayDeque<Node>();
        for (Node node : nodes.values()) {
            if (node.parentId() == null) {
                queue.add(node);
            } else {
                if (!nodes.containsKey(node.parentId())) {
                    throw new BizException(AssetErrors.CLASSIFICATION_TREE_INVALID);
                }
                children.computeIfAbsent(node.parentId(), ignored -> new ArrayList<>()).add(node);
            }
        }
        Map<UUID, Computed> result = new LinkedHashMap<>();
        while (!queue.isEmpty()) {
            Node node = queue.remove();
            Computed parent = result.get(node.parentId());
            int expectedLevel = parent == null ? 1 : parent.level() + 1;
            if (node.level() != expectedLevel
                    || node.level() > MAX_CLASS_LEVEL
                    || node.domainCode() == null
                    || node.domainCode().isBlank()
                    || (parent == null
                            && (node.specialtyCode() == null || node.specialtyCode().isBlank()))
                    || (parent != null
                            && (!node.domainCode().equals(parent.domainCode())
                                    || (node.specialtyCode() != null
                                            && !node.specialtyCode()
                                                    .equals(parent.specialtyCode()))))) {
                throw new BizException(AssetErrors.CLASSIFICATION_INPUT_INVALID);
            }
            result.put(
                    node.id(),
                    new Computed(
                            node.id(),
                            expectedLevel,
                            node.domainCode(),
                            parent == null ? node.specialtyCode() : parent.specialtyCode(),
                            (parent == null ? "/" : parent.path()) + node.id() + "/"));
            queue.addAll(children.getOrDefault(node.id(), List.of()));
        }
        if (result.size() != nodes.size()) {
            throw new BizException(AssetErrors.CLASSIFICATION_TREE_INVALID);
        }
        return Map.copyOf(result);
    }
}

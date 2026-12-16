package com.plant.eam.common.imports;

import java.util.List;
import java.util.Set;

/** 预检动作及内部绑定摘要只用于确认时比对；错误行、旧定义可无绑定。 */
public record RowResult(List<ImportFieldError> errors, String action, String binding) {
    public RowResult {
        errors = List.copyOf(errors);
        if ((action == null) != (binding == null)
                || (action != null
                        && (!Set.of("CREATED", "UPDATED", "REPLAYED").contains(action)
                                || binding.isBlank())))
            throw new IllegalArgumentException("导入动作与绑定缺失或无效");
    }

    public RowResult(List<ImportFieldError> errors) {
        this(errors, null, null);
    }

    public boolean valid() {
        return errors.isEmpty();
    }
}

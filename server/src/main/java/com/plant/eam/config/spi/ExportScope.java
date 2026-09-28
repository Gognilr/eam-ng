package com.plant.eam.config.spi;

import java.util.Set;

/** 空编码集表示导出该部分的全部配置。 */
public record ExportScope(Set<String> codes) {
    public ExportScope {
        codes = codes == null ? Set.of() : Set.copyOf(codes);
    }

    public boolean includes(String code) {
        return codes.isEmpty() || codes.contains(code);
    }
}

package com.plant.eam.config.spi;

import java.util.List;

/** 配置部分的导出、差异和无删除导入扩展点。 */
public interface ConfigContributor {
    String section();

    List<ConfigItem> export(ExportScope scope);

    ConfigDiffResult diff(List<ConfigItem> incoming);

    void apply(List<ConfigItem> items, ConfigApplyMode mode);
}

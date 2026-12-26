package com.plant.eam.common.imports;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Q-670：仅供任务和私有文件复核错误行。原表定位信息与本次可见的说明分开。 */
public interface ImportIssueReview {
    ImportRow issueSource(ImportRow row, Map<String, Object> params);

    ImportDef.Review reviewIssues(UUID actor, List<ImportRow> sources);
}

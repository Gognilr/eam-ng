package com.plant.eam.asset.domain;

import com.plant.eam.common.api.BizException;
import java.util.regex.Pattern;

/** 规格：主数据标准第3.1节、B01第3.1节；不修正用户输入。 */
public final class LocationTagPolicy {
    private static final Pattern TAG = Pattern.compile("[A-Z0-9-]{1,50}");
    // B01第9节supplement_basis的数据库列长度，不是业务策略阈值。
    private static final int MAX_SUPPLEMENT_BASIS_LENGTH = 300;

    private LocationTagPolicy() {}

    public static void validate(LocationNodeType type, String tagNo, String source, String basis) {
        if (type == null
                || ((type == LocationNodeType.TAG || type == LocationNodeType.SUB_TAG)
                        && tagNo == null)
                || (tagNo != null && !TAG.matcher(tagNo).matches())) {
            throw new BizException(AssetErrors.LOCATION_TAG_INVALID);
        }
        if (!("DESIGN".equals(source) || "SUPPLEMENT".equals(source))
                || ("SUPPLEMENT".equals(source)
                        && (basis == null
                                || basis.isBlank()
                                || basis.length() > MAX_SUPPLEMENT_BASIS_LENGTH))) {
            throw new BizException(AssetErrors.LOCATION_TAG_SOURCE_INVALID);
        }
    }
}

package com.plant.eam.org.spi;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Q-668：当前办理人的位置读范围。内部业务事实仍由 OrgQualificationLocationGuard 校验。 */
public interface OrgQualificationLocationAccess {

    /** 启用、可读且全部匹配才按原顺序返回。 */
    List<UUID> resolveReadableActiveCodes(List<String> codes);

    /** 历史授权中的停用位置仍按当前读范围判断。 */
    Set<UUID> readableLocations(Collection<UUID> ids);

    /** 写事务内锁定并复核完整范围，新增关联还须启用。 */
    boolean lockReadableLocations(List<UUID> ids, boolean requireActive);
}

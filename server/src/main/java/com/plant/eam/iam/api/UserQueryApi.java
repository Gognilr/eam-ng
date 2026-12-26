package com.plant.eam.iam.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserQueryApi {
    /** 在调用者事务内锁定用户，串行化同一用户的委托变更。 */
    boolean lockAccount(UUID userId);

    java.util.Set<UUID> activeAccountIds(java.util.Set<UUID> candidates);

    List<UserOptionRef> activeUserOptions();

    List<UserRef> activeUsers();

    Optional<UserRef> user(UUID userId);

    Optional<UserRef> userOfPerson(UUID personId);

    /** 仅供本地通知适配器解析启用账号的钉钉映射；不得写入日志。 */
    Optional<String> activeDingtalkUserId(UUID userId);
}

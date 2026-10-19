package com.plant.eam.iam.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserQueryApi {
    List<UserOptionRef> activeUserOptions();

    List<UserRef> activeUsers();

    Optional<UserRef> user(UUID userId);

    Optional<UserRef> userOfPerson(UUID personId);

    /** 仅供本地通知适配器解析启用账号的钉钉映射；不得写入日志。 */
    Optional<String> activeDingtalkUserId(UUID userId);
}

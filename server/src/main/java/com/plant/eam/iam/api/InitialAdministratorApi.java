package com.plant.eam.iam.api;

import java.util.UUID;

/** Q-273：离线入口；不发布 HTTP 路由，口令禁止持久化到参数、日志或仓库。 */
public interface InitialAdministratorApi {
    UUID initialize(String username, char[] initialPassword);
}

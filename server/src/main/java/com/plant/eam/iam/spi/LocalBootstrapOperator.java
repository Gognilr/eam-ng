package com.plant.eam.iam.spi;

/** Q-273：仅离线引导进程提供，必须从真实本机管理员令牌取得 SID，禁止从请求读取。 */
public interface LocalBootstrapOperator {
    String requireAdministratorSid();
}

package com.plant.eam.iam.api;

import java.util.UUID;

/** 启用账号的最小选择器信息，仅供模块 API 内部查询使用。 */
public record UserOptionRef(UUID id, String username, String displayName) {}

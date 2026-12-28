package com.plant.eam.contractor.api;

import java.util.UUID;

/** 入厂和门禁接入方按原对象重新校验，不能用该事件签发准入证或恢复权限。 */
public record QualificationRestricted(UUID companyId, UUID personId, String reason) {}

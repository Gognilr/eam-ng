package com.plant.eam.iam.app;

/** 登录请求中可持久化到登录日志的网络元数据。 */
public record LoginRequestDetails(String remoteAddress, String userAgent) {}

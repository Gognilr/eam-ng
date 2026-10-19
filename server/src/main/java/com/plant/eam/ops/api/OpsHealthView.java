package com.plant.eam.ops.api;

import com.plant.eam.feature.api.FeatureOperationsApi;
import com.plant.eam.file.api.FileStorageStatsView;
import com.plant.eam.integration.api.IntegrationOperationsApi;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

public record OpsHealthView(
        String status,
        OffsetDateTime observedAt,
        @io.swagger.v3.oas.annotations.media.Schema(
                        description =
                                "安全数值指标；certificate.<固定来源>.available/warning/notification.recorded为0或1，observed/not-after.epoch.seconds为Unix秒，remaining.days允许负值。公有证书采样不代表TLS验证，通知记录不代表实际送达。time.status为0不可用/1未触发/2偏差告警/3不确定/4过期，time.available/warning/notification.recorded为0或1；threshold/offset/round-trip/error-estimate.seconds为秒，observed.epoch.seconds为Unix秒，仅当前应用主机估计，不代表系统同步或安全时间锚。nas.status为0不可用/1未触发/2容量告警/3过期，available/warning/notification.recorded为0或1；threshold.percent来自保护任务配置，observed.epoch.seconds为采样Unix秒可缺失；capacity/free/used.mib与used.percent仅新鲜可用时显示，MiB为近似当前调用者配额视图，非物理卷汇总。不接受远程复制状态，通知记录非送达。host.backup.*及host.dmz.*只可信mTLS严格解析；source.available为本次样本存在（含过期分类，非健康），warning/notification.recorded为0或1，checked/published.epoch.seconds为Unix秒。time.status/available/warning与time.*秒指标沿本机协议码，disk.status为0不可用/1未触发/2容量告警/3过期，disk.available/warning为0或1、threshold.percent与maximum-used.percent为比例；仅新鲜可用分类附测量值，缺来源不补阈值或时刻。平台通知记录非主机提醒或实际送达，监测非系统同步验收。")
                Map<String, Double> metrics,
        FileStorageStatsView storage,
        List<IntegrationOperationsApi.State> integrations,
        List<FeatureOperationsApi.State> modules,
        @io.swagger.v3.oas.annotations.media.Schema(
                        deprecated = true,
                        description = "历史兼容字段，不作为终端页面开关；终端列表使用IAM既有管理接口并校验ops:device:manage")
                boolean terminalsAvailable) {}

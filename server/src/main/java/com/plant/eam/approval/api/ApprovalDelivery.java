package com.plant.eam.approval.api;

/** 只筛选首次发布。Modulith 按原登记重投时以 EventPublication 为来源，仍须由原方法核验并结束该登记。 */
public final class ApprovalDelivery {
    private ApprovalDelivery() {}

    public static final String REPLAY_OR =
            "#root.event.source instanceof T(org.springframework.modulith.events.EventPublication) or ";
}

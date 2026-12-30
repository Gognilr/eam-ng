package com.plant.eam.contractor.domain;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 厂内授权提供方验证原单与通道，播放只返回同源代理短链。 */
public interface VideoPort {
    String playback(String channel, OffsetDateTime at);

    UUID capture(String channel, String type, UUID document);
}

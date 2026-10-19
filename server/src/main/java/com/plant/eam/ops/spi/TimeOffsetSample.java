package com.plant.eam.ops.spi;

import java.time.OffsetDateTime;

/** AVAILABLE只表示单次估计；UNAVAILABLE数值为空，无来源IP、身份、报文或异常正文。 */
public record TimeOffsetSample(
        String state,
        Double offsetSeconds,
        Double roundTripSeconds,
        Double errorEstimateSeconds,
        OffsetDateTime observedAt) {}

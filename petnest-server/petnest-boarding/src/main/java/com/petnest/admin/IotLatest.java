package com.petnest.admin;

import java.math.BigDecimal;
import java.time.Instant;

/** 设备某指标的最新值快照；sampleAt 是设备采样时刻，receivedAt 是服务端接收时刻。 */
record IotLatest(BigDecimal value, String unit, Instant sampleAt, Instant receivedAt, String source, String eventId) {}

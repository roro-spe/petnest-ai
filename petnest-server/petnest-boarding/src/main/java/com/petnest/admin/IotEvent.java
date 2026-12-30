package com.petnest.admin;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 统一遥测事件。模拟上报与正式 AMQP 消息都转换成该结构后再进入同一套校验、去重和缓存逻辑。
 * externalId 是设备的外部标识（预置模拟设备为 room-a / room-b；华为云为 IoTDA device_id），不是内部主键。
 */
record IotEvent(String source, String externalId, String eventId, String metric, BigDecimal value, String unit, Instant sampleAt) {}

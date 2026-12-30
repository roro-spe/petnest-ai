package com.petnest.admin;

/** 本地演示用最新值缓存；正式环境的 Redis 实例同样承载该接口。 */
interface IotLatestStore {
    /** 仅当新样本的 sampleAt/receivedAt 不早于当前缓存值时覆盖；旧消息回补历史但不覆盖最新值。 */
    void update(long deviceId, String metric, IotLatest latest);
    IotLatest get(long deviceId, String metric);
}

-- A1：订单入住时刻的房间快照，保护历史环境数据归属。
--
-- 背景：房位事后可以被改挂到另一个房间；若环境查询始终按房位当前所在房间过滤，
-- 旧订单会读到改挂后房间的设备读数（任务书 §3.1）。pn_order.check_in_room_id
-- 记录办理入住那一刻房位所属的房间，与 check_in_at、订单状态在同一事务落库；
-- 之后离店、清洁、房位编辑都不得回写该快照。
--
-- 字段语义：
--   NULL       尚未入住的订单（RESERVED/CANCELLED 等），或缺少可信快照的旧单。
--   BIGINT     入住时刻房位所属房间，类型与 pn_room.id 一致。
-- 兼容路径：空库执行只建结构；V10 升级库执行时仅回填可验证的在住单，
-- 已离店旧单保留 NULL，由人工核对清单处理，禁止把当前房间套到全部历史订单上。

ALTER TABLE pn_order ADD check_in_room_id BIGINT NULL;

-- 快照房间不随房位改挂而变化；房间行只做停用（active=false），不做物理删除，
-- 因此引用 pn_room(id) 的外键可以长期保持有效。
ALTER TABLE pn_order ADD CONSTRAINT fk_pn_order_check_in_room
    FOREIGN KEY (check_in_room_id) REFERENCES pn_room(id);

-- 环境查询按“快照房间 + 入住时间”过滤同房其他在住订单，覆盖该共享过滤场景。
CREATE INDEX idx_pn_order_check_in_room ON pn_order(check_in_room_id, check_in_at);

-- 回填（仅保守回填）：
-- 条件：订单当前仍为 CHECKED_IN，且其房位处于 OCCUPIED、房位当前订单就是本单。
-- 这是“历史规则禁止在住调房”前提下唯一可由库内证据自洽验证的在住单。
-- 已离店（CHECKED_OUT）订单缺少入住时刻的房间证据，不回填，留待人工核对；
-- 预订未入住订单保持 NULL。
UPDATE pn_order
SET check_in_room_id = (
    SELECT s.room_id FROM pn_slot s WHERE s.id = pn_order.slot_id
)
WHERE pn_order.status = 'CHECKED_IN'
  AND pn_order.check_in_room_id IS NULL
  AND EXISTS (
      SELECT 1 FROM pn_slot s
      WHERE s.id = pn_order.slot_id
        AND s.live_state = 'OCCUPIED'
        AND s.current_order_id = pn_order.id
  );

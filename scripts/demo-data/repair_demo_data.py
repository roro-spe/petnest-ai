#!/usr/bin/env python3
"""生成幂等修复 SQL：回填未计价订单、补齐付款记录与缺失的演示健康档案。

适用于已初始化的演示库（重复执行无副作用，也不依赖账号/宠物自增主键）：
- 为缺少逐夜价格快照的订单按价格规则/房型基础价回填 pn_order_price_night 并汇总 total_cents；
- 为已离店且未收款的历史订单补一条 MOCK 模拟收款流水，为所有订单补齐 pn_order_payment；
- 按 demo_fixtures.py（主人用户名 + 宠物名）补齐缺失的健康信息、疫苗/驱虫记录及空字段。

用法：python repair_demo_data.py --out repair-demo-data.sql
"""
import argparse
import tempfile
from pathlib import Path

from demo_fixtures import DEMO_PETS, HEALTH_PROFILES, HEALTH_RECORDS


def q(value):
    if value is None:
        return "NULL"
    return "'" + str(value).replace("'", "''") + "'"


def pet_scope(key, prefix=""):
    username, name = DEMO_PETS[key]
    p = prefix
    return f"a.username={q(username)} AND {p}p.name={q(name)}"


def build_sql():
    sql = ["SET NAMES utf8mb4;", "START TRANSACTION;"]
    sql.append("SET @staff_admin = (SELECT id FROM pn_account WHERE username='admin' LIMIT 1);")

    # 1) 未计价订单：按 PricingService 相同口径（规则优先：priority desc, id desc；否则房型基础价）补齐逐夜快照。
    sql.append("-- 1) 补齐缺失的逐夜价格快照（已存在快照的订单不处理）")
    sql.append(
        """INSERT INTO pn_order_price_night(order_id, night, room_type_id, base_price_cents, price_rule_id, rule_note, price_cents)
SELECT o.id,
       DATE_ADD(o.arrival, INTERVAL d.n DAY),
       t.id,
       t.base_price_cents,
       pr.id,
       pr.note,
       COALESCE(pr.price_cents, t.base_price_cents)
FROM pn_order o
JOIN pn_slot s ON s.id = o.slot_id
JOIN pn_room r ON r.id = s.room_id
JOIN pn_room_type t ON t.id = r.room_type_id
JOIN (
    SELECT ones.d + tens.d * 10 + hundreds.d * 100 AS n
    FROM (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) ones
    CROSS JOIN (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) tens
    CROSS JOIN (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) hundreds
) d ON d.n < DATEDIFF(o.departure, o.arrival)
LEFT JOIN pn_price_rule pr
       ON pr.room_type_id = t.id
      AND pr.start_date <= DATE_ADD(o.arrival, INTERVAL d.n DAY)
      AND pr.end_date >= DATE_ADD(o.arrival, INTERVAL d.n DAY)
      AND pr.id = (
          SELECT pr2.id
          FROM pn_price_rule pr2
          WHERE pr2.room_type_id = t.id
            AND pr2.start_date <= DATE_ADD(o.arrival, INTERVAL d.n DAY)
            AND pr2.end_date >= DATE_ADD(o.arrival, INTERVAL d.n DAY)
          ORDER BY pr2.priority DESC, pr2.id DESC
          LIMIT 1
      )
WHERE NOT EXISTS (SELECT 1 FROM pn_order_price_night existing WHERE existing.order_id = o.id)
  AND COALESCE(pr.price_cents, t.base_price_cents) > 0;"""
    )

    # 2) 汇总订单总额（逐夜寄养费 + 已快照服务费项目），仅修正仍为 0 的订单。
    sql.append("-- 2) 回填订单总额（逐夜房价快照 + 服务费快照）")
    sql.append(
        """UPDATE pn_order o
JOIN (
    SELECT n.order_id, SUM(n.price_cents) AS room_fee
    FROM pn_order_price_night n
    GROUP BY n.order_id
) nights ON nights.order_id = o.id
LEFT JOIN (
    SELECT f.order_id, SUM(f.price_cents) AS fee
    FROM pn_order_fee_item f
    GROUP BY f.order_id
) fees ON fees.order_id = o.id
SET o.total_cents = nights.room_fee + COALESCE(fees.fee, 0)
WHERE o.total_cents = 0;"""
    )

    # 3) 历史已离店且尚无成功收款流水的订单，补一条模拟收款流水（provider=MOCK，明确标记为演示数据回填）。
    sql.append("-- 3) 历史已离店订单补模拟收款流水（MOCK）")
    sql.append(
        """INSERT INTO pn_payment_transaction(order_id, txn_type, amount_cents, status, provider, actor_id, request_key, request_hash, reason, created_at)
SELECT o.id, 'PAYMENT', o.total_cents, 'SUCCEEDED', 'MOCK', a.id,
       CONCAT('demo-backfill-pay-', o.id),
       SHA2(CONCAT('demo-backfill-pay:', o.id, ':', o.total_cents), 256),
       '演示数据回填：历史已完成订单模拟收款',
       COALESCE(o.check_out_at, o.created_at)
FROM pn_order o
JOIN pn_account a ON a.username = 'admin' AND a.account_type = 'STAFF' AND a.enabled = TRUE
WHERE o.status = 'CHECKED_OUT'
  AND o.total_cents > 0
  AND NOT EXISTS (
      SELECT 1 FROM pn_payment_transaction t
      WHERE t.order_id = o.id AND t.txn_type = 'PAYMENT' AND t.status = 'SUCCEEDED'
  )
  AND NOT EXISTS (
      SELECT 1 FROM pn_payment_transaction t2
      WHERE t2.actor_id = a.id AND t2.txn_type = 'PAYMENT' AND t2.request_key = CONCAT('demo-backfill-pay-', o.id)
  );"""
    )

    # 4) 为缺少收款记录的订单补齐 pn_order_payment（状态与 BillingService.paymentSummary 保持一致）。
    sql.append("-- 4) 为缺少收款记录的订单补齐 pn_order_payment")
    sql.append(
        """INSERT INTO pn_order_payment(order_id, status, paid_cents, refunded_cents, version, updated_at)
SELECT o.id,
       CASE
         WHEN COALESCE(tx.refunded, 0) > 0 AND tx.refunded >= tx.paid THEN 'REFUNDED'
         WHEN COALESCE(tx.refunded, 0) > 0 THEN 'PARTIAL_REFUND'
         WHEN o.total_cents > 0 AND COALESCE(tx.paid, 0) >= o.total_cents THEN 'PAID'
         WHEN COALESCE(tx.paid, 0) > 0 THEN 'PARTIALLY_PAID'
         ELSE 'UNPAID'
       END,
       COALESCE(tx.paid, 0), COALESCE(tx.refunded, 0), 0, CURRENT_TIMESTAMP
FROM pn_order o
LEFT JOIN (
    SELECT order_id,
           SUM(CASE WHEN txn_type = 'PAYMENT' AND status = 'SUCCEEDED' THEN amount_cents ELSE 0 END) AS paid,
           SUM(CASE WHEN txn_type = 'REFUND' AND status = 'SUCCEEDED' THEN amount_cents ELSE 0 END) AS refunded
    FROM pn_payment_transaction
    GROUP BY order_id
) tx ON tx.order_id = o.id
WHERE NOT EXISTS (SELECT 1 FROM pn_order_payment p WHERE p.order_id = o.id);"""
    )

    # 5) 健康档案：缺失的健康信息、缺失的疫苗/驱虫记录、空字段（按主人用户名 + 宠物名定位）。
    from_pet = "FROM pn_pet p JOIN pn_owner o ON o.id=p.owner_id JOIN pn_account a ON a.id=o.account_id"
    for key, (medical, allergy, med, behavior, contact, phone) in HEALTH_PROFILES.items():
        sql.append(
            f"""INSERT INTO pn_pet_health(pet_id,medical_history,allergy_history,medication_notes,behavior_restrictions,emergency_contact_name,emergency_contact_phone,updated_by,updated_at,version)
SELECT p.id,{q(medical)},{q(allergy)},{q(med)},{q(behavior)},{q(contact)},{q(phone)},@staff_admin,CURRENT_TIMESTAMP,1
{from_pet}
WHERE {pet_scope(key)}
  AND NOT EXISTS (SELECT 1 FROM pn_pet_health h WHERE h.pet_id=p.id);"""
        )

    for key, items in HEALTH_RECORDS.items():
        for record_type, name, performed, valid, note in items:
            sql.append(
                f"""INSERT INTO pn_pet_health_record(pet_id,record_type,name,performed_on,valid_until,note,created_by,created_at)
SELECT p.id,{q(record_type)},{q(name)},{q(performed)},{q(valid)},{q(note)},@staff_admin,CURRENT_TIMESTAMP
{from_pet}
WHERE {pet_scope(key)}
  AND NOT EXISTS (SELECT 1 FROM pn_pet_health_record r WHERE r.pet_id=p.id AND r.record_type={q(record_type)});"""
            )

    # 仅填补空字段，不覆盖已有内容。
    for key, (medical, allergy, med, behavior, contact, phone) in HEALTH_PROFILES.items():
        blanks = " OR ".join(
            f"h.{col} IS NULL OR TRIM(h.{col})=''"
            for col in ("medical_history", "allergy_history", "medication_notes", "behavior_restrictions",
                        "emergency_contact_name", "emergency_contact_phone")
        )
        sql.append(
            f"""UPDATE pn_pet_health h
JOIN pn_pet p ON p.id=h.pet_id
JOIN pn_owner o ON o.id=p.owner_id
JOIN pn_account a ON a.id=o.account_id
SET h.medical_history=IF(h.medical_history IS NULL OR TRIM(h.medical_history)='',{q(medical)},h.medical_history),
    h.allergy_history=IF(h.allergy_history IS NULL OR TRIM(h.allergy_history)='',{q(allergy)},h.allergy_history),
    h.medication_notes=IF(h.medication_notes IS NULL OR TRIM(h.medication_notes)='',{q(med)},h.medication_notes),
    h.behavior_restrictions=IF(h.behavior_restrictions IS NULL OR TRIM(h.behavior_restrictions)='',{q(behavior)},h.behavior_restrictions),
    h.emergency_contact_name=IF(h.emergency_contact_name IS NULL OR TRIM(h.emergency_contact_name)='',{q(contact)},h.emergency_contact_name),
    h.emergency_contact_phone=IF(h.emergency_contact_phone IS NULL OR TRIM(h.emergency_contact_phone)='',{q(phone)},h.emergency_contact_phone),
    h.version=h.version+1, h.updated_at=CURRENT_TIMESTAMP
WHERE {pet_scope(key)} AND ({blanks});"""
        )

    # 6) 清理验证阶段写入的测试命名，统一为正式演示文案。
    sql.append(
        """UPDATE pn_pet_health_record r
JOIN pn_pet p ON p.id=r.pet_id
JOIN pn_owner o ON o.id=p.owner_id
JOIN pn_account a ON a.id=o.account_id
SET r.name='狂犬疫苗', r.note='年度加强'
WHERE a.username='user' AND p.name='旺财' AND r.name='狂犬疫苗（C阶段验收）';"""
    )
    sql.append(
        """UPDATE pn_care_incident
SET description='晚间食欲下降，精神尚可'
WHERE description='C阶段联调：晚间食欲下降，精神尚可';"""
    )

    sql.append("COMMIT;")
    return sql


def main():
    parser = argparse.ArgumentParser(description="生成演示库幂等修复 SQL（未计价订单 + 缺失健康档案）")
    parser.add_argument("--out", help="输出 SQL 文件路径（默认写入系统临时目录）")
    args = parser.parse_args()
    out = Path(args.out) if args.out else Path(tempfile.gettempdir()) / "petnest-repair-demo-data.sql"
    out.parent.mkdir(parents=True, exist_ok=True)
    sql = build_sql()
    out.write_text("\n".join(sql) + "\n", encoding="utf-8")
    print(f"generated {len(sql)} statements -> {out}")


if __name__ == "__main__":
    main()

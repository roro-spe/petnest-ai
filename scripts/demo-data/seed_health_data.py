#!/usr/bin/env python3
"""生成演示库健康档案与异常照护 SQL（供干净演示库在 DemoSeed 与业务数据之后导入）。

按「主人用户名 + 宠物名」定位宠物，不依赖自增主键，可在任意干净演示库重复执行。

用法：python seed_health_data.py --out health-data.sql
"""
import argparse
import tempfile
from datetime import datetime, timedelta
from pathlib import Path
from zoneinfo import ZoneInfo

from demo_fixtures import DEMO_PETS, HEALTH_PROFILES, HEALTH_RECORDS


def q(value):
    if value is None:
        return "NULL"
    return "'" + str(value).replace("'", "''") + "'"


def pet_scope(key):
    username, name = DEMO_PETS[key]
    return f"a.username={q(username)} AND p.name={q(name)}"


def build_sql(now=None):
    sql = ["SET NAMES utf8mb4;", "START TRANSACTION;"]
    sql.append("SET @staff_admin = (SELECT id FROM pn_account WHERE username='admin' LIMIT 1);")

    from_pet = ("FROM pn_pet p JOIN pn_owner o ON o.id=p.owner_id JOIN pn_account a ON a.id=o.account_id")

    for key, (medical, allergy, med, behavior, contact, phone) in HEALTH_PROFILES.items():
        sql.append(
            f"""INSERT INTO pn_pet_health(pet_id,medical_history,allergy_history,medication_notes,behavior_restrictions,emergency_contact_name,emergency_contact_phone,updated_by,updated_at,version)
SELECT p.id,{q(medical)},{q(allergy)},{q(med)},{q(behavior)},{q(contact)},{q(phone)},@staff_admin,'2026-12-20 10:00:00',1
{from_pet}
WHERE {pet_scope(key)}
  AND NOT EXISTS (SELECT 1 FROM pn_pet_health h WHERE h.pet_id=p.id);"""
        )

    for key, items in HEALTH_RECORDS.items():
        for record_type, name, performed, valid, note in items:
            sql.append(
                f"""INSERT INTO pn_pet_health_record(pet_id,record_type,name,performed_on,valid_until,note,created_by,created_at)
SELECT p.id,{q(record_type)},{q(name)},{q(performed)},{q(valid)},{q(note)},@staff_admin,'2026-12-20 10:00:00'
{from_pet}
WHERE {pet_scope(key)}
  AND NOT EXISTS (SELECT 1 FROM pn_pet_health_record r WHERE r.pet_id=p.id AND r.name={q(name)});"""
            )

    # A current, explicit reminder for the check-in demonstration; both record types remain present.
    yesterday = ((now or datetime.now(ZoneInfo('Asia/Shanghai'))).astimezone(ZoneInfo('Asia/Shanghai')).date() - timedelta(days=1)).isoformat()
    sql.append(f"""UPDATE pn_pet_health_record r JOIN pn_pet p ON p.id=r.pet_id
JOIN pn_owner o ON o.id=p.owner_id JOIN pn_account a ON a.id=o.account_id
SET r.valid_until={q(yesterday)} WHERE a.username='user2' AND p.name='汤圆'
AND r.name='体内外驱虫' AND r.performed_on<={q(yesterday)};""")

    # 异常照护演示数据挂在已入住订单 2/3 上；干净演示库没有这两笔订单时自动跳过，避免外键失败。
    incidents = [
        (2, 1, "INJURY", "活动后出现轻微跛行，检查脚垫无明显外伤，已减少运动观察", "FOLLOWING", 1,
         "已通知主人并安排明日复查，持续观察步态", "2026-12-21 02:00:00", "2026-12-20 09:30:00", 1),
        (2, 1, "REFUSAL", "晚餐剩食约三分之一，精神与饮水正常", "OPEN", None, None, None,
         "2026-12-20 10:20:00", 0),
        (3, 2, "VOMITING", "午后吐出少量毛球，清理后精神正常", "FOLLOWING", 1,
         "已清理并观察饮水和食欲，暂无需就医", "2026-12-21 02:00:00", "2026-12-20 09:50:00", 1),
    ]
    for order_id, pet_id, category, desc, status, handler, note, follow, reported, version in incidents:
        sql.append(
            f"""INSERT INTO pn_care_incident(order_id,pet_id,task_id,category,description,status,handler_id,handling_note,follow_up_at,reported_by,reported_at,closed_at,version)
SELECT {order_id},{pet_id},NULL,{q(category)},{q(desc)},{q(status)},{'NULL' if handler is None else '@staff_admin'},{q(note)},{'NULL' if follow is None else q(follow)},@staff_admin,{q(reported)},NULL,{version} FROM DUAL
WHERE EXISTS (SELECT 1 FROM pn_order WHERE id={order_id})
  AND NOT EXISTS (SELECT 1 FROM pn_care_incident WHERE order_id={order_id} AND description={q(desc)});"""
        )

    sql.append("COMMIT;")
    return sql


def main():
    parser = argparse.ArgumentParser(description="生成演示库健康档案与异常照护 SQL")
    parser.add_argument("--out", help="输出 SQL 文件路径（默认写入系统临时目录）")
    args = parser.parse_args()
    out = Path(args.out) if args.out else Path(tempfile.gettempdir()) / "petnest-health-data.sql"
    out.parent.mkdir(parents=True, exist_ok=True)
    statements = build_sql()
    out.write_text("\n".join(statements) + "\n", encoding="utf-8")
    print(f"generated {len(statements)} statements -> {out}")


if __name__ == "__main__":
    main()

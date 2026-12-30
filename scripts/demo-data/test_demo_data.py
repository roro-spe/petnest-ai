#!/usr/bin/env python3
"""演示数据生成脚本的静态/单元测试（无需数据库，可在 CI 直接运行）。"""
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

BASE = Path(__file__).resolve().parent
sys.path.insert(0, str(BASE))

import demo_fixtures  # noqa: E402
import repair_demo_data  # noqa: E402
import seed_business_data  # noqa: E402
import seed_health_data  # noqa: E402

DEMO_KEYS = {"wangcai", "mimi", "doudou", "xiaoqi", "kele", "tangyuan", "nuomi",
             "buding", "xueqiu", "zhima", "afu", "huajuan", "tuanzi"}
EXPECTED_NIGHTS = {101: 3, 102: 3, 103: 2, 104: 3, 105: 3, 106: 3,
                   107: 3, 108: 2, 109: 4, 110: 3, 111: 2, 112: 3}


class DemoDataScriptsTest(unittest.TestCase):
    def test_fixtures_cover_all_demo_pets_with_both_records(self):
        self.assertEqual(DEMO_KEYS, set(demo_fixtures.DEMO_PETS))
        self.assertEqual(DEMO_KEYS, set(demo_fixtures.HEALTH_PROFILES))
        self.assertEqual(DEMO_KEYS, set(demo_fixtures.HEALTH_RECORDS))
        identities = list(demo_fixtures.DEMO_PETS.values())
        self.assertEqual(len(identities), len(set(identities)), "宠物身份 (owner, name) 不能重复")
        for key, items in demo_fixtures.HEALTH_RECORDS.items():
            self.assertEqual({"VACCINE", "DEWORM"}, {item[0] for item in items}, key)
            for record_type, name, performed, valid, _ in items:
                self.assertIn(record_type, ("VACCINE", "DEWORM"))
                self.assertTrue(name and performed < valid, key)
        for key, profile in demo_fixtures.HEALTH_PROFILES.items():
            self.assertEqual(6, len(profile), key)
            self.assertTrue(all(str(value).strip() for value in profile), key)

    def test_seed_business_data_resolves_identities_and_prices_orders(self):
        sql, _ = seed_business_data.build_sql()
        text = "\n".join(sql)
        # 通过用户名/名称解析自增主键，兼容干净库与桌面库的不同账号编号。
        self.assertIn("SET @owner_1 = (SELECT o.id FROM pn_owner o JOIN pn_account a ON a.id=o.account_id WHERE a.username='user' LIMIT 1);", text)
        self.assertIn("SET @pet_1 = (SELECT p.id FROM pn_pet p WHERE p.owner_id=@owner_1 AND p.name='旺财' LIMIT 1);", text)
        self.assertIn("SET @slot_1 = (SELECT id FROM pn_slot WHERE code='A01' LIMIT 1);", text)
        self.assertIn("SET @base_price_standard = (SELECT base_price_cents FROM pn_room_type WHERE id=@room_type_standard);", text)
        self.assertIn("SET @care_template = (SELECT id FROM pn_care_template ORDER BY id LIMIT 1);", text)

        orders = [s for s in sql if s.startswith("INSERT INTO pn_order(id,order_no") and "'PN-LIVE-" not in s]
        self.assertEqual(set(EXPECTED_NIGHTS), {int(s.split("VALUES (")[1].split(",")[0]) for s in orders})
        for statement in orders:
            oid = int(statement.split("VALUES (")[1].split(",")[0])
            self.assertIn(f"(@base_price_standard * {EXPECTED_NIGHTS[oid]})", statement, f"order {oid} total_cents missing")
            self.assertNotIn(",1,0,", statement.replace("@staff_admin,0,", ""), f"order {oid} hardcoded creator id")
        order_101 = next(s for s in orders if s.startswith("INSERT INTO pn_order(id,order_no") and "VALUES (101," in s)
        self.assertIn(",@owner_1,@pet_1,@slot_1,", order_101)

        night_rows = [s for s in sql if s.startswith("INSERT INTO pn_order_price_night(") and int(s.split("VALUES (")[1].split(",")[0]) in EXPECTED_NIGHTS]
        self.assertEqual(sum(EXPECTED_NIGHTS.values()), len(night_rows))
        actual_nights = {}
        for statement in night_rows:
            oid = int(statement.split("VALUES (")[1].split(",")[0])
            actual_nights[oid] = actual_nights.get(oid, 0) + 1
            self.assertIn(",@room_type_standard,@base_price_standard,NULL,NULL,@base_price_standard);", statement)
        self.assertEqual(EXPECTED_NIGHTS, actual_nights)

        payments = [s for s in sql if s.startswith("INSERT INTO pn_order_payment(") and int(s.split("VALUES (")[1].split(",")[0]) in EXPECTED_NIGHTS]
        self.assertEqual(len(EXPECTED_NIGHTS), len(payments))
        self.assertEqual(6, sum("'PAID'" in s for s in payments))
        self.assertEqual(6, sum("'UNPAID'" in s for s in payments))
        txns = [s for s in sql if s.startswith("INSERT INTO pn_payment_transaction(")]
        self.assertEqual(6, len(txns))
        self.assertTrue(all("'demo-seed-pay-" in s and ",@staff_admin," in s for s in txns))

    def test_live_scenario_at_midnight_and_overlapping_reservation(self):
        from datetime import datetime, timezone
        sql, _ = seed_business_data.build_sql(datetime(2026, 12, 29, 16, 0, tzinfo=timezone.utc))
        text = "\n".join(sql)
        self.assertIn("'PN-LIVE-201'", text)
        self.assertIn("'PN-LIVE-204'", text)
        self.assertIn("@slot_A03,'2026-12-29','2027-01-02'", text)
        self.assertEqual(2, sum(s.startswith('INSERT INTO pn_report_publication(') and ('SELECT 201,' in s or 'SELECT 202,' in s) for s in sql))
        self.assertEqual(4, sum(s.startswith('INSERT INTO pn_telemetry(') for s in sql))
        self.assertIn("'2026-12-29 16:00:00'", text)

    def test_seed_health_data_covers_all_fixtures_by_identity(self):
        sql = seed_health_data.build_sql()
        text = "\n".join(sql)
        self.assertIn("SET @staff_admin = (SELECT id FROM pn_account WHERE username='admin' LIMIT 1);", text)
        health_inserts = [s for s in sql if s.startswith("INSERT INTO pn_pet_health(")]
        record_inserts = [s for s in sql if s.startswith("INSERT INTO pn_pet_health_record(")]
        self.assertEqual(len(DEMO_KEYS), len(health_inserts))
        self.assertEqual(len(DEMO_KEYS) * 2, len(record_inserts))
        for statement in health_inserts + record_inserts:
            self.assertIn("JOIN pn_owner o ON o.id=p.owner_id JOIN pn_account a ON a.id=o.account_id", statement)
            self.assertIn("a.username=", statement)
            self.assertIn("p.name=", statement)
            self.assertIn("NOT EXISTS", statement)
        xiaoqi_health = next(s for s in health_inserts if "p.name='小栖-IoT测试'" in s)
        self.assertIn("a.username='user'", xiaoqi_health)
        self.assertIn("外出需牵引", xiaoqi_health)
        xiaoqi_records = [s for s in record_inserts if "p.name='小栖-IoT测试'" in s]
        self.assertEqual(2, len(xiaoqi_records))
        zhima_records = [s for s in record_inserts if "a.username='user4' AND p.name='芝麻'" in s]
        self.assertEqual(2, len(zhima_records))
        self.assertTrue(any("'DEWORM'" in s and "体内外驱虫" in s and "2027-02-18" in s for s in zhima_records))
        tuanzi_health = next(s for s in health_inserts if "p.name='团子'" in s)
        self.assertIn("13800002002", tuanzi_health)
        self.assertIn("WHERE EXISTS (SELECT 1 FROM pn_order WHERE id=2)", text)
        self.assertTrue(sql[-1].startswith("COMMIT"))

    def test_repair_demo_data_is_idempotent_and_covers_known_gaps(self):
        sql = repair_demo_data.build_sql()
        text = "\n".join(sql)
        self.assertIn("SET @staff_admin = (SELECT id FROM pn_account WHERE username='admin' LIMIT 1);", text)
        self.assertTrue(any(s.startswith("INSERT INTO pn_order_price_night(") for s in sql))
        self.assertIn("WHERE NOT EXISTS (SELECT 1 FROM pn_order_price_night existing WHERE existing.order_id = o.id)", text)
        self.assertIn("ORDER BY pr2.priority DESC, pr2.id DESC", text)
        self.assertIn("SET o.total_cents = nights.room_fee + COALESCE(fees.fee, 0)", text)
        self.assertIn("WHERE o.total_cents = 0;", text)
        self.assertTrue(any(s.startswith("INSERT INTO pn_payment_transaction(") for s in sql))
        self.assertIn("'demo-backfill-pay-'", text)
        self.assertIn("WHERE o.status = 'CHECKED_OUT'", text)
        self.assertIn("WHERE NOT EXISTS (SELECT 1 FROM pn_order_payment p WHERE p.order_id = o.id)", text)

        health_inserts = [s for s in sql if s.startswith("INSERT INTO pn_pet_health(")]
        record_inserts = [s for s in sql if s.startswith("INSERT INTO pn_pet_health_record(")]
        field_updates = [s for s in sql if s.startswith("UPDATE pn_pet_health h\n")]
        self.assertEqual(len(DEMO_KEYS), len(health_inserts))
        self.assertEqual(len(DEMO_KEYS) * 2, len(record_inserts))
        self.assertEqual(len(DEMO_KEYS), len(field_updates))
        self.assertTrue(all("NOT EXISTS" in s for s in health_inserts + record_inserts))
        self.assertTrue(all("IF(h.emergency_contact_phone IS NULL OR TRIM(h.emergency_contact_phone)=''" in s for s in field_updates))
        xiaoqi_health = next(s for s in health_inserts if "p.name='小栖-IoT测试'" in s)
        self.assertIn("外出需牵引", xiaoqi_health)
        self.assertIn("@staff_admin", xiaoqi_health)
        zhima_deworm = next(s for s in record_inserts if "p.name='芝麻'" in s and "'DEWORM'" in s)
        self.assertIn("2027-02-18", zhima_deworm)
        self.assertIn("狂犬疫苗（C阶段验收）", text)
        self.assertIn("SET r.name='狂犬疫苗'", text)
        self.assertIn("a.username='user' AND p.name='旺财' AND r.name='狂犬疫苗（C阶段验收）'", text)
        self.assertIn("C阶段联调：晚间食欲下降，精神尚可", text)
        self.assertIn("SET description='晚间食欲下降，精神尚可'", text)
        self.assertTrue(sql[-1].startswith("COMMIT"))

    def test_cli_writes_sql_files(self):
        with tempfile.TemporaryDirectory() as tmp:
            for script, name in ((seed_business_data, "business.sql"),
                                 (seed_health_data, "health.sql"),
                                 (repair_demo_data, "repair.sql")):
                out = Path(tmp) / name
                result = subprocess.run([sys.executable, str(BASE / f"{script.__name__}.py"), "--out", str(out)],
                                        capture_output=True, text=True, check=True)
                self.assertTrue(out.exists() and "COMMIT;" in out.read_text(encoding="utf-8"), result.stdout)


if __name__ == "__main__":
    unittest.main()

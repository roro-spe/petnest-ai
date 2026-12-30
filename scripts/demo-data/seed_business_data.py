#!/usr/bin/env python3
"""生成演示库历史/未来订单业务数据 SQL（供干净演示库在 DemoSeed 之后导入）。

通过 SQL 变量按用户名/房位编码解析账号、主人、宠物、房位与房型，不依赖自增主键；
覆盖宠物 101-109、订单 101-112（已离店 / 待入住 / 已取消）、照护计划与执行记录、
本地照片、已发布日报、评估草稿/复核，以及逐夜价格快照与模拟收款记录。

用法：python seed_business_data.py --out business-data.sql
"""
import argparse
import base64
import hashlib
import json
import tempfile
from datetime import datetime, timedelta, timezone
from pathlib import Path
from zoneinfo import ZoneInfo

SH = ZoneInfo("Asia/Shanghai")
PNG_HEX = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
).hex()

OWNER = {1: "@owner_1", 2: "@owner_2", 3: "@owner_3", 4: "@owner_4", 5: "@owner_5"}
PET = {1: "@pet_1", 2: "@pet_2", 3: "@pet_3", **{i: str(i) for i in range(101, 110)}}
SLOT = {1: "@slot_1", 2: "@slot_2"}
ROOM_BY_SLOT = {1: "@room_1", 2: "@room_2"}
STAFF = {1: "@staff_admin", 2: "@staff_admin2"}


def q(value):
    if value is None:
        return "NULL"
    if isinstance(value, (int, float)):
        return str(value)
    return "'" + str(value).replace("'", "''") + "'"


def utc(local_text):
    local = datetime.strptime(local_text, "%Y-%m-%d %H:%M:%S").replace(tzinfo=SH)
    return local.astimezone(timezone.utc).strftime("%Y-%m-%d %H:%M:%S")


def sha(text):
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def build_sql(now=None):
    now = (now or datetime.now(timezone.utc)).astimezone(SH).replace(microsecond=0)
    today = now.date()
    sql = ["SET NAMES utf8mb4;", "START TRANSACTION;"]
    sql.extend([
        "SET @staff_admin = (SELECT id FROM pn_account WHERE username='admin' LIMIT 1);",
        "SET @staff_admin2 = (SELECT id FROM pn_account WHERE username='admin2' LIMIT 1);",
        "SET @account_user = (SELECT id FROM pn_account WHERE username='user' LIMIT 1);",
        "SET @owner_1 = (SELECT o.id FROM pn_owner o JOIN pn_account a ON a.id=o.account_id WHERE a.username='user' LIMIT 1);",
        "SET @owner_2 = (SELECT o.id FROM pn_owner o JOIN pn_account a ON a.id=o.account_id WHERE a.username='user2' LIMIT 1);",
        "SET @owner_3 = (SELECT o.id FROM pn_owner o JOIN pn_account a ON a.id=o.account_id WHERE a.username='user3' LIMIT 1);",
        "SET @owner_4 = (SELECT o.id FROM pn_owner o JOIN pn_account a ON a.id=o.account_id WHERE a.username='user4' LIMIT 1);",
        "SET @owner_5 = (SELECT o.id FROM pn_owner o JOIN pn_account a ON a.id=o.account_id WHERE a.username='user5' LIMIT 1);",
        "SET @pet_1 = (SELECT p.id FROM pn_pet p WHERE p.owner_id=@owner_1 AND p.name='旺财' LIMIT 1);",
        "SET @pet_2 = (SELECT p.id FROM pn_pet p WHERE p.owner_id=@owner_1 AND p.name='咪咪' LIMIT 1);",
        "SET @pet_3 = (SELECT p.id FROM pn_pet p WHERE p.owner_id=@owner_2 AND p.name='豆豆' LIMIT 1);",
        "SET @slot_1 = (SELECT id FROM pn_slot WHERE code='A01' LIMIT 1);",
        "SET @slot_2 = (SELECT id FROM pn_slot WHERE code='B01' LIMIT 1);",
        "SET @room_1 = (SELECT room_id FROM pn_slot WHERE id=@slot_1);",
        "SET @room_2 = (SELECT room_id FROM pn_slot WHERE id=@slot_2);",
        "SET @room_type_standard = (SELECT id FROM pn_room_type WHERE code='STANDARD' LIMIT 1);",
        "SET @base_price_standard = (SELECT base_price_cents FROM pn_room_type WHERE id=@room_type_standard);",
        "SET @care_template = (SELECT id FROM pn_care_template ORDER BY id LIMIT 1);",
    ])

    # Dedicated overflow slots keep the fixed historical reservations intact.
    for code, room in [('A02', '@room_1'), ('B02', '@room_2'), ('A03', '@room_1'), ('B03', '@room_2')]:
        sql.append(f"INSERT INTO pn_slot(room_id,code,enabled,live_state,version) SELECT {room},{q(code)},1,'READY',0 WHERE NOT EXISTS (SELECT 1 FROM pn_slot WHERE code={q(code)});")
        sql.append(f"SET @slot_{code} = (SELECT id FROM pn_slot WHERE code={q(code)});")

    # 1) New pets for existing demo owners
    new_pets = [
        (101, 2, "可乐", "DOG", "柴犬", 8.60, "2022-06-30", "每日早晚各遛弯一次，喜欢追飞盘", "无已知食物过敏", "性格活泼，见到陌生人会叫两声"),
        (102, 2, "汤圆", "CAT", "布偶猫", 5.10, "2023-03-12", "喜欢被抱，爱玩逗猫棒", "对海鲜类零食敏感", "毛发较长，需要每日梳毛"),
        (103, 3, "糯米", "DOG", "泰迪", 4.20, "2023-11-05", "粘人，喜欢趴在腿上", "不能吃巧克力等甜食", "需要定时梳毛"),
        (104, 3, "布丁", "CAT", "橘猫", 5.60, "2022-08-20", "爱睡觉，对猫薄荷不感兴趣", "无", "性格温顺，喂食需控制分量"),
        (105, 4, "雪球", "DOG", "萨摩耶", 22.00, "2021-12-01", "每天需要大量运动，喜欢户外奔跑", "皮肤容易过敏，需使用低敏洗护", "掉毛较多，需每日梳理"),
        (106, 4, "芝麻", "CAT", "英短", 4.50, "2024-01-18", "安静，喜欢晒太阳", "暂无", "有点怕生，建议安静房间"),
        (107, 5, "阿福", "DOG", "边境牧羊犬", 18.30, "2022-09-09", "非常聪明，需要益智玩具消耗精力", "对鸡肉轻微过敏", "精力旺盛，每天至少遛弯两次"),
        (108, 5, "花卷", "CAT", "美短", 4.90, "2023-05-22", "喜欢爬猫架，爱玩小球", "无", "容易紧张，新环境需适应"),
        (109, 1, "团子", "CAT", "银渐层", 4.30, "2024-02-14", "喜欢安静地在窗边晒太阳", "肠胃敏感，换粮需循序渐进", "性格慢热，怕大声音"),
    ]
    for pid, owner, name, species, breed, weight, birthday, habits, restrictions, notes in new_pets:
        sql.append(
            "INSERT INTO pn_pet(id,owner_id,name,species,breed,weight_kg,birthday,habits,restrictions,notes,active,version,created_by,updated_by,created_at,updated_at) VALUES "
            f"({pid},{OWNER[owner]},{q(name)},{q(species)},{q(breed)},{weight},{q(birthday)},{q(habits)},{q(restrictions)},{q(notes)},1,0,@staff_admin,@staff_admin,'2026-12-20 04:00:00','2026-12-20 04:00:00');"
        )

    pets = {
        1: ("DOG", "旺财", "每日两次遛弯，喜欢捡球", "对鸡肉轻微过敏，避免含鸡胸肉的零食", "性格亲人，不排斥梳毛"),
        2: ("CAT", "咪咪", "喜欢逗猫棒，午后爱晒太阳", "肠胃敏感，换粮需循序渐进", "初到陌生环境会紧张，建议安静房间适应"),
        3: ("DOG", "豆豆", "喜欢追球和散步", "暂无已知过敏", "性格胆小，需要温柔对待"),
        103: ("DOG", "糯米", "粘人，喜欢趴在腿上", "不能吃巧克力等甜食", "需要定时梳毛"),
        105: ("DOG", "雪球", "每天需要大量运动，喜欢户外奔跑", "皮肤容易过敏，需使用低敏洗护", "掉毛较多，需每日梳理"),
        107: ("DOG", "阿福", "非常聪明，需要益智玩具消耗精力", "对鸡肉轻微过敏", "精力旺盛，每天至少遛弯两次"),
        104: ("CAT", "布丁", "爱睡觉，对猫薄荷不感兴趣", "无", "性格温顺，喂食需控制分量"),
        106: ("CAT", "芝麻", "安静，喜欢晒太阳", "暂无", "有点怕生，建议安静房间"),
        108: ("CAT", "花卷", "喜欢爬猫架，爱玩小球", "无", "容易紧张，新环境需适应"),
        109: ("CAT", "团子", "喜欢安静地在窗边晒太阳", "肠胃敏感，换粮需循序渐进", "性格慢热，怕大声音"),
    }

    template_items = [
        ("WALK", "活动", "17:00:00", "按宠物注意事项安排活动", 1),
        ("WATER", "加水", "08:00:00", "核对饮水并记录实际执行情况", 1),
    ]

    historical = [
        # id, owner, pet, slot, arrival, departure, created, checkin, checkout, clean, employee
        (101, 1, 1, 1, "2026-11-02", "2026-11-05", "2026-10-28 10:15:00", "2026-11-02 09:20:00", "2026-11-05 15:10:00", "2026-11-05 15:35:00", 1),
        (102, 1, 2, 2, "2026-11-10", "2026-11-13", "2026-11-04 15:30:00", "2026-11-10 09:40:00", "2026-11-13 14:30:00", "2026-11-13 15:05:00", 2),
        (103, 2, 3, 1, "2026-11-18", "2026-11-20", "2026-11-12 11:20:00", "2026-11-18 10:10:00", "2026-11-20 16:00:00", "2026-11-20 16:25:00", 1),
        (104, 3, 103, 2, "2026-12-01", "2026-12-04", "2026-11-25 09:50:00", "2026-12-01 09:10:00", "2026-12-04 11:20:00", "2026-12-04 11:50:00", 2),
        (105, 4, 105, 1, "2026-12-08", "2026-12-11", "2026-12-02 14:10:00", "2026-12-08 09:30:00", "2026-12-11 17:00:00", "2026-12-11 17:25:00", 1),
        (106, 5, 107, 2, "2026-12-12", "2026-12-15", "2026-12-05 10:40:00", "2026-12-12 08:30:00", "2026-12-15 12:10:00", "2026-12-15 12:35:00", 2),
    ]
    reserved = [
        # id, owner, pet, slot, arrival, departure, created, template
        (107, 1, 1, 1, "2026-12-25", "2026-12-28", "2026-12-19 14:20:00", 1),
        (108, 2, 3, 2, "2026-12-25", "2026-12-27", "2026-12-19 16:05:00", 1),
        (109, 3, 104, 1, "2026-12-29", "2027-01-02", "2026-12-18 11:30:00", 1),
        (110, 4, 106, 2, "2027-01-05", "2027-01-08", "2026-12-19 09:45:00", 1),
        (111, 5, 108, 1, "2027-01-10", "2027-01-12", "2026-12-19 10:50:00", 1),
    ]
    cancelled = (112, 1, 109, 2, "2026-10-20", "2026-10-23", "2026-10-10 09:15:00", "2026-10-15 09:30:00", "主人临时调整出行计划，提前取消预订")

    task_id = 1001
    media_seq = 1
    report_id = 1001

    def price_nights(oid, arrival, departure):
        start = datetime.strptime(arrival, "%Y-%m-%d").date()
        end = datetime.strptime(departure, "%Y-%m-%d").date()
        nights = [start + timedelta(days=i) for i in range((end - start).days)]
        for night in nights:
            sql.append(
                "INSERT INTO pn_order_price_night(order_id,night,room_type_id,base_price_cents,price_rule_id,rule_note,price_cents) VALUES "
                f"({oid},{q(night.strftime('%Y-%m-%d'))},@room_type_standard,@base_price_standard,NULL,NULL,@base_price_standard);"
            )
        return len(nights)

    # 2) Historical checked-out orders with care tasks, records, local media and published local-template reports
    for (oid, owner, pet, slot, arrival, departure, created, checkin, checkout, clean, employee) in historical:
        species, pname, habits, restrictions, notes = pets[pet]
        start = datetime.strptime(arrival, "%Y-%m-%d").date()
        end = datetime.strptime(departure, "%Y-%m-%d").date()
        nights = [start + timedelta(days=i) for i in range((end - start).days)]
        total_expr = f"(@base_price_standard * {len(nights)})"
        order_no = f"PN-DEMO-{arrival.replace('-', '')}-{oid}"
        notes_text = "；".join([habits or "", restrictions or "", notes or ""])
        sql.append(
            "INSERT INTO pn_order(id,order_no,owner_id,pet_id,slot_id,arrival,departure,status,creator_id,version,created_at,check_in_at,check_out_at,total_cents,care_template_id,check_in_room_id) VALUES "
            f"({oid},{q(order_no)},{OWNER[owner]},{PET[pet]},{SLOT[slot]},{q(arrival)},{q(departure)},'CHECKED_OUT',@staff_admin,0,{q(utc(created))},{q(utc(checkin))},{q(utc(checkout))},{total_expr},@care_template,{ROOM_BY_SLOT[slot]});"
        )
        price_nights(oid, arrival, departure)
        sql.append(
            "INSERT INTO pn_order_payment(order_id,status,paid_cents,refunded_cents,version,updated_at) VALUES "
            f"({oid},'PAID',{total_expr},0,1,{q(utc(checkout))});"
        )
        sql.append(
            "INSERT INTO pn_payment_transaction(order_id,txn_type,amount_cents,status,provider,actor_id,request_key,request_hash,reason,created_at) VALUES "
            f"({oid},'PAYMENT',{total_expr},'SUCCEEDED','MOCK',@staff_admin,{q('demo-seed-pay-' + str(oid))},{q(sha(f'seed-payment:{oid}:{len(nights)}:{arrival}'))},{q('演示数据：历史订单模拟收款')},{q(utc(checkout))});"
        )
        sql.append(
            f"INSERT INTO pn_order_event(order_id,action,actor_id,reason,created_at) VALUES ({oid},'CREATE',@staff_admin,NULL,{q(utc(created))});"
        )
        sql.append(
            f"INSERT INTO pn_order_event(order_id,action,actor_id,reason,created_at) VALUES ({oid},'CHECK_IN',@staff_admin,'店员现场办理',{q(utc(checkin))});"
        )
        sql.append(
            f"INSERT INTO pn_order_event(order_id,action,actor_id,reason,created_at) VALUES ({oid},'CHECK_OUT',@staff_admin,'主人按时接回，完成离店办理',{q(utc(checkout))});"
        )
        sql.append(
            f"INSERT INTO pn_order_event(order_id,action,actor_id,reason,created_at) VALUES ({oid},'CLEAN',{STAFF[employee]},'房位清洁消毒完成',{q(utc(clean))});"
        )
        sql.append(
            f"INSERT INTO pn_work_item(job_type,business_key,order_id,state,created_at) VALUES ('CARE_INITIAL',{q(str(oid))},{oid},'DONE',{q(utc(checkin))});"
        )
        sql.append(
            f"INSERT INTO pn_work_item(job_type,business_key,order_id,state,created_at) VALUES ('REPORT_CHECKOUT',{q(str(oid) + ':' + departure)},{oid},'DONE',{q(utc(checkout))});"
        )
        sql.append(
            f"INSERT INTO pn_cleaning_record(previous_order_id,slot_id,employee_id,confirmed_at,note) VALUES ({oid},{SLOT[slot]},{STAFF[employee]},{q(utc(clean))},'已更换床品并完成房位清洁消毒');"
        )
        sql.append(f"INSERT INTO pn_care_plan(order_id,template_id,pet_notes) VALUES ({oid},@care_template,{q(notes_text)});")
        for code, label, local_time, instruction, interval_days in template_items:
            sql.append(
                f"INSERT INTO pn_care_plan_item(order_id,code,label,local_time,instruction,interval_days) VALUES ({oid},{q(code)},{q(label)},{q(local_time)},{q(instruction)},{interval_days});"
            )

        day_summaries = {}
        for idx, day in enumerate(nights):
            items_for_day = []
            if idx > 0:
                items_for_day.append(("WATER", "加水", "08:00:00"))
            items_for_day.append(("WALK", "活动", "17:00:00"))
            for code, label, local_time in items_for_day:
                current_task_id = task_id
                task_id += 1
                sched_local = f"{day.strftime('%Y-%m-%d')} {local_time}"
                offset_min = 6 if code == "WATER" else 12
                perf_local = (datetime.strptime(sched_local, "%Y-%m-%d %H:%M:%S") + timedelta(minutes=offset_min)).strftime("%Y-%m-%d %H:%M:%S")
                if code == "WATER":
                    note = "已清洗水碗并更换新鲜饮水，饮水正常。"
                else:
                    if species == "CAT":
                        note = "已在房内使用逗猫棒互动20分钟，精神良好。" if idx % 2 == 0 else "已安排室内活动，猫咪情绪稳定。"
                    else:
                        note = "已按要求遛弯30分钟，精神状态良好。" if idx % 2 == 0 else "已完成户外活动，食欲与精神正常。"
                media_id = f"10000000-0000-4000-8000-{media_seq:012d}"
                media_seq += 1
                sql.append(
                    f"INSERT INTO pn_care_task(id,order_id,item_code,business_date,scheduled_at,status,version) VALUES ({current_task_id},{oid},{q(code)},{q(day.strftime('%Y-%m-%d'))},{q(utc(sched_local))},'DONE',1);"
                )
                sql.append(
                    "INSERT INTO pn_care_media(id,order_id,task_id,uploader_id,content_type,payload,created_at,attached,object_key) VALUES "
                    f"({q(media_id)},{oid},{current_task_id},{STAFF[employee]},'image/png',UNHEX('{PNG_HEX}'),{q(utc(perf_local))},1,NULL);"
                )
                sql.append(
                    "INSERT INTO pn_care_record(task_id,order_id,performed_at,employee_id,note,media_id) VALUES "
                    f"({current_task_id},{oid},{q(utc(perf_local))},{STAFF[employee]},{q(note)},{q(media_id)});"
                )
                day_summaries.setdefault(day.strftime("%Y-%m-%d"), []).append((code, label, note, current_task_id))

        for date_str, entries in sorted(day_summaries.items()):
            entries.sort(key=lambda x: 0 if x[0] == "WATER" else 1)
            summary = "；".join(f"{label}：{note}" for _, label, note, _ in entries)
            evidence = ",".join(str(tid) for _, _, _, tid in entries)
            rid = report_id
            report_id += 1
            published_local = f"{date_str} 20:30:00"
            sql.append(
                "INSERT INTO pn_daily_report(id,order_id,business_date,revision,source,input_hash,summary,evidence_refs,pending_items,status,version,reviewer_id,published_at,provider_model) VALUES "
                f"({rid},{oid},{q(date_str)},1,'LOCAL_TEMPLATE',{q(sha(f'{oid}:{date_str}:{summary}'))},{q(summary)},{q(evidence)},'', 'PUBLISHED',1,@staff_admin,{q(utc(published_local))},NULL);"
            )
            sql.append(
                f"INSERT INTO pn_report_publication(order_id,business_date,report_id) VALUES ({oid},{q(date_str)},{rid});"
            )

    # 3) Future reserved orders with occupancy nights and price snapshots
    for (oid, owner, pet, slot, arrival, departure, created, template) in reserved:
        # Move only reservations overlapping the current two-night live scenario.
        slot_ref = SLOT[slot]
        if datetime.strptime(arrival, '%Y-%m-%d').date() < today + timedelta(days=2) and datetime.strptime(departure, '%Y-%m-%d').date() > today - timedelta(days=1):
            slot_ref = '@slot_A03' if slot == 1 else '@slot_B03'
        order_no = f"PN-DEMO-{arrival.replace('-', '')}-{oid}"
        start = datetime.strptime(arrival, "%Y-%m-%d").date()
        end = datetime.strptime(departure, "%Y-%m-%d").date()
        total_expr = f"(@base_price_standard * {(end - start).days})"
        sql.append(
            "INSERT INTO pn_order(id,order_no,owner_id,pet_id,slot_id,arrival,departure,status,creator_id,version,created_at,total_cents,care_template_id) VALUES "
            f"({oid},{q(order_no)},{OWNER[owner]},{PET[pet]},{slot_ref},{q(arrival)},{q(departure)},'RESERVED',@staff_admin,0,{q(utc(created))},{total_expr},@care_template);"
        )
        price_nights(oid, arrival, departure)
        sql.append(
            "INSERT INTO pn_order_payment(order_id,status,paid_cents,refunded_cents,version,updated_at) VALUES "
            f"({oid},'UNPAID',0,0,0,{q(utc(created))});"
        )
        sql.append(
            f"INSERT INTO pn_order_event(order_id,action,actor_id,reason,created_at) VALUES ({oid},'CREATE',@staff_admin,NULL,{q(utc(created))});"
        )
        for i in range((end - start).days):
            night = (start + timedelta(days=i)).strftime("%Y-%m-%d")
            sql.append(
                f"INSERT INTO pn_occupancy_night(order_id,slot_id,pet_id,night) VALUES ({oid},{slot_ref},{PET[pet]},{q(night)});"
            )

    # 4) Cancelled historical order (no occupancy nights after cancellation, keeps price snapshot)
    oid, owner, pet, slot, arrival, departure, created, cancelled_at, reason = cancelled
    order_no = f"PN-DEMO-{arrival.replace('-', '')}-{oid}"
    start = datetime.strptime(arrival, "%Y-%m-%d").date()
    end = datetime.strptime(departure, "%Y-%m-%d").date()
    total_expr = f"(@base_price_standard * {(end - start).days})"
    sql.append(
        "INSERT INTO pn_order(id,order_no,owner_id,pet_id,slot_id,arrival,departure,status,creator_id,version,cancelled_at,cancel_reason,created_at,total_cents,care_template_id) VALUES "
        f"({oid},{q(order_no)},{OWNER[owner]},{PET[pet]},{SLOT[slot]},{q(arrival)},{q(departure)},'CANCELLED',@staff_admin,1,{q(utc(cancelled_at))},{q(reason)},{q(utc(created))},{total_expr},@care_template);"
    )
    price_nights(oid, arrival, departure)
    sql.append(
        "INSERT INTO pn_order_payment(order_id,status,paid_cents,refunded_cents,version,updated_at) VALUES "
        f"({oid},'UNPAID',0,0,0,{q(utc(created))});"
    )
    sql.append(
        f"INSERT INTO pn_order_event(order_id,action,actor_id,reason,created_at) VALUES ({oid},'CREATE',@staff_admin,NULL,{q(utc(created))});"
    )
    sql.append(
        f"INSERT INTO pn_order_event(order_id,action,actor_id,reason,created_at) VALUES ({oid},'CANCEL',@account_user,{q(reason)},{q(utc(cancelled_at))});"
    )

    # 5) Local-rules assessments for future orders (clearly marked LOCAL_RULES, not AI)
    def assessment_insert(aid, oid, pet, status, version, reviewer, reviewed_local, created_local):
        species, pname, habits, restrictions, notes = pets[pet]
        breed = "金毛寻回犬" if pet == 1 else "柯基"
        weight = "24.5" if pet == 1 else "11.2"
        birthday = "2022-04-18" if pet == 1 else "2023-01-15"
        species_text = "犬" if species == "DOG" else "猫"
        content = {
            "summary": f"{pname}（{species_text}，{breed}，{weight}kg，生日{birthday}），习惯：{habits}；禁忌：{restrictions}；备注：{notes}。",
            "reviewItems": ["核对疫苗接种与驱虫记录", "确认喂食计划与食物过敏信息", "确认紧急联系人及接送方式"],
            "suggestions": ["入住前再次核对宠物近期健康状况", "按注意事项准备独立食盆与牵引绳"],
            "missingFields": ["紧急联系人及电话", "疫苗接种记录", "喂食计划"],
        }
        content_json = json.dumps(content, ensure_ascii=False)
        sql.append(
            "INSERT INTO pn_assessment(id,order_id,input_hash,source,provider_model,content,status,version,reviewer_id,reviewed_at,created_at) VALUES "
            f"({aid},{oid},{q(sha(f'assessment:{oid}'))},'LOCAL_RULES','local-rules-v1',{q(content_json)},{q(status)},{version},"
            f"{'@staff_admin' if reviewer else 'NULL'},{q(utc(reviewed_local)) if reviewed_local else 'NULL'},{q(utc(created_local))});"
        )

    assessment_insert(1001, 107, 1, "DRAFT", 0, None, None, "2026-12-19 14:25:00")
    assessment_insert(1002, 108, 3, "REVIEWED", 1, 1, "2026-12-19 16:20:00", "2026-12-19 16:10:00")

    sql.extend(live_scenario(now))
    sql.append("COMMIT;")
    stats = {"statements": len(sql), "tasks": task_id - 1001, "media": media_seq - 1, "reports": report_id - 1001}
    return sql, stats


def live_scenario(now):
    """Add a current, isolated story after the fixed historical fixtures."""
    today = now.date()
    yesterday, tomorrow = today - timedelta(days=1), today + timedelta(days=1)
    # Equal timestamps are valid lower bounds; samples never lie in the future.
    stamp = q(now.astimezone(timezone.utc).strftime('%Y-%m-%d %H:%M:%S'))
    day = q(today.isoformat())
    rows = []
    # Two checked-in pets, one immediately check-in-able reservation, one awaiting cleaning.
    scenarios = [(201, '@owner_2', '101', '@slot_1', '@room_1', 'CHECKED_IN'),
                 (202, '@owner_3', '103', '@slot_2', '@room_2', 'CHECKED_IN'),
                 (203, '@owner_2', '102', '@slot_A02', '@room_1', 'RESERVED'),
                 (204, '@owner_4', '105', '@slot_B02', '@room_2', 'CHECKED_OUT')]
    for oid, owner, pet, slot, room, status in scenarios:
        start = yesterday if status == 'CHECKED_OUT' else today
        end = today if status == 'CHECKED_OUT' else tomorrow
        checkin = (q((now - timedelta(minutes=1)).astimezone(timezone.utc).strftime('%Y-%m-%d %H:%M:%S'))
                   if status == 'CHECKED_OUT' else stamp if status == 'CHECKED_IN' else 'NULL')
        checkout = stamp if status == 'CHECKED_OUT' else 'NULL'
        rows.append(f"INSERT INTO pn_order(id,order_no,owner_id,pet_id,slot_id,arrival,departure,status,creator_id,version,created_at,check_in_at,check_out_at,total_cents,care_template_id,check_in_room_id) VALUES ({oid},'PN-LIVE-{oid}',{owner},{pet},{slot},{q(start.isoformat())},{q(end.isoformat())},{q(status)},@staff_admin,0,{stamp},{checkin},{checkout},@base_price_standard,@care_template,{room if status != 'RESERVED' else 'NULL'});")
        rows.append(f"INSERT INTO pn_order_price_night(order_id,night,room_type_id,base_price_cents,price_rule_id,rule_note,price_cents) VALUES ({oid},{q(start.isoformat())},@room_type_standard,@base_price_standard,NULL,NULL,@base_price_standard);")
        rows.append(f"INSERT INTO pn_order_payment(order_id,status,paid_cents,refunded_cents,version,updated_at) VALUES ({oid},'UNPAID',0,0,0,{stamp});")
        if status != 'CHECKED_OUT':
            rows.append(f"INSERT INTO pn_occupancy_night(order_id,slot_id,pet_id,night) VALUES ({oid},{slot},{pet},{q(start.isoformat())});")
        if status == 'CHECKED_IN':
            rows.extend([
                f"INSERT INTO pn_active_stay(order_id,slot_id,pet_id,checked_in_at) VALUES ({oid},{slot},{pet},{stamp});",
                f"UPDATE pn_slot SET live_state='OCCUPIED',current_order_id={oid} WHERE id={slot};",
                f"INSERT INTO pn_care_plan(order_id,template_id,pet_notes) VALUES ({oid},@care_template,'请核对健康档案');",
                f"INSERT INTO pn_care_plan_item(order_id,code,label,local_time,instruction,interval_days) VALUES ({oid},'WATER','加水','08:00:00','核对饮水',1);",
                f"INSERT INTO pn_care_task(order_id,item_code,business_date,scheduled_at,status,version) VALUES ({oid},'WATER',{day},{stamp},'PENDING',0);",
                f"INSERT INTO pn_daily_report(order_id,business_date,revision,source,input_hash,summary,evidence_refs,pending_items,status,version,reviewer_id,published_at,provider_model) VALUES ({oid},{day},1,'LOCAL_TEMPLATE',{q(sha('live-report-'+str(oid)))},'演示日报：请持续关注饮水。','','','PUBLISHED',1,@staff_admin,{stamp},NULL);",
                f"INSERT INTO pn_report_publication(order_id,business_date,report_id) SELECT {oid},{day},id FROM pn_daily_report WHERE order_id={oid} AND business_date={day} AND revision=1;",
            ])
            external = 'room-a' if oid == 201 else 'room-b'
            for metric, value, unit in [('temperature', 24 if oid == 201 else 25, 'C'), ('humidity', 55 if oid == 201 else 60, '%')]:
                rows.append(f"INSERT INTO pn_telemetry(device_id,event_id,metric,sample_at,received_at,reading_value,unit,source) SELECT id,{q('live-'+str(oid)+'-'+metric)},{q(metric)},{stamp},{stamp},{value},{q(unit)},'SIMULATED' FROM pn_device WHERE external_id={q(external)} AND source='SIMULATED';")
        elif status == 'CHECKED_OUT':
            rows.append(f"UPDATE pn_slot SET live_state='CLEANING',cleaning_order_id={oid} WHERE id={slot};")
    rows.append(f"INSERT INTO pn_order_review(order_id,owner_id,rating,comment,created_at) VALUES (101,@owner_1,5,'照护细心，感谢。',{stamp});")
    return rows


def main():
    parser = argparse.ArgumentParser(description="生成演示库业务数据 SQL")
    parser.add_argument("--out", help="输出 SQL 文件路径（默认写入系统临时目录）")
    args = parser.parse_args()
    out = Path(args.out) if args.out else Path(tempfile.gettempdir()) / "petnest-business-data.sql"
    out.parent.mkdir(parents=True, exist_ok=True)
    statements, stats = build_sql()
    out.write_text("\n".join(statements) + "\n", encoding="utf-8")
    print(f"generated {stats['statements']} statements, tasks={stats['tasks']}, media={stats['media']}, reports={stats['reports']} -> {out}")


if __name__ == "__main__":
    main()

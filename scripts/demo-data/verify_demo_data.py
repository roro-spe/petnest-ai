#!/usr/bin/env python3
"""演示环境数据与关键业务回归校验（只读，不写入数据）。

校验项：
1. 全部订单均已计价（priced / PRICED），逐夜价格快照与账单金额一致；历史已离店订单 101-106 已收款；
2. 全部活跃宠物的健康档案字段完整，疫苗/驱虫记录齐全（看板无 MISSING）；
3. 历史照护记录、照片、已发布日报、本地评估与跨主人隔离仍然正常。

用法：
  python verify_demo_data.py --admin-url http://127.0.0.1:28083 --owner-url http://127.0.0.1:28084
  python verify_demo_data.py --admin-url http://127.0.0.1:18080 --owner-url http://127.0.0.1:18080
"""
import argparse
import http.client
import json
import urllib.parse
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo


class Client:
    def __init__(self, base_url):
        parsed = urllib.parse.urlsplit(base_url.rstrip("/"))
        self.scheme = parsed.scheme or "http"
        self.host = parsed.hostname or "127.0.0.1"
        self.port = parsed.port or (443 if self.scheme == "https" else 80)
        self.prefix = parsed.path.rstrip("/")

    def call(self, method, path, body=None, token=None, headers=None):
        conn_cls = http.client.HTTPSConnection if self.scheme == "https" else http.client.HTTPConnection
        conn = conn_cls(self.host, self.port, timeout=60)
        data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
        h = {"Content-Type": "application/json; charset=utf-8"}
        if token:
            h["Authorization"] = "Bearer " + token
        if headers:
            h.update(headers)
        try:
            conn.request(method, self.prefix + path, body=data, headers=h)
            res = conn.getresponse()
            raw = res.read()
            content_type = res.getheader("Content-Type") or ""
            status = res.status
        finally:
            conn.close()
        if "json" in content_type:
            text = raw.decode("utf-8", "replace")
            return status, (json.loads(text) if text else None)
        return status, raw

    def expect(self, status, method, path, body=None, token=None, headers=None):
        actual, data = self.call(method, path, body=body, token=token, headers=headers)
        if actual != status:
            sample = data if isinstance(data, (bytes, bytearray)) else json.dumps(data, ensure_ascii=False)[:500]
            raise AssertionError(f"{method} {path} -> HTTP {actual}, expected {status}: {sample}")
        return data


def login(client, path, username, password):
    data = client.expect(200, "POST", path, {"username": username, "password": password})
    return data["token"]


def page_items(client, token, path):
    items, page = [], 1
    sep = "&" if "?" in path else "?"
    while True:
        data = client.expect(200, "GET", f"{path}{sep}page={page}&size=50", token=token)
        batch = data.get("items") or []
        items.extend(batch)
        if not batch or len(items) >= data.get("total", len(items)):
            break
        page += 1
    return items


def verify_orders(admin, admin_token):
    orders = page_items(admin, admin_token, "/api/v1/staff/orders")
    ids = {str(o["id"]) for o in orders}
    missing_seed = {str(i) for i in range(101, 113)} - ids
    assert not missing_seed, f"演示订单缺失: {sorted(missing_seed)}"
    by_id = {str(o["id"]): o for o in orders}
    checked = 0
    for order in orders:
        oid = str(order["id"])
        assert order.get("priced") is True, f"订单 {oid} 未计价: {order.get('totalCents')}"
        assert order.get("totalCents", 0) > 0, f"订单 {oid} 总额为 0"
        bill = admin.expect(200, "GET", f"/api/v1/staff/orders/{oid}/bill", token=admin_token)
        assert bill.get("pricingStatus") == "PRICED", f"订单 {oid} 账单未计价: {bill.get('pricingStatus')}"
        assert bill.get("priced") is True, f"订单 {oid} priced=false"
        nightly = bill.get("nightly") or []
        assert len(nightly) == bill.get("nights"), f"订单 {oid} 逐夜快照数 {len(nightly)} != 晚数 {bill.get('nights')}"
        assert all(int(n.get("priceCents", 0)) > 0 for n in nightly), f"订单 {oid} 存在非正价格夜"
        assert sum(int(n["priceCents"]) for n in nightly) == bill.get("roomFeeCents"), f"订单 {oid} 房费与逐夜合计不一致"
        assert bill.get("roomFeeCents", 0) + bill.get("serviceFeeCents", 0) == bill.get("totalCents"), f"订单 {oid} 总额拆分不一致"
        checked += 1

    # 历史已离店订单：逐夜快照 3 晚 * 12800、模拟收款已结清。
    for oid in range(101, 107):
        bill = admin.expect(200, "GET", f"/api/v1/staff/orders/{oid}/bill", token=admin_token)
        assert bill.get("paymentStatus") == "PAID", f"历史订单 {oid} 未标记已收款: {bill.get('paymentStatus')}"
        assert bill.get("outstandingCents") == 0, f"历史订单 {oid} 仍有待收金额"
    bill_101 = admin.expect(200, "GET", "/api/v1/staff/orders/101/bill", token=admin_token)
    assert bill_101.get("totalCents") == 38400 and bill_101.get("nights") == 3, f"订单 101 金额异常: {bill_101.get('totalCents')}"
    assert all(n.get("priceCents") == 12800 for n in bill_101.get("nightly", [])), "订单 101 逐夜价格不是基础价 12800"
    bill_112 = admin.expect(200, "GET", "/api/v1/staff/orders/112/bill", token=admin_token)
    assert bill_112.get("status") == "CANCELLED" and bill_112.get("outstandingCents") == 0, "取消订单 112 待收应为 0"
    return {
        "orders": len(orders),
        "billsChecked": checked,
        "historyPaidOrders": [101, 102, 103, 104, 105, 106],
        "order101TotalCents": bill_101.get("totalCents"),
        "order112Status": bill_112.get("status"),
    }


def verify_health(admin, admin_token, owner, owner_tokens):
    overview = admin.expect(200, "GET", "/api/v1/staff/health/overview?windowDays=30&page=1&size=50", token=admin_token)
    summary = overview.get("summary") or {}
    assert summary.get("missing") == 0, f"健康看板仍有缺失: {summary}"

    pets = {}
    for token in owner_tokens.values():
        for pet in page_items(owner, token, "/api/v1/owner/pets"):
            pets[str(pet["id"])] = pet.get("name")
    pet_ids = sorted(pets, key=int)
    assert len(pet_ids) >= 12, f"活跃演示宠物不足: {pets}"
    required_names = {"旺财", "咪咪", "豆豆", "可乐", "汤圆", "糯米", "布丁", "雪球", "芝麻", "阿福", "花卷", "团子"}
    missing_names = required_names - set(pets.values())
    assert not missing_names, f"缺少演示宠物: {sorted(missing_names)}; 当前 {sorted(str(n) for n in pets.values())}"

    complete = 0
    for pet_id in pet_ids:
        view = admin.expect(200, "GET", f"/api/v1/staff/pets/{pet_id}/health", token=admin_token)
        assert view.get("missingFields") == [], f"宠物 {pet_id} 健康档案字段缺失: {view.get('missingFields')}"
        status = view.get("status") or {}
        assert status.get("vaccine") != "MISSING", f"宠物 {pet_id} 缺少疫苗记录"
        assert status.get("deworming") != "MISSING", f"宠物 {pet_id} 缺少驱虫记录"
        types = {r.get("recordType") for r in view.get("records", [])}
        assert {"VACCINE", "DEWORM"} <= types, f"宠物 {pet_id} 记录类型不完整: {types}"
        assert (view.get("emergencyContactPhone") or "").strip(), f"宠物 {pet_id} 缺少紧急联系电话"
        complete += 1
    return {"activePets": len(pet_ids), "completeHealthPets": complete, "petIds": pet_ids, "overviewSummary": summary}


def verify_history_and_scope(admin, admin_token, owner, owner_tokens):
    care = admin.expect(200, "GET", "/api/v1/staff/orders/101/care?date=2026-11-03", token=admin_token)
    assert len(care) == 2, f"历史照护记录数量异常: {len(care)}"
    media_id = care[0]["media_id"]
    media = admin.call("GET", f"/api/v1/staff/media/{media_id}", token=admin_token)
    assert media[0] == 200 and len(media[1]) > 0, f"历史照护照片不可读取: HTTP {media[0]}"

    reports = admin.expect(200, "GET", "/api/v1/staff/orders/101/reports?date=2026-11-03", token=admin_token)
    assert reports and reports[0].get("source") == "LOCAL_TEMPLATE" and reports[0].get("status") == "PUBLISHED", \
        f"历史日报异常: {reports}"

    assessments = admin.expect(200, "GET", "/api/v1/staff/orders/107/assessments", token=admin_token)
    assert assessments and assessments[0].get("source") == "LOCAL_RULES", f"101 订单评估数据异常: {assessments}"

    owner_reports = owner.expect(200, "GET", "/api/v1/owner/orders/101/reports?date=2026-11-03", token=owner_tokens["user"])
    assert owner_reports and owner_reports[0].get("summary"), "主人端无法查看已发布日报"
    denied_status, _ = owner.call("GET", "/api/v1/owner/orders/103/reports?date=2026-11-19", token=owner_tokens["user"])
    assert denied_status in (403, 404), f"跨主人订单隔离失效: HTTP {denied_status}"

    incidents = admin.expect(200, "GET", "/api/v1/staff/care/incidents?page=1&size=50", token=admin_token)
    assert "items" in incidents and "total" in incidents, "异常照护列表接口异常"
    return {"careRecords": len(care), "mediaBytes": len(media[1]), "reportSource": reports[0].get("source"),
            "assessmentSource": assessments[0].get("source"), "crossOwnerStatus": denied_status,
            "incidentTotal": incidents.get("total")}


def verify_live_scenario(admin, admin_token, owner, owner_tokens, today=None):
    day = today or datetime.now(ZoneInfo('Asia/Shanghai')).date()
    date = day.isoformat()
    for oid, username, expected in ((201, 'user2', 24), (202, 'user3', 25)):
        order = admin.expect(200, 'GET', f'/api/v1/staff/orders/{oid}', token=admin_token)
        assert order.get('status') == 'CHECKED_IN', f'订单 {oid} 不在住'
        tasks = admin.expect(200, 'GET', f'/api/v1/staff/tasks?date={date}&orderId={oid}', token=admin_token)
        assert any(task.get('status') == 'PENDING' for task in tasks), f'订单 {oid} 缺少待打卡任务'
        reports = owner.expect(200, 'GET', f'/api/v1/owner/orders/{oid}/reports?date={date}', token=owner_tokens[username])
        assert reports and reports[0].get('status') == 'PUBLISHED', f'订单 {oid} 缺少已发布日报'
        summary = reports[0].get('environmentSummary') or {}
        assert summary.get('hasData') and summary.get('sampleCount', 0) >= 2, f'订单 {oid} 缺少环境摘要: {summary}'
        assert float(summary['avgTemperature']) == expected, f'订单 {oid} 温度不匹配'
        denied, _ = owner.call('GET', f'/api/v1/owner/orders/{oid}/reports?date={date}', token=owner_tokens['user'])
        assert denied == 404, f'订单 {oid} 跨主人隔离失败: {denied}'
        start = datetime.combine(day, datetime.min.time(), ZoneInfo('Asia/Shanghai')).isoformat()
        end = datetime.combine(day + timedelta(days=1), datetime.min.time(), ZoneInfo('Asia/Shanghai')).isoformat()
        query = urllib.parse.urlencode({'metric': 'temperature', 'from': start, 'to': end})
        trend = owner.expect(200, 'GET', f'/api/v1/owner/orders/{oid}/environment?{query}', token=owner_tokens[username])
        assert trend.get('points') and all(float(p['value']) == expected for p in trend['points']), f'订单 {oid} 趋势隔离失败'
    pending = admin.expect(200, 'GET', '/api/v1/staff/orders/203', token=admin_token)
    assert pending.get('status') == 'RESERVED' and (pending.get('petHealthSummary') or {}).get('status') == 'EXPIRED', '待入住订单或健康提醒异常'
    slots = {s['code']: s for s in admin.expect(200, 'GET', '/api/v1/staff/inventory/slots', token=admin_token)}
    assert slots['A02'].get('liveState') == 'READY', '待入住房位未就绪'
    assert slots['B02'].get('liveState') == 'CLEANING', '离店房位未进入清洁状态'
    assert all((slots[code].get('environment') or {}).get('deviceBound') for code in ('A01', 'B01')), '在住房位未绑定设备'
    dashboard = admin.expect(200, 'GET', f'/api/v1/staff/dashboard?from={date}&to={date}', token=admin_token)
    assert any(str(r.get('orderId')) == '101' for r in (dashboard.get('reviews') or {}).get('recent', [])), '工作台缺少演示评价'
    return {'checkedIn': [201, 202], 'pending': 203, 'cleaning': 204, 'reviewOrder': 101}


def main():
    parser = argparse.ArgumentParser(description="演示环境数据与关键业务回归校验（只读）")
    parser.add_argument("--admin-url", default="http://127.0.0.1:28083", help="管理端入口（或后端直连地址）")
    parser.add_argument("--owner-url", default="http://127.0.0.1:28084", help="主人端入口（或后端直连地址）")
    args = parser.parse_args()

    admin = Client(args.admin_url)
    owner = Client(args.owner_url)
    admin_token = login(admin, "/api/v1/auth/staff/login", "admin", "admin123")
    owner_tokens = {name: login(owner, "/api/v1/auth/demo/owner", name, "user123")
                    for name in ("user", "user2", "user3", "user4", "user5")}

    out = {
        "orders": verify_orders(admin, admin_token),
        "health": verify_health(admin, admin_token, owner, owner_tokens),
        "history": verify_history_and_scope(admin, admin_token, owner, owner_tokens),
        "live": verify_live_scenario(admin, admin_token, owner, owner_tokens),
    }
    print(json.dumps(out, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()

#!/usr/bin/env node
// Seed-DemoScenario.mjs
// Optional demo scenario seed for PetNest (O5) + rich demo dataset (2026-12-18).
// Safe to run repeatedly: every step inspects existing state first and reuses/skips it.
//
// Base scenario (always, public HTTP API only):
//   1. Room R3 ("C 区") under existing room type STANDARD with slots C01 / C02.
//   2. C01 + 旺财 completed stay: create -> check-in -> manual daily report -> publish -> check-out
//      (C01 is left in CLEANING so the workspace shows a pending cleaning task).
//   3. C02 + 咪咪 RESERVED order for tomorrow .. tomorrow+2 (never checked in).
//   4. One unacknowledged OPEN high-temperature alert on the A01 simulated device.
//
// Rich scenario (default on; set PETNEST_DEMO_RICH=0 to skip):
//   * Inventory: room type SMALL (RABBIT) room R4 "D 区 · 小宠房" slots D01 / D02 + disabled D03;
//     room type CAT (CAT) room R5 "E 区 · 猫咪房" slots E01 / E02.
//   * 3 more seeded owners (user3 / user4 / user5, created by DemoSeed with password user123)
//     are visible in 店端「主人与宠物」and can own pets/orders; they can also log in through
//     主人端 /auth/demo/owner like user / user2.
//   * 9 more pets created through POST /api/v1/staff/pets (different species / breeds / birthdays /
//     weights; 小黑 is deactivated afterwards via SQL to show an inactive archive).
//   * 10 more orders via the public API covering RESERVED / CHECKED_IN / CHECKED_OUT / CANCELLED on
//     A01 / B01 / C01 / C02 / D01 / D02 / E01 with historical and upcoming stay dates.
//   * 布丁 (user, 金毛) CHECKED_IN on A01: custom "入住当日适应照护" plan (items scheduled at the
//     next-next minute so they are due right after check-in), two care records completed with photos
//     (procedural PNG illustration + project asset boarding-dog.jpg), a published LOCAL_TEMPLATE daily
//     report and a pending MANUAL draft. Care photos are demo illustrations, not real records.
//   * 豆豆 (user2, 柯基) CHECKED_IN on B01 with the default plan (每日基础照护) and a DRAFT
//     LOCAL_TEMPLATE daily report left for review.
//   * Alerts: B01 temperature-high acknowledged + CLOSED(RECOVERED); another temperature-high CLOSED
//     without acknowledgement; D 区 new simulated device room-d humidity-high acknowledged +
//     CLOSED(RECOVERED). A01 keeps its unacknowledged OPEN alert from the base scenario.
//
// Notes:
// - StayService only allows check-in when arrival <= today < departure (and check-in time is always
//   "now"), so historical stays still depart after today.
// - TASK_NOT_DUE: a care task can only be completed once scheduled_at <= now, and check-in only
//   generates tasks scheduled at/after the check-in instant. The rich scenario therefore creates a
//   demo plan whose items are scheduled at floor(now)+2min and completes them when due (the rest of
//   the seed work overlaps this short wait).
// - POST /staff/orders/{id}/reports in demo returns a LOCAL_TEMPLATE draft built from local facts.
// - The simulated device stays on highTemperature: switching back to normal reports 24.0 C,
//   which is <= the 28.0 C threshold and would auto-close the OPEN alert as RECOVERED.
// - Alert triggering uses the demo-only telemetry injection endpoint with scenario control so the
//   OPEN / ACK / CLOSED cycle is deterministic (no dependency on the 20 s simulator tick).
//
// Environment:
//   PETNEST_API_BASE      backend base url (default http://127.0.0.1:18892)
//   PETNEST_DEMO_STAFF    staff username (default admin)
//   PETNEST_DEMO_PASSWORD staff password (default admin123)
//   PETNEST_DEMO_RICH     "0" disables the rich scenario (default enabled)
//   PETNEST_MYSQL_BIN     mysql client path (default C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe)
//   PETNEST_DB_HOST / PETNEST_DB_PORT / PETNEST_DB_NAME / PETNEST_DB_USER / PETNEST_DB_PASSWORD
//                         demo database connection (defaults 127.0.0.1 / 13892 / petnest_demo / root / empty)

import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';
import { fileURLToPath } from 'node:url';

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = path.resolve(SCRIPT_DIR, '..');

const API_BASE = (process.env.PETNEST_API_BASE || 'http://127.0.0.1:18892').replace(/\/+$/, '');
const STAFF_USERNAME = process.env.PETNEST_DEMO_STAFF || 'admin';
const STAFF_PASSWORD = process.env.PETNEST_DEMO_PASSWORD || 'admin123';
const RICH = process.env.PETNEST_DEMO_RICH !== '0';

const DB_HOST = process.env.PETNEST_DB_HOST || '127.0.0.1';
const DB_PORT = process.env.PETNEST_DB_PORT || '13892';
const DB_NAME = process.env.PETNEST_DB_NAME || 'petnest_demo';
const DB_USER = process.env.PETNEST_DB_USER || 'root';
const DB_PASSWORD = process.env.PETNEST_DB_PASSWORD || '';
let MYSQL_BIN = process.env.PETNEST_MYSQL_BIN || 'C:\\Program Files\\MySQL\\MySQL Server 8.0\\bin\\mysql.exe';

const ROOM_TYPE_CODE = 'STANDARD';
const ROOM_CODE = 'R3';
const ROOM_NAME = 'C 区';
const SLOT_CODES = ['C01', 'C02'];
const OWNER_PET_NAMES = { completed: '旺财', reserved: '咪咪' };
const REPORT_SUMMARY = '旺财今日已完成饮水更换与活动照护，精神与食欲良好，已完成离店交接。';
const ALERT_TIMEOUT_MS = 60000;
const ALERT_POLL_MS = 1000;

const RICH_OWNERS = [
  { username: 'user3', displayName: '林晓雨' },
  { username: 'user4', displayName: '陈嘉豪' },
  { username: 'user5', displayName: '周雅雯' }
];
const RICH_INVENTORY = [
  {
    code: 'SMALL', name: '小型宠物房', species: ['RABBIT'],
    room: { code: 'R4', name: 'D 区 · 小宠房' },
    slots: [{ code: 'D01', enabled: true }, { code: 'D02', enabled: true }, { code: 'D03', enabled: false }]
  },
  {
    code: 'CAT', name: '猫咪主题房', species: ['CAT'],
    room: { code: 'R5', name: 'E 区 · 猫咪房' },
    slots: [{ code: 'E01', enabled: true }, { code: 'E02', enabled: true }]
  }
];
const RICH_PETS = [
  { key: 'buding', owner: 'user', name: '布丁', species: 'DOG', breed: '金毛寻回犬', weightKg: 26.8, birthday: '2021-05-20',
    habits: '每日早晚各散步一次，喜欢玩飞盘', restrictions: '无食物过敏，避免剧烈运动后立即大量饮水', notes: '性格温顺亲人，喜欢安静地趴着休息' },
  { key: 'qiuqiu', owner: 'user', name: '球球', species: 'DOG', breed: '贵宾犬', weightKg: 3.6, birthday: '2023-10-09',
    habits: '喜欢被抱在怀里，会坐下和握手', restrictions: '需低盐饮食，注意耳道清洁', notes: '活泼好动，剪指甲时略紧张' },
  { key: 'zhima', owner: 'user3', name: '芝麻', species: 'CAT', breed: '暹罗猫', weightKg: 4.2, birthday: '2022-08-16',
    habits: '喜欢爬猫爬架，清晨最活跃', restrictions: '怕冷，需注意保暖', notes: '叫声响亮，适合安排在安静的房间' },
  { key: 'nuomi', owner: 'user3', name: '糯米', species: 'DOG', breed: '比熊犬', weightKg: 5.8, birthday: '2023-04-02',
    habits: '喜欢玩毛绒玩具，饭量较小', restrictions: '泪痕明显，需每日擦拭眼周', notes: '比较黏人，独处时容易吠叫' },
  { key: 'kele', owner: 'user4', name: '可乐', species: 'DOG', breed: '柴犬', weightKg: 9.6, birthday: '2020-11-03',
    habits: '喜欢叼着球跑，散步时精力旺盛', restrictions: '换毛季掉毛多，需每日梳毛', notes: '独立性强，对陌生环境需要适应时间' },
  { key: 'tuanzi', owner: 'user4', name: '团子', species: 'RABBIT', breed: '荷兰垂耳兔', weightKg: 1.6, birthday: '2024-02-10',
    habits: '爱吃提摩西草，喜欢在笼外蹦跳活动', restrictions: '不能喂食含糖零食，需无限量干草', notes: '胆小怕惊吓，需安静环境' },
  { key: 'yuanbao', owner: 'user5', name: '元宝', species: 'DOG', breed: '法国斗牛犬', weightKg: 12.4, birthday: '2021-01-28',
    habits: '怕热，早晚凉快时散步', restrictions: '短鼻犬，运动后需注意呼吸与散热', notes: '睡觉打呼噜，喜欢趴在地板上' },
  { key: 'xueqiu', owner: 'user5', name: '雪球', species: 'CAT', breed: '美国短毛猫', weightKg: 5.1, birthday: '2023-09-14',
    habits: '喜欢逗猫棒和纸箱', restrictions: '肠胃敏感，换粮需循序渐进', notes: '亲人，会主动蹭人' },
  { key: 'xiaohei', owner: 'user5', name: '小黑', species: 'DOG', breed: '中华田园犬', weightKg: 16.0, birthday: '2019-06-01',
    habits: '每天遛弯两次', restrictions: '无特殊忌口', notes: '已送养，档案停用（演示停用数据）' }
];
const RICH_TEXTS = {
  zhima: '芝麻在住期间精神良好，饮食与饮水正常，已完成日常照护与离店交接。',
  kele: '可乐在住期间食欲良好，每日两次活动与梳毛，状态稳定，已与主人完成离店交接。',
  buding: '布丁入住后适应良好：已按计划完成入住喂食与活动陪伴，饮水约 80ml，进食正常，午后在垫子上休息放松，精神状态良好，未见异常。',
  budingManual: '【人工填写待审核】布丁今日表现平稳，晚间需继续观察饮水量与排尿情况；明日计划增加一次户外散步。'
};

const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
const log = (...args) => console.log('[seed]', ...args);

const SHANGHAI_OFFSET_MS = 8 * 3600 * 1000;
function shanghaiDate(value = new Date()) {
  const date = value instanceof Date ? value : new Date(value);
  return new Date(date.getTime() + SHANGHAI_OFFSET_MS).toISOString().slice(0, 10);
}
function addDays(ymd, days) {
  const [y, m, d] = ymd.split('-').map(Number);
  return new Date(Date.UTC(y, m - 1, d + days)).toISOString().slice(0, 10);
}
function seedKey(suffix) {
  const key = ('seed-scenario-' + suffix).replace(/[^A-Za-z0-9._-]/g, '-');
  if (key.length > 128) throw new Error('idempotency key too long: ' + key);
  return key;
}
function toIso(value) {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? String(value) : date.toISOString();
}

async function rawRequest(method, path, { token, key, body } = {}) {
  const headers = { Accept: 'application/json' };
  if (token) headers.Authorization = 'Bearer ' + token;
  if (key) headers['Idempotency-Key'] = key;
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  const res = await fetch(API_BASE + path, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body)
  });
  const text = await res.text();
  let json = null;
  if (text) {
    try { json = JSON.parse(text); } catch { json = null; }
  }
  return { status: res.status, json, text };
}

async function api(method, path, opts = {}, { expect = [200], label } = {}) {
  const res = await rawRequest(method, path, opts);
  if (!expect.includes(res.status)) {
    throw new Error(`${label || method + ' ' + path} failed: HTTP ${res.status} ${(res.text || '').slice(0, 500)}`);
  }
  return res.json;
}

async function login() {
  let lastError = null;
  for (let attempt = 1; attempt <= 15; attempt++) {
    try {
      const res = await rawRequest('POST', '/api/v1/auth/staff/login', {
        body: { username: STAFF_USERNAME, password: STAFF_PASSWORD }
      });
      if (res.status === 200 && res.json && res.json.token) return res.json.token;
      lastError = new Error(`staff login failed: HTTP ${res.status} ${(res.text || '').slice(0, 200)}`);
    } catch (error) {
      lastError = error;
    }
    await sleep(1000);
  }
  throw lastError || new Error('staff login failed');
}

async function listAllOrders(token) {
  const items = [];
  for (let page = 1; page <= 20; page++) {
    const body = await api('GET', `/api/v1/staff/orders?page=${page}&size=50`, { token }, { label: 'list orders' });
    const pageItems = Array.isArray(body.items) ? body.items : [];
    items.push(...pageItems);
    if (pageItems.length < 50 || items.length >= Number(body.total)) break;
  }
  return items;
}

async function ensureInventory(token) {
  const roomTypes = await api('GET', '/api/v1/staff/inventory/room-types', { token }, { label: 'list room types' });
  const roomType = roomTypes.find(item => item.code === ROOM_TYPE_CODE);
  if (!roomType) throw new Error(`room type ${ROOM_TYPE_CODE} not found`);

  let rooms = await api('GET', '/api/v1/staff/inventory/rooms', { token }, { label: 'list rooms' });
  let room = rooms.find(item => item.code === ROOM_CODE);
  if (room) {
    log(`room ${ROOM_CODE} already exists id=${room.id} name=${room.name}`);
  } else {
    const created = await api('POST', '/api/v1/staff/inventory/rooms', {
      token,
      body: { code: ROOM_CODE, name: ROOM_NAME, active: true, roomTypeId: Number(roomType.id) }
    }, { expect: [201], label: 'create room' });
    room = { id: String(created.id), code: ROOM_CODE, name: ROOM_NAME, roomTypeId: String(roomType.id) };
    log(`room ${ROOM_CODE} created id=${room.id} name=${ROOM_NAME} roomTypeId=${roomType.id}`);
  }

  const slots = await api('GET', '/api/v1/staff/inventory/slots', { token }, { label: 'list slots' });
  const result = {};
  for (const code of SLOT_CODES) {
    let slot = slots.find(item => item.code === code);
    if (slot) {
      log(`slot ${code} already exists id=${slot.id} roomId=${slot.roomId} enabled=${slot.enabled} liveState=${slot.liveState}`);
      if (String(slot.roomId) !== String(room.id)) {
        log(`WARN slot ${code} belongs to room ${slot.roomId} instead of ${room.id}; reusing existing slot`);
      }
    } else {
      const created = await api('POST', '/api/v1/staff/inventory/slots', {
        token,
        body: { code, enabled: true, roomId: Number(room.id) }
      }, { expect: [201], label: `create slot ${code}` });
      slot = { id: String(created.id), code, roomId: String(room.id), enabled: true, liveState: 'READY' };
      log(`slot ${code} created id=${slot.id} roomId=${room.id} enabled=true`);
    }
    result[code] = slot;
  }
  return { roomType, room, slots: result };
}

async function findDemoOwnerAndPets(token) {
  const owners = await api('GET', '/api/v1/staff/owners?keyword=user', { token }, { label: 'search owner user' });
  const items = Array.isArray(owners.items) ? owners.items : [];
  const owner = items.find(item => item.displayName === '主人') || items[0];
  if (!owner) throw new Error('owner user not found in staff owner directory');
  log(`owner resolved id=${owner.id} displayName=${owner.displayName}`);

  async function petByName(name) {
    const page = await api('GET', `/api/v1/staff/pets?ownerId=${owner.id}&name=${encodeURIComponent(name)}`, { token }, { label: `find pet ${name}` });
    const pet = (page.items || []).find(item => item.name === name);
    if (!pet) throw new Error(`pet ${name} not found for owner ${owner.id}`);
    log(`pet resolved name=${pet.name} id=${pet.id} species=${pet.species}`);
    return pet;
  }
  return { owner, wangcai: await petByName(OWNER_PET_NAMES.completed), mimi: await petByName(OWNER_PET_NAMES.reserved) };
}

async function ensurePublishedReport(token, order) {
  const reportDate = shanghaiDate(new Date(order.checkInAt));
  const path = `/api/v1/staff/orders/${order.id}/reports?date=${reportDate}`;
  const latestDraft = reports => reports
    .filter(r => r.status === 'DRAFT')
    .sort((a, b) => (Number(b.revision) || 0) - (Number(a.revision) || 0))[0];

  let reports = await api('GET', path, { token }, { label: 'list reports' });
  const existing = reports.find(r => r.status === 'PUBLISHED');
  if (existing) {
    log(`report already PUBLISHED id=${existing.id} orderId=${order.id} date=${reportDate} revision=${existing.revision}`);
    return existing;
  }

  let draft = latestDraft(reports);
  if (!draft) {
    const created = await api('POST', `/api/v1/staff/orders/${order.id}/reports/manual`, {
      token,
      key: seedKey(`report-manual-${order.id}-${reportDate}`),
      body: { date: reportDate, summary: REPORT_SUMMARY }
    }, { label: 'create manual report draft' });
    log(`manual report draft created id=${created.id} orderId=${order.id} date=${reportDate}`);
    reports = await api('GET', path, { token }, { label: 'list reports after draft' });
    draft = reports.find(r => String(r.id) === String(created.id)) || latestDraft(reports);
  } else {
    log(`reusing existing DRAFT report id=${draft.id} revision=${draft.revision} version=${draft.version}`);
  }
  if (!draft) throw new Error(`no DRAFT report available for order ${order.id} date ${reportDate}`);

  for (let attempt = 1; attempt <= 3; attempt++) {
    const res = await rawRequest('POST', `/api/v1/staff/reports/${draft.id}/publish`, {
      token,
      key: seedKey(`report-publish-${draft.id}-v${draft.version}`),
      body: { version: Number(draft.version), summary: REPORT_SUMMARY }
    });
    if (res.status === 200) {
      reports = await api('GET', path, { token }, { label: 'list reports after publish' });
      const published = reports.find(r => r.status === 'PUBLISHED');
      if (!published) throw new Error(`report ${draft.id} publish returned 200 but no PUBLISHED row found`);
      log(`report published id=${published.id} orderId=${order.id} date=${reportDate} revision=${published.revision} status=${published.status}`);
      return published;
    }
    reports = await api('GET', path, { token }, { label: 'list reports after publish conflict' });
    const published = reports.find(r => r.status === 'PUBLISHED');
    if (published) {
      log(`report already PUBLISHED id=${published.id} orderId=${order.id} date=${reportDate}`);
      return published;
    }
    if (res.status === 409) {
      const nextDraft = latestDraft(reports);
      if (nextDraft) {
        log(`publish conflict (${(res.text || '').slice(0, 120)}), retrying with draft id=${nextDraft.id} version=${nextDraft.version}`);
        draft = nextDraft;
        continue;
      }
    }
    throw new Error(`publish report ${draft.id} failed: HTTP ${res.status} ${(res.text || '').slice(0, 500)}`);
  }
  throw new Error(`publish report failed after retries for order ${order.id}`);
}

async function ensureCompletedOrder(token, owner, pet, slot) {
  const today = shanghaiDate();
  const arrival = addDays(today, -5);
  // Backend requires today < departure for check-in, so depart tomorrow instead of today-3.
  const departure = addDays(today, 1);

  let orders = await listAllOrders(token);
  const candidates = orders
    .filter(o => o.slotCode === 'C01' && o.petName === OWNER_PET_NAMES.completed && o.status !== 'CANCELLED')
    .sort((a, b) => Number(b.id) - Number(a.id));
  let order = candidates.find(o => o.status === 'CHECKED_OUT')
    || candidates.find(o => o.status === 'CHECKED_IN')
    || candidates.find(o => o.status === 'RESERVED');

  if (order) {
    log(`order C01/${OWNER_PET_NAMES.completed} already exists id=${order.id} status=${order.status} arrival=${order.arrival} departure=${order.departure}`);
  } else {
    const key = seedKey(`order-c01-wangcai-${arrival}-${departure}`);
    log(`creating order C01/${OWNER_PET_NAMES.completed} arrival=${arrival} departure=${departure} key=${key}`);
    order = await api('POST', '/api/v1/staff/orders', {
      token,
      key,
      body: { ownerId: String(owner.id), petId: String(pet.id), slotId: String(slot.id), arrival, departure }
    }, { expect: [201], label: 'create C01 order' });
    log(`order created id=${order.id} orderNo=${order.orderNo} status=${order.status} version=${order.version}`);
  }

  if (order.status === 'RESERVED') {
    const key = seedKey(`checkin-${order.id}-v${order.version}`);
    log(`checking in order id=${order.id} key=${key}`);
    await api('POST', `/api/v1/staff/orders/${order.id}/check-in`, {
      token,
      key,
      body: { version: Number(order.version), note: '演示场景：历史订单办理入住' }
    }, { label: 'check-in order' });
    order = await api('GET', `/api/v1/staff/orders/${order.id}`, { token }, { label: 'get order after check-in' });
    log(`order id=${order.id} status=${order.status} checkInAt=${order.checkInAt}`);
  }

  if (order.status === 'CHECKED_IN') {
    await ensurePublishedReport(token, order);
    const key = seedKey(`checkout-${order.id}-v${order.version}`);
    log(`checking out order id=${order.id} key=${key}`);
    await api('POST', `/api/v1/staff/orders/${order.id}/check-out`, {
      token,
      key,
      body: { version: Number(order.version), note: '演示场景：历史订单办理离店，保留待清洁' }
    }, { label: 'check-out order' });
    order = await api('GET', `/api/v1/staff/orders/${order.id}`, { token }, { label: 'get order after check-out' });
    log(`order id=${order.id} status=${order.status} checkOutAt=${order.checkOutAt}`);
  } else if (order.status === 'CHECKED_OUT') {
    await ensurePublishedReport(token, order);
    log(`order id=${order.id} already CHECKED_OUT; skipping check-out`);
  } else {
    log(`WARN order id=${order.id} has unexpected status ${order.status}`);
  }
  return order;
}

async function ensureReservedOrder(token, owner, pet, slot) {
  const today = shanghaiDate();
  const arrival = addDays(today, 1);
  const departure = addDays(today, 3);

  const orders = await listAllOrders(token);
  const existing = orders
    .filter(o => o.slotCode === 'C02' && o.petName === OWNER_PET_NAMES.reserved && o.status !== 'CANCELLED')
    .sort((a, b) => Number(b.id) - Number(a.id));
  const reserved = existing.find(o => o.status === 'RESERVED');
  if (reserved) {
    log(`order C02/${OWNER_PET_NAMES.reserved} already exists id=${reserved.id} status=${reserved.status} arrival=${reserved.arrival} departure=${reserved.departure}`);
    return reserved;
  }
  if (existing.length > 0) {
    log(`WARN order C02/${OWNER_PET_NAMES.reserved} exists but status=${existing[0].status} id=${existing[0].id}; skipping creation`);
    return existing[0];
  }

  const key = seedKey(`order-c02-mimi-${arrival}-${departure}`);
  log(`creating order C02/${OWNER_PET_NAMES.reserved} arrival=${arrival} departure=${departure} key=${key}`);
  const created = await api('POST', '/api/v1/staff/orders', {
    token,
    key,
    body: { ownerId: String(owner.id), petId: String(pet.id), slotId: String(slot.id), arrival, departure }
  }, { expect: [201], label: 'create C02 order' });
  log(`order created id=${created.id} orderNo=${created.orderNo} status=${created.status} arrival=${created.arrival} departure=${created.departure}`);
  return created;
}

async function ensureOpenAlert(token) {
  const listing = await api('GET', '/api/v1/staff/devices', { token }, { label: 'list devices' });
  if (listing.mode !== 'demo') {
    log(`WARN devices mode=${listing.mode}; skipping demo alert scenario (demo only)`);
    return { demo: false, skipped: true, open: [] };
  }
  const devices = Array.isArray(listing.devices) ? listing.devices : [];
  const device = devices.find(d => d.externalId === 'room-a')
    || devices.find(d => d.source === 'SIMULATED' && d.name.includes('A01'))
    || devices.find(d => d.source === 'SIMULATED');
  if (!device) {
    log('WARN no simulated device found; skipping alert scenario');
    return { demo: true, skipped: true, open: [] };
  }

  const openPath = `/api/v1/staff/alerts?state=OPEN&deviceId=${device.id}&page=1&size=50`;
  const readOpen = async () => {
    const page = await api('GET', openPath, { token }, { label: 'list OPEN alerts' });
    return (page.items || []).filter(item => item.state === 'OPEN');
  };

  let open = await readOpen();
  if (open.length > 0) {
    const alert = open[0];
    log(`OPEN alert already exists id=${alert.id} ruleCode=${alert.ruleCode} device=${alert.externalId} acknowledged=${alert.acknowledged}; skipping scenario switch`);
    return { demo: true, skipped: true, open, device };
  }

  const scenarioPath = '/api/v1/staff/demo/scenarios';
  log(`switching device id=${device.id} externalId=${device.externalId} scenario=highTemperature`);
  const switched = await api('POST', scenarioPath, {
    token,
    key: seedKey(`scenario-highTemperature-${device.id}-${Date.now()}`),
    body: { scenario: 'highTemperature', deviceId: device.id }
  }, { label: 'set demo scenario' });
  if (switched.scenario !== 'highTemperature' || !(switched.deviceIds || []).includes(device.id)) {
    throw new Error(`unexpected scenario response: ${JSON.stringify(switched)}`);
  }

  const deadline = Date.now() + ALERT_TIMEOUT_MS;
  while (Date.now() < deadline) {
    open = await readOpen();
    if (open.length > 0) {
      const alert = open[0];
      log(`OPEN alert created id=${alert.id} ruleCode=${alert.ruleCode} device=${alert.externalId} openedValue=${alert.openedValue} acknowledged=${alert.acknowledged}`);
      log('leaving alert unacknowledged and device on highTemperature (normal reading would auto-close it as RECOVERED)');
      return { demo: true, skipped: false, open, device };
    }
    await sleep(ALERT_POLL_MS);
  }
  throw new Error(`timeout waiting for OPEN alert on device ${device.externalId} after ${ALERT_TIMEOUT_MS}ms`);
}

// ---------------------------------------------------------------------------
// Base verification (unchanged expectations from the original O5 scenario)
// ---------------------------------------------------------------------------
async function verify(token, demoMode) {
  const orders = await api('GET', '/api/v1/staff/orders?page=1&size=50', { token }, { label: 'verify orders' });
  const items = orders.items || [];
  const checkedOut = items.find(o => o.slotCode === 'C01' && o.petName === OWNER_PET_NAMES.completed && o.status === 'CHECKED_OUT');
  const reserved = items.find(o => o.slotCode === 'C02' && o.petName === OWNER_PET_NAMES.reserved && o.status === 'RESERVED');

  let report = null;
  let reportDate = null;
  if (checkedOut && checkedOut.checkInAt) {
    reportDate = shanghaiDate(new Date(checkedOut.checkInAt));
    const list = await api('GET', `/api/v1/staff/orders/${checkedOut.id}/reports?date=${reportDate}`, { token }, { label: 'verify reports' });
    report = list.find(r => r.status === 'PUBLISHED') || null;
  }

  const slots = await api('GET', '/api/v1/staff/inventory/slots', { token }, { label: 'verify slots' });
  const c01 = slots.find(s => s.code === 'C01');
  const c02 = slots.find(s => s.code === 'C02');

  let openAlerts = [];
  if (demoMode) {
    const alerts = await api('GET', '/api/v1/staff/alerts?state=OPEN&page=1&size=50', { token }, { label: 'verify alerts' });
    openAlerts = (alerts.items || []).filter(a => a.state === 'OPEN');
  }

  log(`verify orders: total=${orders.total} checkedOutWangcai=${checkedOut ? '#' + checkedOut.id + ' ' + checkedOut.status : 'MISSING'} reservedMimi=${reserved ? '#' + reserved.id + ' ' + reserved.status : 'MISSING'}`);
  log(`verify report: ${report ? `order=#${checkedOut.id} date=${reportDate} id=${report.id} status=${report.status} revision=${report.revision}` : 'MISSING PUBLISHED REPORT'}`);
  log(`verify alerts: openCount=${openAlerts.length}${openAlerts[0] ? ` first=#${openAlerts[0].id} rule=${openAlerts[0].ruleCode} device=${openAlerts[0].externalId} acknowledged=${openAlerts[0].acknowledged}` : ''}`);
  log(`verify slots: C01=${c01 ? '#' + c01.id + ' liveState=' + c01.liveState : 'MISSING'} C02=${c02 ? '#' + c02.id + ' liveState=' + c02.liveState : 'MISSING'}`);

  const missing = [];
  if (!checkedOut) missing.push('CHECKED_OUT order for 旺财 on C01');
  if (!reserved) missing.push('RESERVED order for 咪咪 on C02');
  if (!report) missing.push('PUBLISHED daily report for 旺财');
  if (!c01) missing.push('slot C01');
  if (!c02) missing.push('slot C02');
  if (demoMode && openAlerts.length === 0) missing.push('OPEN alert');
  if (missing.length > 0) throw new Error('verification failed, missing: ' + missing.join(', '));
}

// ---------------------------------------------------------------------------
// Rich scenario helpers
// ---------------------------------------------------------------------------
function resolveMysqlBin() {
  if (MYSQL_BIN.includes('\\') || MYSQL_BIN.includes('/')) {
    if (!fs.existsSync(MYSQL_BIN)) {
      log(`WARN mysql client not found at ${MYSQL_BIN}; falling back to "mysql" on PATH`);
      MYSQL_BIN = 'mysql';
    }
  }
  return MYSQL_BIN;
}

function sqlRun(sql) {
  if (DB_NAME !== 'petnest_demo') throw new Error(`refusing SQL on non-demo database: ${DB_NAME}`);
  const args = ['--no-defaults', '--default-character-set=utf8mb4', '-h', DB_HOST, '-P', String(DB_PORT), '-u', DB_USER];
  if (DB_PASSWORD) args.push('-p' + DB_PASSWORD);
  args.push('-N', '-B', DB_NAME);
  try {
    return execFileSync(resolveMysqlBin(), args, { input: sql, encoding: 'utf8', maxBuffer: 8 * 1024 * 1024, stdio: ['pipe', 'pipe', 'pipe'] });
  } catch (error) {
    const detail = error && error.stderr ? String(error.stderr).slice(0, 500) : (error && error.message) || String(error);
    throw new Error(`mysql failed (${MYSQL_BIN} ${args.join(' ')}): ${detail}`);
  }
}

function confirmRichOwners() {
  // user3 / user4 / user5 由后端 DemoSeed 直接创建（密码 user123），此处只确认清单与种子一致。
  for (const owner of RICH_OWNERS) {
    log(`rich: owner expected from DemoSeed username=${owner.username} displayName=${owner.displayName}`);
  }
}

function ensureRichDeactivationsSql() {
  // 演示停用档案：小黑（无公开 API 可停用宠物档案，仅补充演示数据）。
  sqlRun(`
UPDATE pn_pet p JOIN pn_owner o ON o.id=p.owner_id JOIN pn_account a ON a.id=o.account_id
SET p.active=FALSE, p.version=p.version+1
WHERE a.username='user5' AND p.name='小黑' AND p.active=TRUE;
`);
}

async function resolveOwner(token, username, expectDisplayName) {
  const page = await api('GET', `/api/v1/staff/owners?keyword=${encodeURIComponent(username)}&page=1&size=20`, { token }, { label: `resolve owner ${username}` });
  const items = Array.isArray(page.items) ? page.items : [];
  const hit = items.find(item => item.displayName === expectDisplayName) || items.find(item => !expectDisplayName);
  if (!hit) throw new Error(`owner ${username} (${expectDisplayName || ''}) not found in staff owner directory`);
  log(`rich: owner resolved username=${username} id=${hit.id} displayName=${hit.displayName}`);
  return { id: String(hit.id), username, displayName: hit.displayName };
}

async function ensureRichInventory(token) {
  const result = {};
  for (const def of RICH_INVENTORY) {
    let types = await api('GET', '/api/v1/staff/inventory/room-types', { token }, { label: 'list room types' });
    let type = types.find(t => t.code === def.code);
    if (type) {
      log(`rich: room type ${def.code} already exists id=${type.id} name=${type.name}`);
    } else {
      const created = await api('POST', '/api/v1/staff/inventory/room-types', {
        token, body: { code: def.code, name: def.name, active: true, species: def.species }
      }, { expect: [201], label: `create room type ${def.code}` });
      type = { id: String(created.id), code: def.code, name: def.name };
      log(`rich: room type ${def.code} created id=${type.id} name=${def.name} species=${def.species.join('/')}`);
    }
    let rooms = await api('GET', '/api/v1/staff/inventory/rooms', { token }, { label: 'list rooms' });
    let room = rooms.find(r => r.code === def.room.code);
    if (room) {
      log(`rich: room ${def.room.code} already exists id=${room.id} name=${room.name}`);
    } else {
      const created = await api('POST', '/api/v1/staff/inventory/rooms', {
        token, body: { code: def.room.code, name: def.room.name, active: true, roomTypeId: Number(type.id) }
      }, { expect: [201], label: `create room ${def.room.code}` });
      room = { id: String(created.id), code: def.room.code, name: def.room.name, roomTypeId: String(type.id) };
      log(`rich: room ${def.room.code} created id=${room.id} name=${def.room.name} roomTypeId=${type.id}`);
    }
    const slots = await api('GET', '/api/v1/staff/inventory/slots', { token }, { label: 'list slots' });
    const slotMap = {};
    for (const s of def.slots) {
      let slot = slots.find(x => x.code === s.code);
      if (slot) {
        log(`rich: slot ${s.code} already exists id=${slot.id} enabled=${slot.enabled} liveState=${slot.liveState}`);
        if (Boolean(slot.enabled) !== s.enabled) log(`rich: WARN slot ${s.code} enabled=${slot.enabled} differs from expected ${s.enabled}`);
      } else {
        const created = await api('POST', '/api/v1/staff/inventory/slots', {
          token, body: { code: s.code, enabled: s.enabled, roomId: Number(room.id) }
        }, { expect: [201], label: `create slot ${s.code}` });
        slot = { id: String(created.id), code: s.code, roomId: String(room.id), enabled: s.enabled, liveState: 'READY' };
        log(`rich: slot ${s.code} created id=${slot.id} roomId=${room.id} enabled=${s.enabled}`);
      }
      slotMap[s.code] = slot;
    }
    result[def.code] = { type, room, slots: slotMap };
  }
  return { SMALL: result['SMALL'], CAT: result['CAT'], slots: { ...result['SMALL'].slots, ...result['CAT'].slots } };
}

async function findPetByName(token, ownerId, name) {
  const page = await api('GET', `/api/v1/staff/pets?ownerId=${ownerId}&page=1&size=50&name=${encodeURIComponent(name)}`, { token }, { label: `find pet ${name}` });
  return (page.items || []).find(p => p.name === name) || null;
}

async function ensureRichPets(token, owners) {
  const pets = {};
  for (const def of RICH_PETS) {
    const owner = owners[def.owner];
    if (!owner) throw new Error(`owner ${def.owner} missing for pet ${def.name}`);
    let pet = await findPetByName(token, owner.id, def.name);
    if (pet) {
      log(`rich: pet ${def.name} already exists id=${pet.id} owner=${owner.username} species=${pet.species}`);
    } else {
      const body = {
        ownerId: String(owner.id), name: def.name, species: def.species, breed: def.breed,
        weightKg: def.weightKg, birthday: def.birthday, habits: def.habits, restrictions: def.restrictions, notes: def.notes
      };
      const res = await rawRequest('POST', '/api/v1/staff/pets', { token, key: seedKey(`rich-pet-${def.key}`), body });
      if (res.status !== 201) throw new Error(`create pet ${def.name} failed: HTTP ${res.status} ${(res.text || '').slice(0, 300)}`);
      pet = { id: String(res.json.id), name: def.name, species: def.species, ownerId: owner.id, version: res.json.version };
      log(`rich: pet ${def.name} created id=${pet.id} owner=${owner.username} species=${def.species} breed=${def.breed} weightKg=${def.weightKg} birthday=${def.birthday}`);
    }
    pets[def.name] = pet;
  }
  // 主人二的柯基「豆豆」来自默认 DemoSeed，直接复用其档案。
  for (const extra of [{ owner: 'user2', name: '豆豆' }]) {
    const owner = owners[extra.owner];
    const pet = await findPetByName(token, owner.id, extra.name);
    if (!pet) throw new Error(`seed pet ${extra.name} (${extra.owner}) not found; expected from DemoSeed`);
    log(`rich: pet ${extra.name} reused from DemoSeed id=${pet.id} owner=${owner.username} species=${pet.species}`);
    pets[extra.name] = { id: String(pet.id), name: pet.name, species: pet.species, ownerId: owner.id };
  }
  ensureRichDeactivationsSql();
  log('rich: pet 小黑 deactivated (active=FALSE) via SQL');
  return pets;
}

async function findOrderFor(token, slotCode, petName, statuses) {
  const orders = await listAllOrders(token);
  return orders
    .filter(o => o.slotCode === slotCode && o.petName === petName && statuses.includes(o.status))
    .sort((a, b) => Number(b.id) - Number(a.id))[0] || null;
}

async function getOrder(token, id) {
  return api('GET', `/api/v1/staff/orders/${id}`, { token }, { label: `get order #${id}` });
}

async function createRichOrder(token, owner, pet, slot, arrival, departure, keySuffix) {
  const key = seedKey(`rich-order-${keySuffix}-${arrival}-${departure}`);
  log(`rich: creating order ${slot.code}/${pet.name} owner=${owner.displayName}(${owner.username}) arrival=${arrival} departure=${departure} key=${key}`);
  const created = await api('POST', '/api/v1/staff/orders', {
    token, key, body: { ownerId: String(owner.id), petId: String(pet.id), slotId: String(slot.id), arrival, departure }
  }, { expect: [201], label: `create rich order ${keySuffix}` });
  log(`rich: order created id=${created.id} orderNo=${created.orderNo} pet=${created.petName} slot=${created.slotCode} status=${created.status} version=${created.version}`);
  return created;
}

async function checkInOrder(token, order, note) {
  let fresh = await getOrder(token, order.id);
  if (fresh.status !== 'RESERVED') return fresh;
  await api('POST', `/api/v1/staff/orders/${fresh.id}/check-in`, {
    token, key: seedKey(`rich-checkin-${fresh.id}-v${fresh.version}`), body: { version: Number(fresh.version), note }
  }, { label: `check-in order #${fresh.id}` });
  fresh = await getOrder(token, fresh.id);
  log(`rich: order #${fresh.id} (${fresh.slotCode}/${fresh.petName}) checked in status=${fresh.status} checkInAt=${fresh.checkInAt}`);
  return fresh;
}

async function checkOutOrder(token, order, note) {
  let fresh = await getOrder(token, order.id);
  if (fresh.status !== 'CHECKED_IN') return fresh;
  await api('POST', `/api/v1/staff/orders/${fresh.id}/check-out`, {
    token, key: seedKey(`rich-checkout-${fresh.id}-v${fresh.version}`), body: { version: Number(fresh.version), note }
  }, { label: `check-out order #${fresh.id}` });
  fresh = await getOrder(token, fresh.id);
  log(`rich: order #${fresh.id} (${fresh.slotCode}/${fresh.petName}) checked out status=${fresh.status} checkOutAt=${fresh.checkOutAt}`);
  return fresh;
}

async function ensureSlotCleaned(token, slot, order) {
  const slots = await api('GET', '/api/v1/staff/inventory/slots', { token }, { label: 'list slots before clean' });
  const current = slots.find(s => String(s.id) === String(slot.id));
  if (!current) throw new Error(`slot ${slot.code} missing`);
  if (current.liveState === 'READY') { log(`rich: slot ${slot.code} already READY`); return; }
  if (current.liveState !== 'CLEANING') { log(`rich: WARN slot ${slot.code} liveState=${current.liveState}; skip cleaning confirmation`); return; }
  const res = await rawRequest('POST', `/api/v1/staff/slots/${slot.id}/confirm-cleaning`, {
    token,
    key: seedKey(`rich-clean-${slot.id}-${order.id}-v${current.version}`),
    body: { version: Number(current.version), previousOrderId: String(order.id), note: '演示数据：离店后清洁确认' }
  });
  if (res.status === 200) { log(`rich: slot ${slot.code} CLEANING confirmed -> READY (order #${order.id})`); return; }
  if (res.status === 409) { log(`rich: WARN confirm-cleaning slot ${slot.code} conflict ${(res.text || '').slice(0, 140)}`); return; }
  throw new Error(`confirm-cleaning slot ${slot.code} failed: HTTP ${res.status} ${(res.text || '').slice(0, 300)}`);
}

async function fetchReports(token, orderId, date) {
  return api('GET', `/api/v1/staff/orders/${orderId}/reports?date=${date}`, { token }, { label: `list reports order #${orderId}` });
}

async function ensureTemplateDraft(token, order, date) {
  const reports = await fetchReports(token, order.id, date);
  const existing = reports.filter(r => r.status === 'DRAFT').sort((a, b) => Number(b.revision) - Number(a.revision))[0]
    || reports.find(r => r.status === 'PUBLISHED');
  if (existing) {
    log(`rich: report draft already exists order=#${order.id} date=${date} id=${existing.id} revision=${existing.revision} source=${existing.source} status=${existing.status}`);
    return existing;
  }
  const created = await api('POST', `/api/v1/staff/orders/${order.id}/reports`, {
    token, key: seedKey(`rich-report-tpl-${order.id}-${date}`), body: { date }
  }, { label: `create template report draft order #${order.id}` });
  const list = await fetchReports(token, order.id, date);
  const draft = list.find(r => String(r.id) === String(created.id)) || list.sort((a, b) => Number(b.revision) - Number(a.revision))[0];
  if (!draft) throw new Error(`template report draft ${created.id} not found for order #${order.id} date ${date}`);
  log(`rich: template report draft created order=#${order.id} date=${date} id=${draft.id} revision=${draft.revision} source=${draft.source} status=${draft.status} pending=${(draft.pending_items || '').slice(0, 80) || '-'}`);
  return draft;
}

async function publishReportWithSummary(token, order, draft, date, summary) {
  let current = draft;
  for (let attempt = 1; attempt <= 4; attempt++) {
    const res = await rawRequest('POST', `/api/v1/staff/reports/${current.id}/publish`, {
      token,
      key: seedKey(`rich-report-pub-${current.id}-v${current.version}`),
      body: { version: Number(current.version), summary }
    });
    if (res.status === 200) {
      const list = await fetchReports(token, order.id, date);
      const published = list.find(r => r.status === 'PUBLISHED');
      if (!published) throw new Error(`report ${current.id} publish returned 200 but no PUBLISHED row found`);
      log(`rich: report published order=#${order.id} date=${date} id=${published.id} revision=${published.revision} source=${published.source} status=${published.status}`);
      return published;
    }
    const list = await fetchReports(token, order.id, date);
    const published = list.find(r => r.status === 'PUBLISHED');
    if (published) { log(`rich: report already PUBLISHED order=#${order.id} date=${date} id=${published.id}`); return published; }
    if (res.status === 409) {
      const nextDraft = list.filter(r => r.status === 'DRAFT').sort((a, b) => Number(b.revision) - Number(a.revision))[0];
      if (nextDraft && String(nextDraft.id) !== String(current.id)) {
        log(`rich: publish conflict (${(res.text || '').slice(0, 120)}), retrying with draft id=${nextDraft.id} version=${nextDraft.version}`);
        current = nextDraft;
        continue;
      }
    }
    throw new Error(`publish report ${current.id} failed: HTTP ${res.status} ${(res.text || '').slice(0, 400)}`);
  }
  throw new Error(`publish report failed after retries for order #${order.id}`);
}

async function ensureTemplateReportPublished(token, order, date, summary) {
  const reports = await fetchReports(token, order.id, date);
  const published = reports.find(r => r.status === 'PUBLISHED');
  if (published) {
    log(`rich: report already PUBLISHED order=#${order.id} date=${date} id=${published.id} revision=${published.revision} source=${published.source}`);
    return published;
  }
  const draft = await ensureTemplateDraft(token, order, date);
  return publishReportWithSummary(token, order, draft, date, summary);
}

async function ensureManualDraft(token, order, date, summary) {
  const reports = await fetchReports(token, order.id, date);
  const existing = reports.find(r => r.source === 'MANUAL');
  if (existing) {
    log(`rich: manual report already exists order=#${order.id} date=${date} id=${existing.id} revision=${existing.revision} status=${existing.status}`);
    return existing;
  }
  const created = await api('POST', `/api/v1/staff/orders/${order.id}/reports/manual`, {
    token, key: seedKey(`rich-report-manual-${order.id}-${date}`), body: { date, summary }
  }, { label: `create manual report draft order #${order.id}` });
  const list = await fetchReports(token, order.id, date);
  const draft = list.find(r => String(r.id) === String(created.id));
  log(`rich: manual report draft created order=#${order.id} date=${date} id=${created.id} revision=${draft ? draft.revision : '?'} source=${draft ? draft.source : 'MANUAL'} status=${draft ? draft.status : '?'}`);
  return draft || created;
}

async function ensureCheckedOutOrder(token, owner, pet, slot, { arrival, departure, summary, keySuffix }) {
  let order = await findOrderFor(token, slot.code, pet.name, ['RESERVED', 'CHECKED_IN', 'CHECKED_OUT']);
  if (order) {
    log(`rich: order ${slot.code}/${pet.name} already exists id=${order.id} status=${order.status} arrival=${order.arrival} departure=${order.departure}`);
  } else {
    order = await createRichOrder(token, owner, pet, slot, arrival, departure, keySuffix);
  }
  if (order.status === 'RESERVED') order = await checkInOrder(token, order, '演示数据：历史订单办理入住');
  if (order.status === 'CHECKED_IN') {
    const date = shanghaiDate(new Date(order.checkInAt));
    await ensureTemplateReportPublished(token, order, date, summary);
    order = await checkOutOrder(token, order, '演示数据：历史订单办理离店');
  } else if (order.status === 'CHECKED_OUT') {
    const date = shanghaiDate(new Date(order.checkInAt));
    await ensureTemplateReportPublished(token, order, date, summary);
  } else {
    log(`rich: WARN order ${slot.code}/${pet.name} id=${order.id} unexpected status ${order.status}; skipping checkout`);
    return order;
  }
  await ensureSlotCleaned(token, slot, order);
  return order;
}

async function ensureReservedOrderRich(token, owner, pet, slot, arrival, departure, keySuffix) {
  let order = await findOrderFor(token, slot.code, pet.name, ['RESERVED', 'CHECKED_IN', 'CHECKED_OUT']);
  if (order) {
    log(`rich: order ${slot.code}/${pet.name} already exists id=${order.id} status=${order.status} arrival=${order.arrival} departure=${order.departure}`);
    if (order.status !== 'RESERVED') log(`rich: WARN order ${slot.code}/${pet.name} id=${order.id} is ${order.status} instead of RESERVED`);
    return order;
  }
  order = await createRichOrder(token, owner, pet, slot, arrival, departure, keySuffix);
  return order;
}

async function ensureCancelledOrderRich(token, owner, pet, slot, arrival, departure, reason, keySuffix) {
  const orders = await listAllOrders(token);
  const existing = orders
    .filter(o => o.slotCode === slot.code && o.petName === pet.name && o.status === 'CANCELLED')
    .sort((a, b) => Number(b.id) - Number(a.id))[0];
  if (existing) {
    log(`rich: order ${slot.code}/${pet.name} already CANCELLED id=${existing.id} arrival=${existing.arrival} departure=${existing.departure}`);
    return existing;
  }
  let order = orders
    .filter(o => o.slotCode === slot.code && o.petName === pet.name && o.status === 'RESERVED')
    .sort((a, b) => Number(b.id) - Number(a.id))[0];
  if (!order) order = await createRichOrder(token, owner, pet, slot, arrival, departure, keySuffix);
  if (order.status !== 'RESERVED') {
    log(`rich: WARN order ${slot.code}/${pet.name} id=${order.id} status=${order.status}; cannot cancel`);
    return order;
  }
  const fresh = await getOrder(token, order.id);
  await api('POST', `/api/v1/staff/orders/${fresh.id}/cancel`, {
    token, key: seedKey(`rich-cancel-${fresh.id}-v${fresh.version}`), body: { version: Number(fresh.version), reason }
  }, { label: `cancel order #${fresh.id}` });
  const after = await getOrder(token, fresh.id);
  log(`rich: order #${after.id} (${after.slotCode}/${after.petName}) cancelled status=${after.status} reason=${reason}`);
  return after;
}

function nextCareTarget(today) {
  const shifted = Math.floor((Date.now() + SHANGHAI_OFFSET_MS) / 60000) * 60000 + 2 * 60000;
  const hhmm = new Date(shifted).toISOString().slice(11, 16);
  const iso = new Date(shifted - SHANGHAI_OFFSET_MS).toISOString();
  const targetDate = shanghaiDate(new Date(shifted - SHANGHAI_OFFSET_MS));
  if (targetDate !== today) throw new Error('current time is within 2 minutes of midnight; rerun the demo seed after 00:02');
  return { hhmm, iso };
}

async function ensureCustomCarePlan(token, hhmm) {
  const name = `入住当日适应照护 ${hhmm}（演示）`;
  const plans = await api('GET', '/api/v1/staff/care-plans', { token }, { label: 'list care plans' });
  const existing = (plans || []).find(p => p.name === name);
  if (existing) {
    log(`rich: care template already exists id=${existing.id} name=${name}`);
    return String(existing.id);
  }
  const created = await api('POST', '/api/v1/staff/care-plans', {
    token,
    body: {
      name,
      items: [
        { code: 'ADAPT_FEED', label: '入住喂食', time: hhmm, instruction: '少量多餐，观察进食与饮水情况' },
        { code: 'ADAPT_PLAY', label: '活动陪伴', time: hhmm, instruction: '短时互动与放松观察，记录精神状态' },
        { code: 'ADAPT_NIGHT', label: '晚间护理', time: '21:00', instruction: '晚间检查饮水、垫料与休息情况' }
      ]
    }
  }, { label: 'create custom care plan' });
  log(`rich: care template created id=${created.id} name=${name} feed/play=${hhmm} night=21:00`);
  return String(created.id);
}

async function ensureBudingCheckedIn(token, owner, pet, slot, { arrival, departure, today }) {
  let order = await findOrderFor(token, slot.code, pet.name, ['RESERVED', 'CHECKED_IN', 'CHECKED_OUT']);
  if (order) {
    log(`rich: order ${slot.code}/${pet.name} already exists id=${order.id} status=${order.status} arrival=${order.arrival} departure=${order.departure}`);
  } else {
    order = await createRichOrder(token, owner, pet, slot, arrival, departure, `${slot.code.toLowerCase()}-buding`);
  }
  if (order.status === 'RESERVED') {
    const target = nextCareTarget(today);
    const templateId = await ensureCustomCarePlan(token, target.hhmm);
    const fresh = await getOrder(token, order.id);
    await api('PUT', `/api/v1/staff/orders/${fresh.id}/care-plan`, {
      token, body: { version: Number(fresh.version), templateId: Number(templateId) }
    }, { label: 'assign custom care plan' });
    log(`rich: care template id=${templateId} (${target.hhmm}) assigned to order #${fresh.id}`);
    order = await checkInOrder(token, await getOrder(token, fresh.id), '演示数据：金毛布丁办理入住');
  }
  return order;
}

async function ensureDoudouCheckedIn(token, owner, pet, slot, { arrival, departure }) {
  let order = await findOrderFor(token, slot.code, pet.name, ['RESERVED', 'CHECKED_IN', 'CHECKED_OUT']);
  if (order) {
    log(`rich: order ${slot.code}/${pet.name} already exists id=${order.id} status=${order.status} arrival=${order.arrival} departure=${order.departure}`);
  } else {
    order = await createRichOrder(token, owner, pet, slot, arrival, departure, `${slot.code.toLowerCase()}-doudou`);
  }
  if (order.status === 'RESERVED') order = await checkInOrder(token, order, '演示数据：柯基豆豆办理入住');
  if (order.status === 'CHECKED_IN' || order.status === 'CHECKED_OUT') {
    const date = shanghaiDate(new Date(order.checkInAt));
    const draft = await ensureTemplateDraft(token, order, date);
    log(`rich: order #${order.id} (${slot.code}/${pet.name}) ${order.status}; template report draft id=${draft.id} revision=${draft.revision} status=${draft.status} source=${draft.source}`);
  }
  return order;
}

// --- Procedural demo illustrations (no external assets / libraries) -----------
const CRC_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1);
    table[n] = c >>> 0;
  }
  return table;
})();
function crc32(buf) {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) c = CRC_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}
function pngChunk(type, data) {
  const len = Buffer.alloc(4); len.writeUInt32BE(data.length);
  const t = Buffer.from(type, 'ascii');
  const crc = Buffer.alloc(4); crc.writeUInt32BE(crc32(Buffer.concat([t, data])));
  return Buffer.concat([len, t, data, crc]);
}
function encodePng(cv) {
  const { w, h, rgb } = cv;
  const stride = w * 3;
  const raw = Buffer.alloc((stride + 1) * h);
  for (let y = 0; y < h; y++) {
    raw[y * (stride + 1)] = 0;
    Buffer.from(rgb.buffer, rgb.byteOffset + y * stride, stride).copy(raw, y * (stride + 1) + 1);
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(w, 0); ihdr.writeUInt32BE(h, 4); ihdr[8] = 8; ihdr[9] = 2;
  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    pngChunk('IHDR', ihdr), pngChunk('IDAT', zlib.deflateSync(raw, { level: 9 })), pngChunk('IEND', Buffer.alloc(0))
  ]);
}
function canvas(w, h) {
  const rgb = new Uint8Array(w * h * 3);
  return {
    w, h, rgb,
    set(x, y, c) {
      if (x < 0 || y < 0 || x >= w || y >= h) return;
      const i = (y * w + x) * 3; rgb[i] = c[0]; rgb[i + 1] = c[1]; rgb[i + 2] = c[2];
    },
    rect(x0, y0, x1, y1, c) {
      for (let y = Math.max(0, y0 | 0); y < Math.min(h, y1 | 0); y++)
        for (let x = Math.max(0, x0 | 0); x < Math.min(w, x1 | 0); x++) this.set(x, y, c);
    },
    ellipse(cx, cy, rx, ry, c) {
      for (let y = Math.floor(cy - ry); y <= Math.ceil(cy + ry); y++)
        for (let x = Math.floor(cx - rx); x <= Math.ceil(cx + rx); x++) {
          const dx = (x - cx) / rx, dy = (y - cy) / ry;
          if (dx * dx + dy * dy <= 1) this.set(x, y, c);
        }
    },
    vgrad(y0, y1, top, bottom) {
      for (let y = y0; y < y1; y++) {
        const t = (y - y0) / Math.max(1, y1 - y0 - 1);
        this.rect(0, y, w, y + 1, top.map((v, i) => Math.round(v + (bottom[i] - v) * t)));
      }
    }
  };
}
function drawPaw(cv, cx, cy, s, c) {
  cv.ellipse(cx, cy, s * 0.62, s * 0.5, c);
  cv.ellipse(cx - s * 0.78, cy - s * 0.62, s * 0.26, s * 0.32, c);
  cv.ellipse(cx - s * 0.28, cy - s * 0.95, s * 0.26, s * 0.34, c);
  cv.ellipse(cx + s * 0.28, cy - s * 0.95, s * 0.26, s * 0.34, c);
  cv.ellipse(cx + s * 0.78, cy - s * 0.62, s * 0.26, s * 0.32, c);
}
function buildMealPng() {
  const cv = canvas(480, 360);
  cv.vgrad(0, 250, [252, 241, 222], [244, 224, 194]);
  cv.vgrad(250, 360, [226, 196, 156], [208, 174, 132]);
  cv.ellipse(240, 268, 190, 58, [247, 233, 209]);
  cv.ellipse(222, 262, 116, 44, [122, 84, 52]);
  cv.ellipse(222, 246, 104, 34, [158, 110, 68]);
  cv.ellipse(222, 250, 94, 27, [249, 233, 204]);
  const kibbles = [[170, 248, 11], [205, 240, 10], [240, 252, 12], [270, 242, 9], [220, 258, 10], [188, 258, 9], [255, 258, 10], [232, 236, 8], [196, 246, 8], [262, 250, 8]];
  kibbles.forEach(([x, y, r], i) => {
    cv.ellipse(x, y, r, r * 0.82, i % 2 ? [132, 88, 50] : [163, 112, 66]);
    cv.ellipse(x - r * 0.25, y - r * 0.25, r * 0.34, r * 0.26, [196, 150, 100]);
  });
  cv.ellipse(392, 300, 58, 22, [96, 128, 148]);
  cv.ellipse(392, 292, 50, 16, [150, 198, 222]);
  cv.ellipse(392, 291, 40, 11, [186, 223, 240]);
  drawPaw(cv, 70, 80, 20, [230, 205, 170]);
  drawPaw(cv, 120, 130, 14, [234, 212, 180]);
  return encodePng(cv);
}
function buildPlayPng() {
  const cv = canvas(480, 360);
  cv.vgrad(0, 220, [186, 222, 238], [224, 240, 230]);
  cv.vgrad(220, 360, [156, 199, 120], [118, 170, 92]);
  cv.ellipse(88, 70, 40, 40, [255, 228, 150]);
  cv.ellipse(300, 262, 46, 46, [232, 121, 72]);
  cv.ellipse(300, 262, 34, 10, [250, 246, 238]);
  cv.ellipse(318, 286, 14, 18, [98, 148, 78]);
  drawPaw(cv, 120, 268, 26, [110, 160, 88]);
  drawPaw(cv, 180, 300, 20, [110, 160, 88]);
  return encodePng(cv);
}
function buildCarePhotoPlans() {
  const meal = { code: 'ADAPT_FEED', note: '已喂食少量泡软粮并更换饮水，饮水约 80ml，进食正常。', filename: 'care-meal.png', contentType: 'image/png', bytes: buildMealPng() };
  const assetPath = path.join(REPO_ROOT, 'petnest-mini', 'src', 'static', 'boarding-dog.jpg');
  const play = fs.existsSync(assetPath)
    ? { code: 'ADAPT_PLAY', note: '短时互动后趴在垫子上休息，精神放松，呼吸平稳。', filename: 'care-rest.jpg', contentType: 'image/jpeg', bytes: fs.readFileSync(assetPath) }
    : { code: 'ADAPT_PLAY', note: '短时互动后趴在垫子上休息，精神放松，呼吸平稳。', filename: 'care-play.png', contentType: 'image/png', bytes: buildPlayPng() };
  return [meal, play];
}

async function uploadTaskPhoto(token, orderId, taskId, plan) {
  const form = new FormData();
  form.append('file', new Blob([plan.bytes], { type: plan.contentType }), plan.filename);
  const res = await fetch(`${API_BASE}/api/v1/staff/media?orderId=${orderId}&taskId=${taskId}`, {
    method: 'POST', headers: { Accept: 'application/json', Authorization: 'Bearer ' + token }, body: form
  });
  const text = await res.text();
  if (res.status !== 200) throw new Error(`upload media task=#${taskId} failed: HTTP ${res.status} ${(text || '').slice(0, 300)}`);
  const json = JSON.parse(text);
  if (!json.mediaId) throw new Error('upload media returned no mediaId: ' + text.slice(0, 200));
  return json.mediaId;
}

async function completeBudingCare(token, order, date) {
  const tasks = await api('GET', `/api/v1/staff/tasks?date=${date}&orderId=${order.id}`, { token }, { label: 'list care tasks' });
  const list = Array.isArray(tasks) ? tasks : [];
  log(`rich: care tasks order=#${order.id} date=${date}: ` + (list.length ? list.map(t => `${t.item_code}(${t.status}, due ${toIso(t.scheduled_at)})`).join(', ') : 'none'));
  const plans = buildCarePhotoPlans();
  for (const plan of plans) {
    const task = list.find(t => t.item_code === plan.code);
    if (!task) { log(`rich: WARN task ${plan.code} missing for order #${order.id} date ${date}`); continue; }
    if (task.status === 'DONE') { log(`rich: task ${plan.code} already DONE task=#${task.id}`); continue; }
    if (task.status !== 'PENDING' && task.status !== 'NEEDS_REVIEW') { log(`rich: task ${plan.code} status=${task.status}; skipping`); continue; }
    const dueMs = new Date(task.scheduled_at).getTime();
    const wait = dueMs + 2000 - Date.now();
    if (wait > 0) { log(`rich: waiting ${Math.ceil(wait / 1000)}s for task ${plan.code} to become due (${toIso(task.scheduled_at)})`); await sleep(wait); }
    const mediaId = await uploadTaskPhoto(token, order.id, task.id, plan);
    log(`rich: photo uploaded task=${plan.code} taskId=${task.id} mediaId=${mediaId} file=${plan.filename} type=${plan.contentType} bytes=${plan.bytes.length}`);
    const res = await api('POST', `/api/v1/staff/tasks/${task.id}/complete`, {
      token, key: seedKey(`rich-care-${task.id}`), body: { version: Number(task.version), note: plan.note, mediaId }
    }, { label: `complete task ${plan.code}` });
    log(`rich: task ${plan.code} completed task=#${task.id} order=#${res.orderId || order.id}`);
  }
}

// --- Rich alerts -------------------------------------------------------------
let injectSeq = 0;
async function staffDevices(token) {
  return api('GET', '/api/v1/staff/devices', { token }, { label: 'list devices' });
}
async function listAlertsForDevice(token, deviceId) {
  const page = await api('GET', `/api/v1/staff/alerts?deviceId=${deviceId}&page=1&size=50`, { token }, { label: 'list alerts' });
  return page.items || [];
}
async function setScenario(token, deviceId, scenario) {
  const res = await api('POST', '/api/v1/staff/demo/scenarios', {
    token, key: seedKey(`rich-scenario-${scenario}-${deviceId}-${Date.now()}`), body: { scenario, deviceId }
  }, { label: 'set scenario ' + scenario });
  if (res.scenario !== scenario || !(res.deviceIds || []).map(String).includes(String(deviceId))) {
    throw new Error(`unexpected scenario response: ${JSON.stringify(res)}`);
  }
}
async function injectTelemetry(token, device, { metric, value, unit, tag }) {
  const eventId = `seed-rich-${tag}-${Date.now()}-${++injectSeq}`;
  await api('POST', '/api/v1/staff/demo/telemetry', {
    token,
    body: { source: 'SIMULATED', deviceId: device.externalId, eventId, metric, value, unit, sampleAt: new Date().toISOString() }
  }, { label: 'inject telemetry ' + tag });
  log(`rich: telemetry injected device=${device.externalId} metric=${metric} value=${value}${unit} tag=${tag}`);
}
async function waitAlertState(token, deviceId, predicate, timeoutMs, label) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const items = await listAlertsForDevice(token, deviceId);
    const hit = items.find(predicate);
    if (hit) return hit;
    await sleep(700);
  }
  throw new Error('timeout waiting for alert: ' + label);
}

async function ensureRichDevice(token, slot) {
  let listing = await staffDevices(token);
  if (listing.mode !== 'demo') { log(`WARN devices mode=${listing.mode}; skipping rich alert scenarios`); return null; }
  let device = (listing.devices || []).find(d => d.externalId === 'room-d');
  if (!device) {
    const created = await api('POST', '/api/v1/staff/devices', {
      token, body: { externalId: 'room-d', name: 'D 区环境监测', source: 'SIMULATED' }
    }, { expect: [201], label: 'create device room-d' });
    log(`rich: device created id=${created.id} externalId=room-d name=D 区环境监测`);
    listing = await staffDevices(token);
    device = (listing.devices || []).find(d => String(d.id) === String(created.id));
  } else {
    log(`rich: device room-d already exists id=${device.id} scenario=${device.scenario}`);
  }
  if (!device) throw new Error('device room-d missing after creation');
  if (!device.binding) {
    const from = new Date(Date.now() - 120000).toISOString();
    await api('POST', `/api/v1/staff/devices/${device.id}/bindings`, {
      token, body: { targetType: 'SLOT', targetId: String(slot.id), validFrom: from, note: '演示环境：D 区小宠房监测' }
    }, { expect: [201], label: 'bind device room-d' });
    log(`rich: device id=${device.id} bound to slot ${slot.code} from=${from}`);
    listing = await staffDevices(token);
    device = (listing.devices || []).find(d => String(d.id) === String(device.id));
  } else {
    log(`rich: device room-d already bound to slot=${device.binding.targetCode || device.binding.targetId}`);
  }
  return device;
}

async function ensureRichAlert(token, device, opts) {
  const items = await listAlertsForDevice(token, device.id);
  const done = items.find(a => a.state === 'CLOSED' && a.ruleCode === opts.ruleCode && Boolean(a.acknowledged) === Boolean(opts.wantAck));
  if (done) {
    log(`rich: alert already present id=${done.id} rule=${done.ruleCode} device=${done.externalId} state=${done.state} acknowledged=${done.acknowledged} closeReason=${done.closeReason}`);
    return done;
  }
  let open = items.find(a => a.state === 'OPEN' && a.ruleCode === opts.ruleCode);
  if (!open) {
    if (opts.cooldownMs) {
      const lastClosed = items.filter(a => a.ruleCode === opts.ruleCode && a.state === 'CLOSED' && a.closedAt)
        .sort((a, b) => new Date(b.closedAt) - new Date(a.closedAt))[0];
      if (lastClosed) {
        const remain = new Date(lastClosed.closedAt).getTime() + opts.cooldownMs - Date.now();
        if (remain > 0) { log(`rich: waiting ${Math.ceil(remain / 1000)}s for alert cooldown on ${device.externalId}`); await sleep(remain); }
      }
    }
    await setScenario(token, device.id, opts.triggerScenario);
    for (const value of opts.highValues) await injectTelemetry(token, device, { metric: opts.metric, value, unit: opts.unit, tag: opts.tag + '-high' });
    open = await waitAlertState(token, device.id, a => a.state === 'OPEN' && a.ruleCode === opts.ruleCode, 25000, `${opts.ruleCode} OPEN on ${device.externalId}`);
    log(`rich: alert OPEN id=${open.id} rule=${open.ruleCode} device=${open.externalId} openedValue=${open.openedValue} acknowledged=${open.acknowledged}`);
  } else {
    log(`rich: reusing OPEN alert id=${open.id} rule=${open.ruleCode} device=${device.externalId}`);
  }
  if (opts.wantAck && !open.acknowledged) {
    open = await api('POST', `/api/v1/staff/alerts/${open.id}/ack`, {
      token, body: { version: Number(open.version), note: opts.ackNote }
    }, { label: 'ack alert #' + open.id });
    log(`rich: alert ACKNOWLEDGED id=${open.id} rule=${open.ruleCode} acknowledgedBy=${open.acknowledgedByName} acknowledgedAt=${open.acknowledgedAt}`);
  }
  await setScenario(token, device.id, opts.restoreScenario);
  await sleep(1300);
  await injectTelemetry(token, device, { metric: opts.metric, value: opts.normalValue, unit: opts.unit, tag: opts.tag + '-normal' });
  const closed = await waitAlertState(token, device.id, a => String(a.id) === String(open.id) && a.state === 'CLOSED', 25000, `${opts.ruleCode} CLOSED on ${device.externalId}`);
  log(`rich: alert CLOSED id=${closed.id} rule=${closed.ruleCode} device=${closed.externalId} closeReason=${closed.closeReason} acknowledged=${closed.acknowledged} acknowledgedBy=${closed.acknowledgedByName || '-'}`);
  return closed;
}

// --- Rich DB snapshot (row counts & key rows) --------------------------------
function dumpDbSnapshot() {
  const queries = [
    ['db accounts', `SELECT CONCAT(a.username,'|',a.account_type,'|',a.display_name,'|ownerId=',IFNULL(o.id,'-')) FROM pn_account a LEFT JOIN pn_owner o ON o.account_id=a.id ORDER BY a.id;`],
    ['db pets', `SELECT CONCAT(a.username,'|',p.name,'|',p.species,'|',IFNULL(p.breed,''),'|',IFNULL(p.weight_kg,''),'kg|',IFNULL(p.birthday,''),'|active=',p.active) FROM pn_pet p JOIN pn_owner o ON o.id=p.owner_id JOIN pn_account a ON a.id=o.account_id ORDER BY p.id;`],
    ['db orders by status', `SELECT CONCAT(status,'=',c) FROM (SELECT status, COUNT(*) c FROM pn_order GROUP BY status) t ORDER BY status;`],
    ['db orders', `SELECT CONCAT('#',o.id,'|',a.username,'|',p.name,'|',s.code,'|',o.arrival,'~',o.departure,'|',o.status,'|in=',IF(o.check_in_at IS NULL,'-',DATE_FORMAT(o.check_in_at,'%m-%d %H:%i')),'|out=',IF(o.check_out_at IS NULL,'-',DATE_FORMAT(o.check_out_at,'%m-%d %H:%i'))) FROM pn_order o JOIN pn_owner ow ON ow.id=o.owner_id JOIN pn_account a ON a.id=ow.account_id JOIN pn_pet p ON p.id=o.pet_id JOIN pn_slot s ON s.id=o.slot_id ORDER BY o.id;`],
    ['db reports', `SELECT CONCAT('#',o.id,'|',p.name,'|',r.business_date,'|rev',r.revision,'|',r.source,'|',r.status) FROM pn_daily_report r JOIN pn_order o ON o.id=r.order_id JOIN pn_pet p ON p.id=o.pet_id ORDER BY r.id;`],
    ['db care counts', `SELECT CONCAT('tasks=',(SELECT COUNT(*) FROM pn_care_task),'|records=',(SELECT COUNT(*) FROM pn_care_record),'|media=',(SELECT COUNT(*) FROM pn_care_media),'|attached_media=',(SELECT COUNT(*) FROM pn_care_media WHERE attached=TRUE),'|cleaning_records=',(SELECT COUNT(*) FROM pn_cleaning_record));`],
    ['db alerts', `SELECT CONCAT('#',e.id,'|',r.code,'|',d.external_id,'|',e.state,'|openedValue=',e.opened_value,'|ack=',IF(e.acknowledged_at IS NULL,'no','yes'),'|closeReason=',IFNULL(e.close_reason,'-')) FROM pn_alert_event e JOIN pn_alert_rule r ON r.id=e.rule_id JOIN pn_device d ON d.id=e.device_id ORDER BY e.id;`],
    ['db slots', `SELECT CONCAT(s.code,'|',IF(s.enabled,'on','off'),'|',s.live_state,'|',r.code) FROM pn_slot s JOIN pn_room r ON r.id=s.room_id ORDER BY s.id;`],
    ['db room types', `SELECT CONCAT(t.code,'|',t.name,'|',IFNULL((SELECT GROUP_CONCAT(sp.species ORDER BY sp.species) FROM pn_room_type_species sp WHERE sp.room_type_id=t.id),'-')) FROM pn_room_type t ORDER BY t.id;`],
    ['db devices', `SELECT CONCAT(d.external_id,'|',d.name,'|',d.source,'|',IF(d.enabled,'on','off'),'|',IFNULL(st.scenario,'-')) FROM pn_device d LEFT JOIN pn_device_sim_state st ON st.device_id=d.id ORDER BY d.id;`],
    ['db telemetry', `SELECT CONCAT('rows=',COUNT(*),'|temp_high=',SUM(metric='temperature' AND reading_value>28),'|hum_high=',SUM(metric='humidity' AND reading_value>80)) FROM pn_telemetry;`]
  ];
  for (const [label, sql] of queries) {
    const out = sqlRun(sql);
    const rows = out.split(/\r?\n/).map(x => x.trim()).filter(Boolean);
    log(`${label}: ${rows.length ? rows.join(' ; ') : '(empty)'}`);
  }
}

// --- Rich scenario orchestration ---------------------------------------------
async function runRichScenario(token, demoMode) {
  log('--- rich scenario start ---');
  const richInventory = await ensureRichInventory(token);
  const allSlots = await api('GET', '/api/v1/staff/inventory/slots', { token }, { label: 'list all slots' });
  for (const code of ['A01', 'B01', 'C02']) {
    const slot = allSlots.find(s => s.code === code);
    if (!slot) throw new Error(`seed slot ${code} not found; run the base seed on a fresh demo database first`);
    richInventory.slots[code] = slot;
  }
  confirmRichOwners();
  const owners = {};
  for (const [username, expectName] of [['user', '主人'], ['user2', '主人二'],
    ...RICH_OWNERS.map(o => [o.username, o.displayName])]) {
    owners[username] = await resolveOwner(token, username, expectName);
  }
  const pets = await ensureRichPets(token, owners);

  const today = shanghaiDate();
  const d = {
    today, m9: addDays(today, -9), m7: addDays(today, -7), m2: addDays(today, -2),
    p1: addDays(today, 1), p2: addDays(today, 2), p3: addDays(today, 3), p4: addDays(today, 4),
    p5: addDays(today, 5), p6: addDays(today, 6), p7: addDays(today, 7), p8: addDays(today, 8)
  };

  // A01: 芝麻 CHECKED_OUT -> clean -> 布丁 CHECKED_IN (custom care plan, tasks due in ~2 min)
  await ensureCheckedOutOrder(token, owners['user3'], pets['芝麻'], richInventory.slots.A01,
    { arrival: d.m9, departure: d.p1, summary: RICH_TEXTS.zhima, keySuffix: 'a01-zhima' });
  const buding = await ensureBudingCheckedIn(token, owners['user'], pets['布丁'], richInventory.slots.A01,
    { arrival: d.m2, departure: d.p2, today });
  await ensureReservedOrderRich(token, owners['user'], pets['球球'], richInventory.slots.A01, d.p2, d.p4, 'a01-qiuqiu');
  await ensureCancelledOrderRich(token, owners['user3'], pets['糯米'], richInventory.slots.A01, d.p5, d.p7, '主人临时出差，取消本次预订', 'a01-nuomi');

  // B01: 可乐 CHECKED_OUT -> clean -> 豆豆 CHECKED_IN (default plan, template draft left for review)
  await ensureCheckedOutOrder(token, owners['user4'], pets['可乐'], richInventory.slots.B01,
    { arrival: d.m7, departure: d.p1, summary: RICH_TEXTS.kele, keySuffix: 'b01-kele' });
  const doudou = await ensureDoudouCheckedIn(token, owners['user2'], pets['豆豆'], richInventory.slots.B01,
    { arrival: d.today, departure: d.p3 });

  // D/E rooms: RESERVED and CANCELLED
  await ensureReservedOrderRich(token, owners['user4'], pets['团子'], richInventory.slots.D01, d.p2, d.p5, 'd01-tuanzi');
  await ensureCancelledOrderRich(token, owners['user4'], pets['团子'], richInventory.slots.D02, d.p6, d.p8, '行程变更，取消二次加订', 'd02-tuanzi');
  await ensureCancelledOrderRich(token, owners['user5'], pets['元宝'], richInventory.slots.C02, d.p4, d.p6, '主人临时出差，取消预订', 'c02-yuanbao');
  await ensureReservedOrderRich(token, owners['user5'], pets['雪球'], richInventory.slots.E01, d.p2, d.p4, 'e01-xueqiu');

  // Alerts: B01 device (temperature) + new D area device (humidity); A01 keeps its OPEN alert
  let richAlertCount = 0;
  if (demoMode) {
    const listing = await staffDevices(token);
    const deviceB = (listing.devices || []).find(x => x.externalId === 'room-b')
      || (listing.devices || []).find(x => x.source === 'SIMULATED' && x.name && x.name.includes('B01'));
    if (deviceB) {
      await ensureRichAlert(token, deviceB, {
        metric: 'temperature', unit: 'C', ruleCode: 'temperature-high', triggerScenario: 'highTemperature', restoreScenario: 'normal',
        highValues: [30.8, 31.2], normalValue: 24.0, wantAck: true,
        ackNote: '已远程确认：B 区室温偏高，现场已开窗通风并检查空调运行。', tag: 'b01-temp', cooldownMs: 0
      });
      richAlertCount++;
      await ensureRichAlert(token, deviceB, {
        metric: 'temperature', unit: 'C', ruleCode: 'temperature-high', triggerScenario: 'highTemperature', restoreScenario: 'normal',
        highValues: [29.6, 30.1], normalValue: 23.8, wantAck: false, tag: 'b01-temp2', cooldownMs: 6500
      });
      richAlertCount++;
    } else {
      log('WARN B01 simulated device not found; skipping B alert scenarios');
    }
    const deviceD = await ensureRichDevice(token, richInventory.slots.D01);
    if (deviceD) {
      await ensureRichAlert(token, deviceD, {
        metric: 'humidity', unit: '%', ruleCode: 'humidity-high', triggerScenario: 'stopReporting', restoreScenario: 'normal',
        highValues: [86.5, 88.2], normalValue: 52.0, wantAck: true,
        ackNote: '已确认：D 区湿度短时偏高，已开启除湿并增加通风。', tag: 'd01-hum', cooldownMs: 0
      });
      richAlertCount++;
    }
  }

  // Care records with photos + daily reports for 布丁 (wait for task due time is inside)
  if (buding.status === 'CHECKED_IN' || buding.status === 'CHECKED_OUT') {
    const date = shanghaiDate(new Date(buding.checkInAt));
    await completeBudingCare(token, buding, date);
    await ensureTemplateReportPublished(token, buding, date, RICH_TEXTS.buding);
    await ensureManualDraft(token, buding, date, RICH_TEXTS.budingManual);
  } else {
    log(`rich: WARN 布丁 order #${buding.id} status=${buding.status}; skipping care & reports`);
  }
  log(`rich: 豆豆 order #${doudou.id} status=${doudou.status}`);

  const orders = await listAllOrders(token);
  return {
    owners, pets, demoMode,
    petCount: orders ? Object.keys(pets).length : 0,
    orderCount: orders.length,
    alertCount: richAlertCount
  };
}

// --- Rich verification (API + DB snapshot) -----------------------------------
async function verifyRich(token, ctx) {
  const problems = [];
  const ordersPage = await api('GET', '/api/v1/staff/orders?page=1&size=50', { token }, { label: 'verify rich orders' });
  const items = ordersPage.items || [];
  const byStatus = items.reduce((m, o) => { m[o.status] = (m[o.status] || 0) + 1; return m; }, {});
  log(`verify rich orders: total=${ordersPage.total} RESERVED=${byStatus.RESERVED || 0} CHECKED_IN=${byStatus.CHECKED_IN || 0} CHECKED_OUT=${byStatus.CHECKED_OUT || 0} CANCELLED=${byStatus.CANCELLED || 0}`);
  log('verify rich orders detail: ' + items.map(o => `#${o.id}:${o.slotCode}/${o.petName}/${o.status}/${o.arrival}~${o.departure}`).join('; '));
  const expectOrders = [
    ['C01', '旺财', 'CHECKED_OUT'], ['C02', '咪咪', 'RESERVED'],
    ['A01', '芝麻', 'CHECKED_OUT'], ['A01', '布丁', 'CHECKED_IN'], ['A01', '球球', 'RESERVED'], ['A01', '糯米', 'CANCELLED'],
    ['B01', '可乐', 'CHECKED_OUT'], ['B01', '豆豆', 'CHECKED_IN'],
    ['D01', '团子', 'RESERVED'], ['D02', '团子', 'CANCELLED'], ['C02', '元宝', 'CANCELLED'], ['E01', '雪球', 'RESERVED']
  ];
  for (const [slotCode, petName, status] of expectOrders) {
    if (!items.find(o => o.slotCode === slotCode && o.petName === petName && o.status === status)) problems.push(`order ${slotCode}/${petName} ${status} missing`);
  }

  // owners & pets through the staff API
  for (const [username, expectName] of [['user3', '林晓雨'], ['user4', '陈嘉豪'], ['user5', '周雅雯']]) {
    const owner = ctx.owners[username];
    if (!owner || owner.displayName !== expectName) { problems.push(`owner ${username} missing`); continue; }
    log(`verify rich owner: ${username} id=${owner.id} displayName=${owner.displayName}`);
  }
  const petChecks = [
    ['user', ['旺财', '咪咪', '布丁', '球球']],
    ['user2', ['豆豆']],
    ['user3', ['芝麻', '糯米']],
    ['user4', ['可乐', '团子']],
    ['user5', ['元宝', '雪球']]
  ];
  for (const [username, names] of petChecks) {
    const owner = ctx.owners[username];
    if (!owner) { problems.push(`owner ${username} missing for pets`); continue; }
    const page = await api('GET', `/api/v1/staff/pets?ownerId=${owner.id}&page=1&size=50`, { token }, { label: 'verify pets ' + username });
    const got = (page.items || []).map(p => p.name);
    for (const n of names) if (!got.includes(n)) problems.push(`pet ${username}/${n} missing (got ${got.join(',') || 'none'})`);
    log(`verify rich pets ${username}(${owner.displayName}): ${got.join('、')}`);
  }

  // inventory
  const slots = await api('GET', '/api/v1/staff/inventory/slots', { token }, { label: 'verify rich slots' });
  log('verify rich slots: ' + slots.map(s => `${s.code}(${s.enabled ? 'on' : 'off'},${s.liveState})`).join(' '));
  const needSlots = { D01: [true, 'READY'], D02: [true, 'READY'], D03: [false, 'READY'], E01: [true, 'READY'], E02: [true, 'READY'], A01: [true, 'OCCUPIED'], B01: [true, 'OCCUPIED'], C01: [true, 'CLEANING'], C02: [true, 'READY'] };
  for (const [code, [enabled, live]] of Object.entries(needSlots)) {
    const s = slots.find(x => x.code === code);
    if (!s) { problems.push(`slot ${code} missing`); continue; }
    if (Boolean(s.enabled) !== enabled) problems.push(`slot ${code} enabled=${s.enabled} expected ${enabled}`);
    if (s.liveState !== live) problems.push(`slot ${code} liveState=${s.liveState} expected ${live}`);
  }
  const types = await api('GET', '/api/v1/staff/inventory/room-types', { token }, { label: 'verify rich room types' });
  log('verify rich room types: ' + types.map(t => `${t.code}(${(t.species || []).join('/')})`).join(' '));
  for (const code of ['STANDARD', 'SMALL', 'CAT']) if (!types.find(t => t.code === code)) problems.push(`room type ${code} missing`);

  // care records + photos + reports for 布丁
  const buding = items.find(o => o.slotCode === 'A01' && o.petName === '布丁');
  if (buding) {
    const date = shanghaiDate(new Date(buding.checkInAt));
    const care = await api('GET', `/api/v1/staff/orders/${buding.id}/care?date=${date}`, { token }, { label: 'verify care records' });
    const records = Array.isArray(care) ? care : [];
    log(`verify rich care records order=#${buding.id} date=${date}: ` + records.map(r => `${r.label}(media=${r.media_id ? String(r.media_id).slice(0, 8) + '…' : 'none'})`).join('; '));
    for (const label of ['入住喂食', '活动陪伴']) {
      const r = records.find(x => x.label === label);
      if (!r) { problems.push(`care record ${label} missing`); continue; }
      if (!r.media_id) { problems.push(`care record ${label} has no photo`); continue; }
      const photo = await fetch(`${API_BASE}/api/v1/staff/media/${r.media_id}`, { headers: { Authorization: 'Bearer ' + token } });
      const buf = Buffer.from(await photo.arrayBuffer());
      log(`verify rich care photo ${label}: HTTP ${photo.status} type=${photo.headers.get('content-type')} bytes=${buf.length}`);
      if (photo.status !== 200 || buf.length < 500) problems.push(`care photo ${label} not downloadable`);
    }
    const tasks = await api('GET', `/api/v1/staff/tasks?date=${date}&orderId=${buding.id}`, { token }, { label: 'verify care tasks' });
    log(`verify rich care tasks order=#${buding.id}: ` + (Array.isArray(tasks) ? tasks.map(t => `${t.item_code}:${t.status}`).join(', ') : 'none'));
    const reports = await api('GET', `/api/v1/staff/orders/${buding.id}/reports?date=${date}`, { token }, { label: 'verify reports 布丁' });
    log('verify rich reports 布丁: ' + reports.map(r => `rev${r.revision}:${r.source}:${r.status}`).join(', '));
    if (!reports.find(r => r.status === 'PUBLISHED' && r.source === 'LOCAL_TEMPLATE')) problems.push('布丁 published LOCAL_TEMPLATE report missing');
    if (!reports.find(r => r.status === 'DRAFT' && r.source === 'MANUAL')) problems.push('布丁 manual DRAFT report missing');
  } else {
    problems.push('布丁 order missing for care verification');
  }
  const doudou = items.find(o => o.slotCode === 'B01' && o.petName === '豆豆');
  if (doudou) {
    const date = shanghaiDate(new Date(doudou.checkInAt));
    const reports = await api('GET', `/api/v1/staff/orders/${doudou.id}/reports?date=${date}`, { token }, { label: 'verify reports 豆豆' });
    log('verify rich reports 豆豆: ' + reports.map(r => `rev${r.revision}:${r.source}:${r.status}`).join(', '));
    if (!reports.find(r => r.status === 'DRAFT' && r.source === 'LOCAL_TEMPLATE')) problems.push('豆豆 DRAFT LOCAL_TEMPLATE report missing');
  } else {
    problems.push('豆豆 order missing');
  }
  const wangcai = items.find(o => o.slotCode === 'C01' && o.petName === '旺财' && o.status === 'CHECKED_OUT');
  if (wangcai) {
    const date = shanghaiDate(new Date(wangcai.checkInAt));
    const reports = await api('GET', `/api/v1/staff/orders/${wangcai.id}/reports?date=${date}`, { token }, { label: 'verify reports 旺财' });
    log('verify rich reports 旺财(base): ' + reports.map(r => `rev${r.revision}:${r.source}:${r.status}`).join(', '));
  }

  // alerts
  if (ctx.demoMode) {
    const alerts = await api('GET', '/api/v1/staff/alerts?page=1&size=50', { token }, { label: 'verify rich alerts' });
    const alertItems = alerts.items || [];
    log('verify rich alerts: ' + (alertItems.map(a => `#${a.id}:${a.ruleCode}/${a.externalId}/${a.state}/ack=${a.acknowledged}${a.closeReason ? '/' + a.closeReason : ''}`).join('; ') || 'none'));
    if (!alertItems.find(a => a.state === 'OPEN' && !a.acknowledged)) problems.push('OPEN unacknowledged alert missing');
    if (!alertItems.find(a => a.state === 'CLOSED' && a.ruleCode === 'temperature-high' && a.acknowledged)) problems.push('acknowledged+closed temperature alert missing');
    if (!alertItems.find(a => a.state === 'CLOSED' && a.ruleCode === 'temperature-high' && !a.acknowledged)) problems.push('closed unacknowledged temperature alert missing');
    if (!alertItems.find(a => a.state === 'CLOSED' && a.ruleCode === 'humidity-high' && a.acknowledged)) problems.push('acknowledged+closed humidity alert missing');
  }

  dumpDbSnapshot();
  if (problems.length) throw new Error('rich verification failed: ' + problems.join('; '));
  log('verify rich: all rich scenario checks passed');
}

async function main() {
  log(`api=${API_BASE} rich=${RICH ? 'on' : 'off'}`);
  const token = await login();
  log(`logged in as ${STAFF_USERNAME}`);

  const inventory = await ensureInventory(token);
  const { owner, wangcai, mimi } = await findDemoOwnerAndPets(token);

  const completed = await ensureCompletedOrder(token, owner, wangcai, inventory.slots.C01);
  const reserved = await ensureReservedOrder(token, owner, mimi, inventory.slots.C02);
  const alert = await ensureOpenAlert(token);

  await verify(token, alert.demo);

  log(`summary(base): order(C01/旺财)=#${completed.id} ${completed.status}; order(C02/咪咪)=#${reserved.id} ${reserved.status}; alert=${alert.open[0] ? '#' + alert.open[0].id : 'none'} (${alert.skipped ? 'reused' : 'created'})`);

  if (RICH) {
    const ctx = await runRichScenario(token, alert.demo);
    await verifyRich(token, ctx);
    log(`summary(rich): owners=5(user/user2 + DemoSeed user3/4/5) pets=${Object.keys(ctx.pets).length} orders=${ctx.orderCount} richAlertsOps=${ctx.alertCount}`);
  } else {
    log('rich scenario skipped (PETNEST_DEMO_RICH=0)');
  }
  log('SEED OK');
}

main().catch(error => {
  console.error('[seed] FAILED:', error && error.stack ? error.stack : error);
  process.exitCode = 1;
});
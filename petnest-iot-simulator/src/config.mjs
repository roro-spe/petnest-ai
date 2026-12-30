import { readFile } from 'node:fs/promises'

export class RequestError extends Error {
  constructor(status, code, message) {
    super(message)
    this.status = status
    this.code = code
  }
}

export const problem = (status, code, message) => new RequestError(status, code, message)
export const invalid = message => problem(422, 'INVALID_INPUT', message)
export const isObject = value => value !== null && typeof value === 'object' && !Array.isArray(value)

export function integer(value, min, max, label) {
  if (!Number.isInteger(value) || value < min || value > max) {
    throw invalid(`${label}须为 ${min}–${max} 之间的整数。`)
  }
  return value
}

function bounded(value, min, max, label) {
  if (!Number.isFinite(value) || value < min || value > max) {
    throw invalid(`${label}须为 ${min}–${max} 之间的数字。`)
  }
  return Math.round(value * 100) / 100
}

export function readings(input) {
  if (!isObject(input)) throw invalid('请提供温度和湿度。')
  return { temperature: bounded(input.temperature, -40, 85, '温度'), humidity: bounded(input.humidity, 0, 100, '湿度') }
}

export const INTERVAL_MIN = 1000
export const INTERVAL_MAX = 60000
export const interval = value => integer(value, INTERVAL_MIN, INTERVAL_MAX, '采样间隔（毫秒）')
const idPattern = /^[A-Za-z0-9][A-Za-z0-9._-]{0,39}$/
const externalIdPattern = /^[A-Za-z0-9._:-]{1,128}$/

export function validateConfig(config) {
  if (!isObject(config) || !Array.isArray(config.devices) || config.devices.length < 1 || config.devices.length > 32) {
    throw invalid('配置须包含 1–32 台设备。')
  }
  const ids = new Set(), externalIds = new Set()
  const devices = config.devices.map((device, index) => {
    if (!isObject(device) || typeof device.id !== 'string' || !idPattern.test(device.id)
        || typeof device.externalId !== 'string' || !externalIdPattern.test(device.externalId)) {
      throw invalid(`第 ${index + 1} 台设备的标识无效。`)
    }
    if (ids.has(device.id) || externalIds.has(device.externalId)) throw invalid('设备标识和外部编号须分别唯一。')
    ids.add(device.id)
    externalIds.add(device.externalId)
    const label = (value, name) => {
      if (typeof value !== 'string' || !value.trim() || value.trim().length > 64) throw invalid(`${name}须为 1–64 个字符。`)
      return value.trim()
    }
    return {
      id: device.id, externalId: device.externalId, room: label(device.room, '房间名'),
      name: label(device.name, '设备名'), intervalMs: interval(device.intervalMs ?? 5000),
      seed: integer(device.seed ?? index + 1, 1, 4294967295, '随机种子')
    }
  })
  return { devices, port: integer(config.port ?? 4317, 1, 65535, '端口'), historyLimit: integer(config.historyLimit ?? 240, 10, 1000, '历史条数') }
}

export async function loadConfig(env = process.env) {
  const path = env.ROOM_SIM_CONFIG || new URL('../config.json', import.meta.url)
  const json = JSON.parse((await readFile(path, 'utf8')).replace(/^\uFEFF/, ''))
  if (env.ROOM_SIM_PORT !== undefined) json.port = Number(env.ROOM_SIM_PORT)
  return validateConfig(json)
}

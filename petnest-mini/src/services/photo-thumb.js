/**
 * H5 端照片缩略图生成（仅 H5 编译，mp-weixin 不打包本模块）。
 * - 离屏 canvas 等比压缩到限定边长，导出压缩后的 data URL 供列表网格使用；
 * - 源 arraybuffer 生成缩略图后即释放，不常驻大图内存；
 * - 画布 / Image 能力不可用时回退为原始 blob URL，由调用方负责释放。
 */

const THUMB_MAX_EDGE = 180
const THUMB_QUALITY = 0.72

/**
 * 由 arraybuffer 生成缩略图。
 * @param {ArrayBuffer} data 原始图片二进制
 * @param {string} mime 响应 Content-Type
 * @returns {Promise<{ thumb: string, mime: string, sourceUrl: string }>}
 *   thumb：列表用缩略图（data URL，或压缩失败回退的 blob URL）；
 *   sourceUrl：回退场景下待调用方释放的源对象 URL，成功压缩后为空串。
 */
export function createThumbnail(data, mime) {
  return new Promise((resolve, reject) => {
    const blob = new Blob([data], { type: mime })
    const sourceUrl = URL.createObjectURL(blob)
    const img = new Image()

    img.onload = () => {
      try {
        const longest = Math.max(img.width, img.height) || 1
        const scale = Math.min(1, THUMB_MAX_EDGE / longest)
        const width = Math.max(1, Math.round(img.width * scale))
        const height = Math.max(1, Math.round(img.height * scale))
        const canvas = document.createElement('canvas')
        canvas.width = width
        canvas.height = height
        const ctx = canvas.getContext('2d')
        if (!ctx) throw new Error('canvas unavailable')
        ctx.drawImage(img, 0, 0, width, height)
        const outMime = mime === 'image/png' ? 'image/png' : 'image/jpeg'
        const thumbUrl = canvas.toDataURL(outMime, THUMB_QUALITY)
        URL.revokeObjectURL(sourceUrl)
        resolve({ thumb: thumbUrl, mime: outMime, sourceUrl: '' })
      } catch {
        // 压缩失败：回退源 blob URL，避免照片空白；sourceUrl 交由调用方释放
        resolve({ thumb: sourceUrl, mime, sourceUrl })
      }
    }
    img.onerror = () => {
      URL.revokeObjectURL(sourceUrl)
      reject(new Error('照片解析失败'))
    }
    img.src = sourceUrl
  })
}

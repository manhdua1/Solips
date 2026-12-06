import { isId } from './attendance.ts'
import { faceServiceFailure, KioskError, kioskQuotaFailure, lightingMessage, MAX_KIOSK_IMAGE_BYTES, multiFaceMessage } from './kiosk-api.ts'

const base = '/api/kiosk/attendance'
const record = (value: unknown): value is Record<string, unknown> => !!value && typeof value === 'object' && !Array.isArray(value)
const invalid = () => new KioskError('Không xác nhận được phản hồi từ máy chủ.')

const rejections = new Map<number, [number, string]>([
  [1002, [401, 'Khóa thiết bị không hợp lệ hoặc đã bị thu hồi.']],
  [1003, [403, 'Thiết bị không có quyền chấm công.']],
  [1004, [400, 'Dữ liệu ảnh chấm công không hợp lệ.']],
  [1010, [413, 'Ảnh chấm công vượt quá giới hạn.']],
  [1011, [415, 'Định dạng ảnh không được hỗ trợ.']],
  [1012, [422, 'Không thấy khuôn mặt. Hãy nhìn thẳng vào camera.']],
  [1013, [422, multiFaceMessage]],
  [1014, [422, 'Hãy đến gần camera hơn.']],
  [1015, [422, 'Ảnh bị mờ. Hãy giữ yên khi chụp.']],
  [1016, [422, lightingMessage]],
  [1031, [403, 'Máy chủ chưa bật ghi nhận chấm công bằng khuôn mặt.']],
  [1032, [422, 'Không xác nhận được khuôn mặt thật. Lần này không được ghi nhận.']],
  [1033, [422, 'Không tìm được khuôn mặt khớp. Lần này không được ghi nhận.']],
  [1034, [422, 'Không có ca chấm công phù hợp.']],
  [1035, [409, 'Đã có lượt chấm công gần đây. Lần này không tạo bản ghi mới.']],
])

export type ScanOutcome =
  | { kind: 'recorded'; requestId: string; recordedAt: string }
  | { kind: 'uncertain'; requestId: string }

export function createKioskScanner(key: string, timeoutMs = 15000) {
  let enabled = false
  let pendingId: string | undefined
  let busy = false

  async function request(path: string, signal: AbortSignal, body?: FormData) {
    const deadline = AbortSignal.any([signal, AbortSignal.timeout(timeoutMs)])
    deadline.throwIfAborted()
    const response = await fetch(`${base}/${path}`, {
      method: body ? 'POST' : 'GET', body, signal: deadline,
      headers: { Accept: 'application/json', 'X-Kiosk-Key': key },
      credentials: 'omit', cache: 'no-store', redirect: 'error',
    })
    const envelope: unknown = await response.json()
    deadline.throwIfAborted()
    if (!record(envelope)) throw invalid()
    if (response.status !== 200 || envelope.code !== 1000) {
      // Inference and quota checks run before the attendance write.
      if (path === 'scan') {
        const unavailable = faceServiceFailure(response.status, envelope.code) ?? kioskQuotaFailure(response, envelope.code)
        if (unavailable) throw unavailable
      }
      const rejection = typeof envelope.code === 'number' ? rejections.get(envelope.code) : undefined
      if (rejection && rejection[0] === response.status) throw new KioskError(rejection[1], response.status, envelope.code as number)
      throw invalid()
    }
    if (!record(envelope.result)) throw invalid()
    return envelope.result
  }

  function accept(data: Record<string, unknown>, requestId: string): ScanOutcome {
    const { recordedAt } = data
    if (data.accepted !== true || data.reason !== 'SUCCESS' || data.requestId !== requestId ||
      typeof recordedAt !== 'string' || !/^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d{1,9})?Z$/.test(recordedAt) ||
      !Number.isFinite(Date.parse(recordedAt))) throw invalid()
    pendingId = undefined
    return { kind: 'recorded', requestId, recordedAt }
  }

  async function lookup(requestId: string, signal: AbortSignal): Promise<ScanOutcome> {
    try {
      return accept(await request(`result/${requestId}`, signal), requestId)
    } catch {
      signal.throwIfAborted()
      // A missing receipt can mean the original POST is still processing.
      return { kind: 'uncertain', requestId }
    }
  }

  return {
    get hasPendingReceipt() { return pendingId !== undefined },

    async checkStatus(signal: AbortSignal) {
      enabled = false
      try {
        const status = await request('status', signal)
        if (status.status !== 'ACTIVE' || typeof status.deviceId !== 'string' || !isId(status.deviceId) ||
          typeof status.name !== 'string' || typeof status.deviceCode !== 'string' || typeof status.writeEnabled !== 'boolean') throw invalid()
        if (!status.writeEnabled) throw new KioskError(rejections.get(1031)![1], 403, 1031)
        enabled = true
      } catch (error) {
        if (error instanceof KioskError) throw error
        throw new KioskError('Không thể kiểm tra thiết bị. Vui lòng thử lại.')
      }
    },

    async scan(image: Blob, signal: AbortSignal): Promise<ScanOutcome> {
      if (busy || pendingId) throw new KioskError('Hãy kiểm tra kết quả lần chấm công trước.')
      if (!enabled) throw new KioskError('Thiết bị chưa sẵn sàng ghi nhận chấm công.')
      if (image.type !== 'image/jpeg' || !image.size || image.size > MAX_KIOSK_IMAGE_BYTES) throw new KioskError('Ảnh phải là JPEG không quá 2 MiB.')
      signal.throwIfAborted()
      const requestId = crypto.randomUUID()
      const body = new FormData()
      body.append('requestId', requestId)
      body.append('image', image, 'kiosk.jpg')
      pendingId = requestId
      busy = true
      try {
        return accept(await request('scan', signal, body), requestId)
      } catch (error) {
        if (error instanceof KioskError && error.code !== undefined) {
          pendingId = undefined
          if (error.status === 401 || error.status === 403) enabled = false
          throw error
        }
        signal.throwIfAborted()
        return await lookup(requestId, signal)
      } finally {
        busy = false
      }
    },

    async recover(signal: AbortSignal): Promise<ScanOutcome> {
      if (busy || !pendingId) throw new KioskError('Không có lượt chấm công đang chờ xác nhận.')
      busy = true
      try {
        return await lookup(pendingId, signal)
      } finally {
        busy = false
      }
    },
  }
}
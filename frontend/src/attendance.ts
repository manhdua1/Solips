import { ApiError } from './api.ts'

export type Period = 'MORNING' | 'AFTERNOON'
export type Decision = 'APPROVED' | 'REJECTED'
export type Status = 'PENDING' | Decision
export interface Daily {
  id: string; employeeCode: string; employeeFullName: string; workDate: string
  workedMinutes: number; lateMinutes: number; earlyLeaveMinutes: number
  absentCount: number; missingOut: boolean; holiday: boolean
}
export interface Totals {
  employeeDays: number; workedMinutes: number; lateMinutes: number; earlyLeaveMinutes: number
  absentCount: number; missingOutDays: number; holidayDays: number
}
export interface Report { totals: Totals; rows: Daily[] }
export interface EligibleAssignment { id: string; workDate: string; shiftName: string; windowStart: string; windowEnd: string }
export interface Correction {
  id: string; employeeId: string; workDate: string; checkIn: string; checkOut: string; reason: string
  submittedDeviceId?: string; submittedAt: string; status: Status
  decision?: { reason: string; reviewedAt: string }
}
export const businessDate = (date = new Date()) => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Ho_Chi_Minh', dateStyle: 'short' }).format(date)
export const localTime = (instant: string) => new Intl.DateTimeFormat('vi-VN', { timeZone: 'Asia/Ho_Chi_Minh', dateStyle: 'short', timeStyle: 'short' }).format(new Date(instant))
export const pathId = encodeURIComponent
export const field = (data: FormData, name: string) => String(data.get(name) ?? '').trim()
export function query(params: Record<string, string | number>) {
  const search = new URLSearchParams()
  for (const [key, value] of Object.entries(params)) if (value !== '') search.set(key, String(value))
  return search.size ? `?${search}` : ''
}

export function proposedTimes(start: string, end: string, window?: Pick<EligibleAssignment, 'windowStart' | 'windowEnd'>) {
  // datetime-local has no zone; attendance forms always use Vietnam time.
  const checkIn = new Date(`${start}+07:00`), checkOut = new Date(`${end}+07:00`)
  if (!Number.isFinite(+checkIn) || !Number.isFinite(+checkOut) || checkIn >= checkOut) throw new ApiError('Giờ vào phải trước giờ ra.')
  if (window && (+checkIn < Date.parse(window.windowStart) || +checkOut > Date.parse(window.windowEnd))) throw new ApiError('Giờ vào và giờ ra phải nằm trong cửa sổ của ca.')
  return { checkIn: checkIn.toISOString(), checkOut: checkOut.toISOString() }
}

export const statusLabel: Record<Status, string> = { PENDING: 'Chờ duyệt', APPROVED: 'Đã duyệt', REJECTED: 'Từ chối' }
export const periodLabel: Record<Period, string> = { MORNING: 'Buổi sáng', AFTERNOON: 'Buổi chiều' }
export const reportMedia = { csv: 'text/csv', xlsx: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' } as const
export const reportPath = (mode: 'day' | 'month', date: string, employeeId: string, format?: keyof typeof reportMedia) => `admin/attendance/reports/${mode}${format ? `.${format}` : ''}${query({ [mode === 'day' ? 'date' : 'month']: date, employeeId })}`

export interface PinReceipt { receiptId: string; status: Status }
export interface KioskDevice { deviceId: string; name: string; deviceCode: string; status: 'ACTIVE'; writeEnabled: boolean }
const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i
export const isId = (value: string) => uuid.test(value)
export function createKioskAttendance(key: string) {
  async function request(path: string, signal: AbortSignal, body?: unknown) {
    let response: Response
    try {
      response = await fetch(`/api/kiosk/attendance/${path}`, {
        method: body === undefined ? 'GET' : 'POST', cache: 'no-store', credentials: 'omit',
        headers: { Accept: 'application/json', 'X-Kiosk-Key': key, ...(body === undefined ? {} : { 'Content-Type': 'application/json' }) },
        body: body === undefined ? undefined : JSON.stringify(body), signal: AbortSignal.any([signal, AbortSignal.timeout(15000)]),
      })
    } catch {
      throw new ApiError(body === undefined ? 'Không thể kết nối. Hãy thử lại.' : 'Không xác nhận được phản hồi. Yêu cầu có thể đã được gửi; hãy kiểm tra với quản lý trước khi gửi lại.')
    }
    signal.throwIfAborted()
    const errors: Record<number, string> = {
      400: 'Kiểm tra ngày, ca và giờ đề xuất.', 401: 'Khóa thiết bị không hợp lệ hoặc đã bị thu hồi.',
      403: body === undefined ? 'Thiết bị không có quyền truy cập.' : 'Thông tin không hợp lệ hoặc tính năng PIN chưa được bật.',
      404: body === undefined ? 'Không tìm thấy biên nhận của thiết bị này.' : 'Không tìm thấy ca đủ điều kiện.',
      409: 'Ca đã có yêu cầu chờ duyệt hoặc đã duyệt.', 429: 'Quá nhiều lần thử. Vui lòng thử lại sau.',
    }
    if (!response.ok) throw new ApiError(errors[response.status] ?? 'Không thể xác nhận kết quả. Vui lòng kiểm tra lại.', response.status)
    const invalid = new ApiError('Không xác nhận được phản hồi từ máy chủ.')
    if (response.status !== (body === undefined ? 200 : 202)) throw invalid
    const data = await response.json().catch(() => { throw invalid })
    signal.throwIfAborted()
    if (data?.code !== 1000 || !data.result || typeof data.result !== 'object') throw invalid
    return data.result
  }
  async function receipt(path: string, signal: AbortSignal, body?: unknown, id?: string): Promise<PinReceipt> {
    const data = await request(path, signal, body)
    if (typeof data.receiptId !== 'string' || !isId(data.receiptId) || (id && data.receiptId.toLowerCase() !== id.toLowerCase()) || !(body === undefined ? ['PENDING', 'APPROVED', 'REJECTED'] : ['PENDING']).includes(data.status)) throw new ApiError('Không xác nhận được trạng thái biên nhận.')
    return { receiptId: data.receiptId, status: data.status }
  }
  return {
    async status(signal: AbortSignal): Promise<KioskDevice> {
      const data = await request('status', signal)
      if (typeof data.deviceId !== 'string' || typeof data.name !== 'string' || typeof data.deviceCode !== 'string' || data.status !== 'ACTIVE' || typeof data.writeEnabled !== 'boolean') throw new ApiError('Không xác nhận được thiết bị.')
      return data
    },
    submit(body: { employeeCode: string; pin: string; workDate: string; period: Period; checkIn: string; checkOut: string }, signal: AbortSignal) { return receipt('pin', signal, body) },
    result(id: string, signal: AbortSignal) { return receipt(`pin/result/${pathId(id)}`, signal, undefined, id) },
  }
}
import { useCallback, useEffect, useRef, useState } from 'react'
import type { ReactNode } from 'react'
import { ApiError } from './api.ts'
import type { Client, Employee, Page } from './api.ts'
import { ActionForm, Input, LoadState, Pagination, Select } from './AttendanceUi.tsx'
import { useLoad } from './useAttendanceLoad.ts'
import { businessDate, field, isId, pathId, periodLabel, query } from './attendance.ts'
import type { Period } from './attendance.ts'

type Row = { id: string }
interface Shift extends Row { name: string; shiftType: Period; scheduledStartTime: string; scheduledEndTime: string; graceMinutes: number; windowBeforeMinutes: number; windowAfterMinutes: number }
interface Assignment extends Row { employeeId: string; employeeName: string; shiftId: string; shiftName: string; assignmentDate: string; period: Period; status: string; frozen: boolean }
interface Holiday extends Row { holidayDate: string; name: string; description?: string }
interface Device extends Row { name: string; deviceCode: string; status: 'ACTIVE' | 'REVOKED' }

function employeesOptions(employees: Employee[], selected?: string) {
  return <><option value="">Chọn nhân viên</option>{selected && !employees.some((e) => e.id === selected) && <option value={selected}>{selected}</option>}{employees.map((e) => <option key={e.id} value={e.id}>{e.code} · {e.fullName}</option>)}</>
}
function requiredText(data: FormData, name: string) {
  const value = field(data, name)
  if (!value) throw new ApiError('Vui lòng nhập đầy đủ thông tin.')
  return value
}

function Registry<T extends Row>({ client, path, title, describe, fields, payload, blocked, remove, filters, onCreated }: {
  client: Client; path: string; title: string; describe: (row: T) => string; fields: (row?: T) => ReactNode
  payload: (data: FormData, row?: T) => unknown; blocked?: (row: T) => boolean; remove: string; filters?: string
  onCreated?: (result: unknown) => void
}) {
  const [page, setPage] = useState(0)
  const [notice, setNotice] = useState('')
  const [removing, setRemoving] = useState<T>()
  const listing = useLoad(useCallback((signal: AbortSignal) => client.attendance<Page<T>>(`${path}${query({ page, size: 20 })}${filters ?? ''}`, 'GET', signal), [client, path, page, filters]))
  async function save(data: FormData, signal: AbortSignal, row?: T) {
    const result = await client.attendance(path + (row ? `/${pathId(row.id)}` : ''), row ? 'PUT' : 'POST', signal, payload(data, row))
    if (!row) onCreated?.(result)
    setNotice('Đã lưu thay đổi.'); listing.reload()
  }
  return <section className="attendance-panel" aria-label={title}><h2>{title}</h2>
    <details><summary>Thêm mục mới</summary><ActionForm submit="Lưu mục mới" action={save}>{fields()}</ActionForm></details>
    <div className="attendance-actions"><button type="button" onClick={listing.reload} disabled={listing.loading}>Tải lại</button></div>
    {notice && <p role="status">{notice}</p>}
    <LoadState {...listing} />
    {listing.data && <><Pagination data={listing.data} page={page} setPage={setPage} />
      {listing.data.content.length === 0 && <p className="empty-state">Không có mục trên trang này. Chọn một bộ lọc khác hoặc thêm mục mới.</p>}
      {listing.data.content.map((row) => <details key={row.id}><summary>{describe(row)}</summary>
        {blocked?.(row) ? <p>Không thể chỉnh sửa hoặc hủy mục này.</p> : <><ActionForm submit="Lưu thay đổi" reset={false} action={(data, signal) => save(data, signal, row)}>{fields(row)}</ActionForm>
          <button type="button" className="danger-button" onClick={() => setRemoving(row)}>{remove}</button></>}
      </details>)}
    </>}
    {removing && <Confirm title={`${remove}: ${describe(removing)}`} close={() => setRemoving(undefined)} action={async (_, signal) => {
      await client.attendance(`${path}/${pathId(removing.id)}`, 'DELETE', signal, undefined, true)
      setRemoving(undefined); setNotice('Đã hoàn tất thao tác.'); listing.reload()
    }} />}
  </section>
}

function Confirm({ title, close, action }: { title: string; close: () => void; action: (data: FormData, signal: AbortSignal) => Promise<void> }) {
  const ref = useRef<HTMLDialogElement>(null)
  useEffect(() => {
    const dialog = ref.current!, trigger = document.activeElement
    dialog.showModal()
    return () => { dialog.close(); if (trigger instanceof HTMLElement && trigger.isConnected) trigger.focus() }
  }, [])
  return <dialog ref={ref} className="admin-dialog" aria-label={title} onCancel={(event) => { event.preventDefault(); close() }}><h2>{title}</h2><p>Kiểm tra lại trước khi xác nhận.</p><button type="button" onClick={close}>Quay lại</button><ActionForm submit="Xác nhận" action={action} /></dialog>
}

function Assignments({ client, employees }: { client: Client; employees: Employee[] }) {
  const shifts = useLoad(useCallback(async (signal: AbortSignal) => {
    const result: Shift[] = []
    for (let page = 0; ; page++) {
      const data = await client.attendance<Page<Shift>>(`admin/shifts${query({ page, size: 100 })}`, 'GET', signal)
      result.push(...data.content)
      if (!data.content.length || page + 1 >= data.totalPages) return result
    }
  }, [client]))
  const [date, setDate] = useState('')
  return <><ActionForm submit="Lọc phân ca" reset={false} action={async (data) => setDate(field(data, 'date'))}><Input label="Ngày phân ca (bỏ trống để xem tất cả)" name="date" type="date" /></ActionForm>
    <LoadState {...shifts} />
    {shifts.data && <Registry<Assignment> key={date} client={client} path="admin/assignments" title="Phân ca" filters={date ? `&${new URLSearchParams({ date })}` : ''} remove="Hủy phân ca"
      describe={(r) => `${r.assignmentDate} · ${r.employeeName} · ${r.shiftName} · ${periodLabel[r.period]}${r.status === 'CANCELLED' ? ' · Đã hủy' : r.frozen ? ' · Đã khóa' : ''}`}
      blocked={(r) => r.frozen || r.status === 'CANCELLED'}
      fields={(r) => <><Select name="employeeId" label="Nhân viên" defaultValue={r?.employeeId ?? ''} required>{employeesOptions(employees, r?.employeeId)}</Select><Select name="shiftId" label="Mẫu ca" defaultValue={r?.shiftId ?? ''} required><option value="">Chọn mẫu ca</option>{r && !shifts.data!.some((s) => s.id === r.shiftId) && <option value={r.shiftId}>{r.shiftName}</option>}{shifts.data!.map((s) => <option key={s.id} value={s.id}>{s.name} · {periodLabel[s.shiftType]}</option>)}</Select><Input name="assignmentDate" label="Ngày làm việc" type="date" defaultValue={r?.assignmentDate ?? (date || businessDate())} required /></>}
      payload={(data) => ({ employeeId: field(data, 'employeeId'), shiftId: field(data, 'shiftId'), assignmentDate: field(data, 'assignmentDate') })} />}
  </>
}

function Devices({ client }: { client: Client }) {
  const [key, setKey] = useState('')
  return <>{key && <section className="attendance-panel" aria-label="Khóa mới phát hành"><p role="status">Khóa chỉ hiển thị lần này. Chuyển qua kênh bí mật được phê duyệt; không gửi qua nhật ký hoặc tin nhắn công khai.</p><code className="attendance-key">{key}</code><div><button type="button" onClick={() => setKey('')}>Ẩn khóa</button></div></section>}
    <Registry<Device> client={client} path="admin/devices" title="Thiết bị kiosk" remove="Thu hồi thiết bị" describe={(r) => `${r.name} · ${r.deviceCode} · ${r.status === 'REVOKED' ? 'Đã thu hồi' : 'Đang hoạt động'}`} blocked={(r) => r.status === 'REVOKED'}
      fields={(r) => <><Input label="Tên thiết bị" name="name" defaultValue={r?.name} maxLength={100} required />{!r && <Input label="Mã thiết bị (tùy chọn)" name="deviceCode" maxLength={50} />}</>}
      payload={(data, r) => ({ name: requiredText(data, 'name'), ...(!r && field(data, 'deviceCode') ? { deviceCode: field(data, 'deviceCode') } : {}) })}
      onCreated={(result) => {
        if (!result || typeof result !== 'object' || !('rawKey' in result) || typeof result.rawKey !== 'string' || !result.rawKey) throw new ApiError('Không nhận được khóa. Kiểm tra danh sách thiết bị trước khi cấp lại.')
        setKey(result.rawKey)
      }} />
  </>
}

function Accounts({ client, employees }: { client: Client; employees: Employee[] }) {
  const [unlink, setUnlink] = useState('')
  const [notice, setNotice] = useState('')
  return <section className="attendance-panel" aria-label="Tài khoản và PIN"><h2>Tài khoản và PIN</h2>
    <p>Nhập UUID tài khoản từ nguồn quản trị tin cậy. Không tự suy ra liên kết theo email hay tên đăng nhập.</p>
    <ActionForm submit="Thực hiện với tài khoản" reset={false} action={async (data, signal) => {
      const userId = field(data, 'userId'), operation = field(data, 'operation'), employeeId = field(data, 'employeeId')
      if (!isId(userId)) throw new ApiError('UUID tài khoản không hợp lệ.')
      setNotice('')
      if (operation === 'DELETE') { setUnlink(userId); return }
      if (operation === 'PUT' && !employeeId) throw new ApiError('Hãy chọn nhân viên cần liên kết.')
      const result = await client.attendance<{ employeeId?: string }>(`admin/users/${pathId(userId)}/employee-link`, operation, signal, operation === 'PUT' ? { employeeId } : undefined)
      return result.employeeId ? `Nhân viên liên kết: ${employees.find((e) => e.id === result.employeeId)?.fullName ?? result.employeeId}.` : 'Tài khoản chưa liên kết.'
    }}><Input name="userId" label="UUID tài khoản" required maxLength={36} /><Select name="operation" label="Thao tác"><option value="GET">Xem liên kết</option><option value="PUT">Đặt hoặc thay liên kết</option><option value="DELETE">Bỏ liên kết</option></Select><Select name="employeeId" label="Nhân viên khi đặt liên kết">{employeesOptions(employees)}</Select></ActionForm>
    {notice && <p role="status">{notice}</p>}
    {unlink && <Confirm title={`Bỏ liên kết tài khoản ${unlink}`} close={() => setUnlink('')} action={async (_, signal) => {
      await client.attendance(`admin/users/${pathId(unlink)}/employee-link`, 'DELETE', signal)
      setUnlink(''); setNotice('Đã bỏ liên kết.')
    }} />}
    <h3>Đặt hoặc thay PIN chấm công</h3><p>PIN gồm 6–12 chữ số, giữ nguyên số 0 ở đầu. Không chia sẻ qua kênh công khai.</p>
    <ActionForm submit="Lưu PIN" action={async (data, signal) => {
      await client.attendance(`admin/attendance/pins/${pathId(field(data, 'employeeId'))}`, 'PUT', signal, { pin: field(data, 'pin') }, true)
      return 'Đã cập nhật PIN.'
    }}><Select name="employeeId" label="Nhân viên" required>{employeesOptions(employees)}</Select><Input name="pin" label="PIN mới" type="password" inputMode="numeric" autoComplete="new-password" pattern="[0-9]{6,12}" maxLength={12} required /></ActionForm>
  </section>
}

const sections = { shifts: 'Mẫu ca', assignments: 'Phân ca', holidays: 'Ngày lễ', devices: 'Thiết bị kiosk', accounts: 'Tài khoản và PIN' }
export default function AttendanceSetup({ client }: { client: Client }) {
  const [section, setSection] = useState<keyof typeof sections>('shifts')
  return <section className="attendance-panel" aria-label="Thiết lập chấm công"><nav className="attendance-actions" aria-label="Nhóm thiết lập">{Object.entries(sections).map(([id, label]) => <button type="button" key={id} aria-current={section === id ? 'page' : undefined} className={section === id ? 'primary-button' : undefined} onClick={() => setSection(id as keyof typeof sections)}>{label}</button>)}</nav>
    {section === 'shifts' && <Registry<Shift> client={client} path="admin/shifts" title="Mẫu ca" remove="Xóa mẫu ca" describe={(r) => `${r.name} · ${periodLabel[r.shiftType]} · ${r.scheduledStartTime} – ${r.scheduledEndTime}`}
      fields={(r) => <><Input label="Tên ca" name="name" maxLength={100} defaultValue={r?.name} required /><Select name="shiftType" label="Buổi" defaultValue={r?.shiftType ?? 'MORNING'}>{Object.entries(periodLabel).map(([id, label]) => <option key={id} value={id}>{label}</option>)}</Select>
        <Input label="Bắt đầu (giờ Việt Nam)" name="scheduledStartTime" type="time" step={1} defaultValue={r?.scheduledStartTime} required /><Input label="Kết thúc (giờ Việt Nam)" name="scheduledEndTime" type="time" step={1} defaultValue={r?.scheduledEndTime} required />
        {([['graceMinutes', 'Phút dung sai'], ['windowBeforeMinutes', 'Phút mở sớm'], ['windowAfterMinutes', 'Phút đóng muộn']] as const).map(([name, label]) => <Input key={name} name={name} label={label} type="number" min={0} max={1440} step={1} defaultValue={r?.[name] ?? 0} required />)}</>}
      payload={(data) => ({ name: requiredText(data, 'name'), shiftType: field(data, 'shiftType'), scheduledStartTime: field(data, 'scheduledStartTime'), scheduledEndTime: field(data, 'scheduledEndTime'), graceMinutes: Number(field(data, 'graceMinutes')), windowBeforeMinutes: Number(field(data, 'windowBeforeMinutes')), windowAfterMinutes: Number(field(data, 'windowAfterMinutes')) })} />}
    {section === 'holidays' && <Registry<Holiday> client={client} path="admin/holidays" title="Ngày lễ" remove="Xóa ngày lễ" describe={(r) => `${r.holidayDate} · ${r.name}`}
      fields={(r) => <><Input label="Ngày lễ" name="holidayDate" type="date" defaultValue={r?.holidayDate} required /><Input label="Tên ngày lễ" name="name" maxLength={100} defaultValue={r?.name} required /><Input label="Mô tả (tùy chọn)" name="description" maxLength={255} defaultValue={r?.description} /></>}
      payload={(data) => ({ holidayDate: field(data, 'holidayDate'), name: requiredText(data, 'name'), description: field(data, 'description') || null })} />}
    {section === 'devices' && <Devices client={client} />}
    {(section === 'accounts' || section === 'assignments') && <EmployeeSetup client={client} section={section} />}
  </section>
}

function EmployeeSetup({ client, section }: { client: Client; section: 'accounts' | 'assignments' }) {
  const employees = useLoad(useCallback((signal: AbortSignal) => client.all('employees', signal), [client]))
  return <><LoadState {...employees} />{employees.data && (section === 'accounts' ? <Accounts client={client} employees={employees.data} /> : <Assignments client={client} employees={employees.data} />)}</>
}
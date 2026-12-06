import { useState } from 'react'
import { ApiError } from './api.ts'
import { ActionForm, Input, Select, TimeFields } from './AttendanceUi.tsx'
import { businessDate, createKioskAttendance, field, isId, periodLabel, proposedTimes, statusLabel } from './attendance.ts'
import type { KioskDevice, Period, PinReceipt } from './attendance.ts'

export default function KioskAttendance() {
  const [connection, setConnection] = useState<{ device: KioskDevice; key: string }>()
  const [receipt, setReceipt] = useState<PinReceipt>()
  const [lookup, setLookup] = useState<PinReceipt>()
  const [open, setOpen] = useState(false)
  return <details className="attendance-panel kiosk-attendance" open={open} onToggle={(event) => {
    setOpen(event.currentTarget.open)
    if (!event.currentTarget.open) { setConnection(undefined); setReceipt(undefined); setLookup(undefined) }
  }}>
    <summary>Gửi yêu cầu thủ công bằng PIN</summary>
    {open && <div className="attendance-panel">
      <p>Chỉ dành cho ca đã đóng. Gửi PIN tạo yêu cầu chờ quản lý duyệt, không ghi lượt chấm công. Camera chỉ dùng để thử nhận diện.</p>
      {!connection ? <ActionForm submit="Xác thực thiết bị" action={async (data, signal) => {
        const key = field(data, 'deviceKey')
        if (!key || /[^\x21-\x7e]/.test(key)) throw new ApiError('Kiểm tra định dạng khóa thiết bị.')
        const device = await createKioskAttendance(key).status(signal)
        setConnection({ device, key })
      }}><Input label="Khóa thiết bị (chỉ dùng trong phiên này)" name="deviceKey" type="password" autoComplete="off" required maxLength={512} /></ActionForm> : <>
        <p role="status">Thiết bị đã xác thực: {connection.device.name} · {connection.device.deviceCode}</p>
        <div><button type="button" onClick={() => { setConnection(undefined); setReceipt(undefined); setLookup(undefined) }}>Xóa khóa khỏi phiên</button></div>
        <ActionForm submit="Gửi để xét duyệt" action={async (data, signal) => {
          const employeeCode = field(data, 'employeeCode')
          if (!employeeCode) throw new ApiError('Vui lòng nhập mã nhân viên.')
          const result = await createKioskAttendance(connection.key).submit({ employeeCode, pin: field(data, 'pin'), workDate: field(data, 'date'), period: field(data, 'period') as Period, ...proposedTimes(field(data, 'checkIn'), field(data, 'checkOut')) }, signal)
          setLookup(undefined)
          setReceipt(result)
        }}>
          <Input label="Mã nhân viên" name="employeeCode" required maxLength={255} />
          <Input label="PIN" name="pin" type="password" inputMode="numeric" pattern="[0-9]{6,12}" maxLength={12} autoComplete="off" required />
          <Input label="Ngày làm việc (giờ Việt Nam)" name="date" type="date" max={businessDate()} required />
          <Select label="Buổi" name="period">{Object.entries(periodLabel).map(([id, label]) => <option key={id} value={id}>{label}</option>)}</Select>
          <TimeFields />
        </ActionForm>
        {receipt && <p role="status">Yêu cầu gần nhất đã gửi để duyệt · Mã biên nhận: <code className="attendance-key">{receipt.receiptId}</code>. Lưu mã để tra cứu trên thiết bị này.</p>}
        <h2>Tra cứu biên nhận PIN</h2>
        <ActionForm key={receipt?.receiptId ?? 'lookup'} submit="Kiểm tra trạng thái" reset={false} action={async (data, signal) => {
          setLookup(undefined)
          const id = field(data, 'receiptId')
          if (!isId(id)) throw new ApiError('Mã biên nhận không hợp lệ.')
          setLookup(await createKioskAttendance(connection.key).result(id, signal))
        }}><Input label="Mã biên nhận" name="receiptId" defaultValue={receipt?.receiptId} maxLength={36} required /></ActionForm>
        {lookup && <p role="status">Biên nhận {lookup.receiptId}: {statusLabel[lookup.status]}.</p>}
      </>}
    </div>}
  </details>
}
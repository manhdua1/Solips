import { useCallback, useState } from 'react'
import { ActionForm, DailyTable, Input, LoadState, Select } from './AttendanceUi.tsx'
import { useLoad } from './useAttendanceLoad.ts'
import { businessDate, field, reportMedia, reportPath } from './attendance.ts'
import type { Report, Totals } from './attendance.ts'
import type { Client } from './api.ts'

const metrics: [keyof Totals, string][] = [
  ['employeeDays', 'Ngày công theo nhân viên'], ['workedMinutes', 'Phút làm việc'], ['lateMinutes', 'Phút đi muộn'],
  ['earlyLeaveMinutes', 'Phút về sớm'], ['absentCount', 'Ca vắng'], ['missingOutDays', 'Ngày thiếu giờ ra'], ['holidayDays', 'Ngày lễ theo nhân viên'],
]

export default function AttendanceReports({ client, mode }: { client: Client; mode: 'day' | 'month' }) {
  const [initial] = useState(() => mode === 'day' ? businessDate(new Date(Date.now() - 86400000)) : businessDate().slice(0, 7))
  const [filter, setFilter] = useState({ date: initial, employeeId: '' })
  const employees = useLoad(useCallback((signal: AbortSignal) => client.all('employees', signal), [client]))
  const report = useLoad(useCallback((signal: AbortSignal) => client.attendance<Report>(reportPath(mode, filter.date, filter.employeeId), 'GET', signal), [client, mode, filter]))
  return <section className="attendance-panel" aria-label="Báo cáo chấm công">
    <p>Giờ Việt Nam. Chỉ tính ngày đã kết thúc và các yêu cầu đã duyệt.</p>
    <LoadState {...employees} />
    <ActionForm submit="Xem báo cáo" reset={false} action={async (data) => setFilter({ date: field(data, 'date'), employeeId: field(data, 'employeeId') })}>
      <Input label={mode === 'day' ? 'Ngày' : 'Tháng'} type={mode === 'day' ? 'date' : 'month'} name="date" defaultValue={initial} required />
      <Select name="employeeId" label="Nhân viên"><option value="">Tất cả nhân viên</option>{employees.data?.map((e) => <option key={e.id} value={e.id}>{e.code} · {e.fullName}</option>)}</Select>
    </ActionForm>
    <LoadState {...report} />
    {report.data && <><h2>Kết quả · {filter.date}{filter.employeeId && ` · ${employees.data?.find((e) => e.id === filter.employeeId)?.fullName ?? filter.employeeId}`}</h2>
      <p>Tệp tải xuống dùng bộ lọc đang hiển thị và số liệu mới nhất từ máy chủ.</p>
      <div className="attendance-actions" key={reportPath(mode, filter.date, filter.employeeId)}>{(['csv', 'xlsx'] as const).map((format) => <ActionForm key={format} submit={`Tải ${format.toUpperCase()}`} action={async (_, signal) => {
        const blob = await client.attendanceFile(reportPath(mode, filter.date, filter.employeeId, format), reportMedia[format], signal)
        signal.throwIfAborted()
        const url = URL.createObjectURL(blob)
        const anchor = document.createElement('a')
        anchor.href = url; anchor.download = `attendance-${filter.date}.${format}`
        document.body.append(anchor); anchor.click(); anchor.remove()
        window.setTimeout(() => URL.revokeObjectURL(url), 1000)
      }} />)}</div>
      <dl className="attendance-totals">{metrics.map(([key, label]) => <div key={key}><dt>{label}</dt><dd>{report.data!.totals[key]}</dd></div>)}</dl>
      <DailyTable rows={report.data.rows} /></>}
  </section>
}
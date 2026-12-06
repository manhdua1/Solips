import { useCallback, useMemo, useState } from 'react'
import { ApiError, createClient } from './api.ts'
import type { Client, Page } from './api.ts'
import type { Session } from './session.ts'
import { ActionForm, DailyTable, Input, LoadState, Pagination, Reason, Select, TimeFields } from './AttendanceUi.tsx'
import { useLoad } from './useAttendanceLoad.ts'
import { field, localTime, pathId, proposedTimes, query, statusLabel } from './attendance.ts'
import type { Correction, Daily, Decision, EligibleAssignment } from './attendance.ts'
import './admin.css'

const own = 'attendance/me'
const manager = 'manager/attendance/corrections'
const pageSize = 20

function History({ client }: { client: Client }) {
  const [filters, setFilters] = useState({ fromDate: '', toDate: '' })
  const [page, setPage] = useState(0)
  const history = useLoad(useCallback((signal: AbortSignal) => client.attendance<Page<Daily>>(`${own}/daily${query({ ...filters, page, size: pageSize })}`, 'GET', signal), [client, filters, page]))
  return <section className="attendance-panel" aria-label="Lịch sử chấm công cá nhân">
    <h2>Lịch sử cá nhân</h2><p>Chỉ hiển thị ngày đã kết thúc, theo giờ Việt Nam. Tài khoản cần được quản trị viên liên kết với hồ sơ nhân viên.</p>
    <ActionForm submit="Lọc lịch sử" reset={false} action={async (data) => {
      const fromDate = field(data, 'fromDate'), toDate = field(data, 'toDate')
      if (fromDate && toDate && fromDate > toDate) throw new ApiError('Ngày bắt đầu phải trước hoặc trùng ngày kết thúc.')
      setPage(0); setFilters({ fromDate, toDate })
    }}><Input label="Từ ngày" name="fromDate" type="date" /><Input label="Đến ngày" name="toDate" type="date" /></ActionForm>
    <LoadState {...history} />
    {history.data && <><DailyTable rows={history.data.content} /><Pagination data={history.data} page={page} setPage={setPage} /></>}
  </section>
}

function CorrectionRequest({ client, saved }: { client: Client; saved: () => void }) {
  const [page, setPage] = useState(0)
  const [id, setId] = useState('')
  const assignments = useLoad(useCallback((signal: AbortSignal) => client.attendance<Page<EligibleAssignment>>(`${own}/assignments${query({ page, size: pageSize })}`, 'GET', signal), [client, page]))
  const assignment = assignments.data?.content.find((item) => item.id === id)
  return <section className="attendance-panel" aria-label="Gửi yêu cầu điều chỉnh">
    <h2>Yêu cầu điều chỉnh</h2><p>Chọn ca đã đóng. Giờ đề xuất chỉ thay đổi kết quả sau khi quản lý duyệt.</p>
    <LoadState {...assignments} />
    {assignments.data?.content.length === 0 && <p className="empty-state">Không có ca đã đóng trên trang này.</p>}
    {assignments.data && <Pagination data={assignments.data} page={page} setPage={(next) => { setPage(next); setId('') }} />}
    {!!assignments.data?.content.length && <ActionForm submit="Gửi yêu cầu" action={async (data, signal) => {
      if (!assignment) throw new ApiError('Hãy chọn ca cần điều chỉnh.')
      const reason = field(data, 'reason')
      if (!reason) throw new ApiError('Vui lòng nhập lý do.')
      const times = proposedTimes(field(data, 'checkIn'), field(data, 'checkOut'), assignment)
      const result = await client.attendance<Correction>(`${own}/corrections`, 'POST', signal, { assignmentId: assignment.id, ...times, reason })
      if (result.status !== 'PENDING') throw new ApiError('Không xác nhận được yêu cầu. Hãy kiểm tra lịch sử trước khi gửi lại.')
      setId(''); saved()
      return 'Đã gửi yêu cầu. Đang chờ duyệt.'
    }}>
      <Select name="assignmentId" label="Ca làm việc" value={id} onChange={(event) => setId(event.target.value)} required><option value="">Chọn ca</option>{assignments.data.content.map((item) => <option key={item.id} value={item.id}>{item.workDate} · {item.shiftName}</option>)}</Select>
      {assignment && <p role="status">Cửa sổ ca: {localTime(assignment.windowStart)} – {localTime(assignment.windowEnd)} (giờ Việt Nam)</p>}
      <TimeFields /><Reason />
    </ActionForm>}
  </section>
}

function Corrections({ client, review, revision }: { client: Client; review: boolean; revision: number }) {
  const [page, setPage] = useState(0)
  const [notice, setNotice] = useState('')
  const path = review ? manager : `${own}/corrections`
  const queue = useLoad(useCallback((signal: AbortSignal) => {
    void revision
    return client.attendance<Page<Correction>>(`${path}${query({ page, size: pageSize })}`, 'GET', signal)
  }, [client, path, page, revision]))
  return <section className="attendance-panel" aria-label={review ? 'Duyệt yêu cầu' : 'Lịch sử yêu cầu'}>
    <h2>{review ? 'Duyệt yêu cầu' : 'Lịch sử yêu cầu'}</h2>
    {review && <p>Chỉ hiển thị yêu cầu thuộc các phòng ban bạn quản lý. Quyết định đã gửi không thể sửa.</p>}
    <div className="attendance-actions"><button type="button" onClick={queue.reload} disabled={queue.loading}>Tải lại danh sách</button></div>
    {notice && <p role="status">{notice}</p>}
    <LoadState {...queue} />
    {queue.data && <><Pagination data={queue.data} page={page} setPage={setPage} />
      {!queue.data.content.length && <p className="empty-state">Chưa có yêu cầu trên trang này.</p>}
      {queue.data.content.map((item) => <details key={item.id}>
        <summary>{item.workDate} · {statusLabel[item.status]} · {item.submittedDeviceId ? 'PIN tại kiosk' : 'Tài khoản nhân viên'}{review && ` · ${item.employeeId}`}</summary>
        <dl><dt>Giờ đề xuất (Việt Nam)</dt><dd>{localTime(item.checkIn)} – {localTime(item.checkOut)}</dd><dt>Lý do gửi · {localTime(item.submittedAt)}</dt><dd>{item.reason}</dd>
          {item.decision && <><dt>Lý do duyệt hoặc từ chối · {localTime(item.decision.reviewedAt)}</dt><dd>{item.decision.reason}</dd></>}
        </dl>
        {review && item.status === 'PENDING' && <ActionForm submit="Xác nhận quyết định" action={async (data, signal) => {
          const outcome = field(data, 'outcome') as Decision, reason = field(data, 'reason')
          if (!reason) throw new ApiError('Vui lòng nhập lý do.')
          const result = await client.attendance<Correction>(`${path}/${pathId(item.id)}/decision`, 'POST', signal, { outcome, reason })
          if (result.id !== item.id || result.status !== outcome) throw new ApiError('Không xác nhận được quyết định. Hãy tải lại danh sách.')
          setNotice(`Yêu cầu ${item.workDate}: ${statusLabel[outcome]}.`); queue.reload()
        }}><Select name="outcome" label="Quyết định" defaultValue="" required><option value="">Chọn quyết định</option><option value="APPROVED">Duyệt</option><option value="REJECTED">Từ chối</option></Select><Reason /></ActionForm>}
      </details>)}
    </>}
  </section>
}

export default function AttendanceWorkspace({ session, username, logout, openKiosk }: { session: Session; username: string; logout: (notice?: string) => void; openKiosk: () => void }) {
  const client = useMemo(() => createClient(session, logout), [session, logout])
  const [view, setView] = useState(session.role === 'Manager' ? 'review' : 'history')
  const [revision, setRevision] = useState(0)
  const nav = session.role === 'Manager' ? [['review', 'Duyệt yêu cầu'], ['history', 'Lịch sử cá nhân']] : [['history', 'Lịch sử cá nhân'], ['corrections', 'Điều chỉnh']]
  return <div className="admin-shell"><a className="skip-link" href="#attendance-main">Đến nội dung chính</a><aside className="admin-sidebar">
    <a className="brand" href="#attendance-main">solips<span className="brand-dot">.</span></a><p className="sidebar-description">Chấm công</p>
    <nav aria-label="Điều hướng chấm công">{nav.map(([id, name]) => <button key={id} type="button" aria-current={id === view ? 'page' : undefined} onClick={() => setView(id)}>{name}</button>)}<button type="button" onClick={openKiosk}>Máy chấm công</button></nav>
    <div className="admin-account"><span>{username}</span><small>{session.role}</small><button type="button" onClick={() => logout()}>Đăng xuất</button></div>
  </aside><main id="attendance-main" className="admin-main"><header className="admin-header"><h1>Chấm công</h1><span>Solips</span></header>
    {view === 'history' && <History client={client} />}
    {view === 'corrections' && <><CorrectionRequest client={client} saved={() => setRevision((value) => value + 1)} /><Corrections client={client} review={false} revision={revision} /></>}
    {view === 'review' && <Corrections client={client} review revision={revision} />}
  </main></div>
}
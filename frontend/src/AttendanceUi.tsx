import { useEffect, useRef, useState } from 'react'
import type { FormEvent, ReactNode } from 'react'
import { errorMessage } from './api.ts'
import type { Page } from './api.ts'
import type { Daily } from './attendance.ts'
import './attendance.css'

export function LoadState({ loading, error, reload }: { loading: boolean; error?: string; reload: () => void }) {
  return loading ? <p role="status">Đang tải dữ liệu…</p> : error ? <div className="error-message"><p role="alert">{error}</p><button type="button" onClick={reload}>Thử lại</button></div> : null
}

export function ActionForm({ children, action, submit, reset = true }: {
  children?: ReactNode; action: (data: FormData, signal: AbortSignal) => Promise<string | void>; submit: string; reset?: boolean
}) {
  const request = useRef<AbortController | null>(null)
  const [pending, setPending] = useState(false)
  const [feedback, setFeedback] = useState<{ error: boolean; message: string }>()
  useEffect(() => () => request.current?.abort(), [])
  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (request.current) return
    const form = event.currentTarget, data = new FormData(form)
    for (const secret of form.querySelectorAll<HTMLInputElement>('input[type="password"]')) secret.value = ''
    const controller = new AbortController()
    request.current = controller
    setFeedback(undefined); setPending(true)
    try {
      const message = await action(data, controller.signal)
      if (!controller.signal.aborted) {
        if (reset) form.reset()
        if (message) setFeedback({ error: false, message })
      }
    } catch (error) {
      if (!controller.signal.aborted) setFeedback({ error: true, message: errorMessage(error) })
    } finally {
      request.current = null
      if (!controller.signal.aborted) setPending(false)
    }
  }
  return <form onSubmit={handleSubmit} aria-busy={pending} className="attendance-form"><fieldset disabled={pending}>
    <div className="attendance-fields">{children}</div><button type="submit" className="primary-button">{pending ? 'Đang xử lý…' : submit}</button>
  </fieldset>{feedback && <p role={feedback.error ? 'alert' : 'status'} className={feedback.error ? 'error-message' : undefined}>{feedback.message}</p>}</form>
}

export function Input({ label, name, type = 'text', ...props }: React.InputHTMLAttributes<HTMLInputElement> & { label: string; name: string }) {
  return <label className="field"><span>{label}</span><input name={name} type={type} {...props} /></label>
}
export function Select({ label, name, children, ...props }: React.SelectHTMLAttributes<HTMLSelectElement> & { label: string; name: string }) {
  return <label className="field"><span>{label}</span><select name={name} {...props}>{children}</select></label>
}
export function Reason() {
  return <label className="field"><span>Lý do</span><textarea name="reason" required maxLength={500} rows={2} /></label>
}
export function TimeFields() {
  return <><Input label="Giờ vào (giờ Việt Nam)" name="checkIn" type="datetime-local" required /><Input label="Giờ ra (giờ Việt Nam)" name="checkOut" type="datetime-local" required /></>
}

export function Table({ title, columns, children }: { title: string; columns: string[]; children: ReactNode }) {
  return <div className="table-scroll" tabIndex={0} role="region" aria-label={`Cuộn bảng: ${title}`}><table><caption className="sr-only">{title}</caption><thead><tr>{columns.map((column) => <th key={column} scope="col">{column}</th>)}</tr></thead><tbody>{children}</tbody></table></div>
}
export function DailyTable({ rows }: { rows: Daily[] }) {
  if (!rows.length) return <p className="empty-state">Không có dữ liệu cho ngày đã kết thúc. Hãy thử khoảng ngày khác.</p>
  return <Table title="Kết quả chấm công" columns={['Ngày', 'Nhân viên', 'Làm việc (phút)', 'Đi muộn (phút)', 'Về sớm (phút)', 'Ca vắng', 'Thiếu giờ ra', 'Ngày lễ']}>
    {rows.map((row) => <tr key={row.id}><td>{row.workDate}</td><th scope="row">{row.employeeFullName} · {row.employeeCode}</th><td>{row.workedMinutes}</td><td>{row.lateMinutes}</td><td>{row.earlyLeaveMinutes}</td><td>{row.absentCount}</td><td>{row.missingOut ? 'Có' : 'Không'}</td><td>{row.holiday ? 'Có' : 'Không'}</td></tr>)}
  </Table>
}
export function Pagination({ data, page, setPage }: { data: Page<unknown>; page: number; setPage: (page: number) => void }) {
  return <div className="pagination"><span>{data.totalElements} bản ghi · Trang {data.totalPages ? page + 1 : 0}/{data.totalPages}</span><div>
    <button type="button" disabled={page === 0} onClick={() => setPage(page - 1)}>Trước</button><button type="button" disabled={page + 1 >= data.totalPages} onClick={() => setPage(page + 1)}>Sau</button>
  </div></div>
}
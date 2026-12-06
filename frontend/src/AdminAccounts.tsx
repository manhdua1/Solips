import { useEffect, useRef, useState } from 'react'
import type { FormEvent } from 'react'
import { accountRoles, ApiError, errorMessage } from './api.ts'
import type { Account, AccountPatch, Client, Employee, Page } from './api.ts'

const pageSize = 20
const roleLabels = { Admin: 'Quản trị viên', Manager: 'Quản lý', Employee: 'Nhân viên' }
const dialogTitles = { create: 'Tạo tài khoản', edit: 'Sửa quyền và trạng thái', password: 'Đặt lại mật khẩu', link: 'Liên kết nhân viên' }
type Action = { mode: 'create' } | { mode: 'edit' | 'password' | 'link'; account: Account }
type Field = 'username' | 'password' | 'employeeId'
type FieldErrors = Partial<Record<Field, string>>

function accountError(error: unknown, action: Action, hasEmployee: boolean) {
  if (!(error instanceof ApiError)) return errorMessage(error)
  if (error.status === 409 && action.mode === 'create') return hasEmployee
    ? 'Tên đăng nhập đã được sử dụng hoặc nhân viên đã liên kết với tài khoản khác.'
    : 'Tên đăng nhập đã được sử dụng. Hãy chọn tên khác.'
  if (error.status === 409 && action.mode === 'link') return 'Nhân viên đã liên kết với tài khoản khác hoặc liên kết vừa thay đổi. Hãy kiểm tra và thử lại.'
  if (error.status === 404 && hasEmployee && (action.mode === 'create' || action.mode === 'link')) return 'Tài khoản hoặc hồ sơ nhân viên không còn khả dụng. Hãy tải lại danh sách.'
  return errorMessage(error)
}

function AccountDialog({ action, client, trigger, close, saved }: {
  action: Action; client: Client; trigger: HTMLButtonElement; close: () => void; saved: (notice: string, reauthenticate?: boolean) => void
}) {
  const { mode } = action
  const target = 'account' in action ? action.account : null
  const targetId = target?.id
  const self = target?.isSelf === true
  const [username, setUsername] = useState('')
  const [password, setPassword] = useState('')
  const [role, setRole] = useState<Account['role']>(target?.role ?? 'Employee')
  const [enabled, setEnabled] = useState(target?.enabled ?? true)
  const [employees, setEmployees] = useState<Employee[]>([])
  const [employeeId, setEmployeeId] = useState(target?.employeeId ?? '')
  const [linkedId, setLinkedId] = useState(target?.employeeId ?? '')
  const [loading, setLoading] = useState(mode === 'create' || mode === 'link')
  const [loadError, setLoadError] = useState('')
  const [retry, setRetry] = useState(0)
  const [pending, setPending] = useState(false)
  const [error, setError] = useState('')
  const [fieldErrors, setFieldErrors] = useState<FieldErrors>({})
  const dialog = useRef<HTMLDialogElement>(null)
  const closeButton = useRef<HTMLButtonElement>(null)
  const form = useRef<HTMLFormElement>(null)
  const request = useRef<AbortController | null>(null)

  useEffect(() => {
    const element = dialog.current!
    element.showModal()
    const first = form.current?.querySelector<HTMLElement>('[data-initial-focus]:not(:disabled)') ?? closeButton.current
    first?.focus({ preventScroll: true })
    return () => {
      request.current?.abort()
      request.current = null
      element.close()
      if (trigger.isConnected) trigger.focus({ preventScroll: true })
    }
  }, [trigger])

  useEffect(() => {
    if (mode !== 'create' && mode !== 'link') return
    const controller = new AbortController()
    async function load() {
      setLoading(true)
      setLoadError('')
      try {
        const [options, link] = await Promise.all([
          client.all('employees', controller.signal),
          targetId ? client.adminAccounts.getLink(targetId, controller.signal) : Promise.resolve(null),
        ])
        if (controller.signal.aborted) return
        setEmployees(options)
        if (link) {
          setLinkedId(link.employeeId ?? '')
          setEmployeeId(link.employeeId ?? '')
        }
      } catch (failure) {
        if (!controller.signal.aborted) setLoadError(errorMessage(failure))
      } finally {
        if (!controller.signal.aborted) setLoading(false)
      }
    }
    void load()
    return () => controller.abort()
  }, [client, mode, targetId, retry])

  const needsPassword = mode === 'create' || mode === 'password'
  const noChange = mode === 'edit' ? self || (role === target?.role && enabled === target?.enabled)
    : mode === 'link' && employeeId === linkedId
  const blocked = pending || noChange || (mode === 'link' && (loading || Boolean(loadError)))

  function fieldProps(name: Field, hint?: string) {
    return { 'aria-invalid': fieldErrors[name] ? true : undefined, 'aria-describedby': [hint, fieldErrors[name] && `account-${name}-error`].filter(Boolean).join(' ') || undefined }
  }
  function fieldError(name: Field) {
    return fieldErrors[name] && <p className="field-error" id={`account-${name}-error`}>{fieldErrors[name]}</p>
  }
  function clearField(name: Field) {
    setFieldErrors((current) => ({ ...current, [name]: undefined }))
    setError('')
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (request.current || blocked) return
    const errors: FieldErrors = {}
    if (mode === 'create' && !username.trim()) errors.username = 'Vui lòng nhập tên đăng nhập.'
    if (needsPassword) {
      if (!password.trim()) errors.password = 'Vui lòng nhập mật khẩu.'
      else if ([...password].length < 8) errors.password = 'Mật khẩu phải có ít nhất 8 ký tự.'
      else if (new TextEncoder().encode(password).length > 72) errors.password = 'Mật khẩu không được vượt quá 72 byte UTF-8.'
      else if (password.includes('\0') || /[\uD800-\uDFFF]/u.test(password)) errors.password = 'Mật khẩu chứa ký tự không hợp lệ.'
    }
    setFieldErrors(errors)
    const firstError = Object.keys(errors)[0]
    if (firstError) {
      setError('Vui lòng kiểm tra các trường được đánh dấu.')
      form.current?.querySelector<HTMLElement>(`#account-${firstError}`)?.focus()
      return
    }

    const controller = new AbortController()
    request.current = controller
    setPending(true)
    setError('')
    const { signal } = controller
    let notice = 'Đã lưu thay đổi.'
    let reauthenticate = false
    try {
      if (mode === 'create') {
        await client.adminAccounts.create({ username: username.trim(), password, role, ...(employeeId ? { employeeId } : {}) }, signal)
        notice = 'Đã tạo và kích hoạt tài khoản.'
      } else if (mode === 'edit') {
        const patch: AccountPatch = {}
        if (role !== action.account.role) patch.role = role
        if (enabled !== action.account.enabled) patch.enabled = enabled
        await client.adminAccounts.patch(action.account.id, patch, signal)
      } else if (mode === 'password') {
        await client.adminAccounts.resetPassword(action.account.id, password, signal)
        reauthenticate = self
        notice = self ? 'Đã đổi mật khẩu. Hãy đăng nhập lại bằng mật khẩu mới.' : 'Đã đặt lại mật khẩu. Tài khoản có thể đăng nhập bằng mật khẩu mới.'
      } else {
        await client.adminAccounts.setLink(action.account.id, employeeId || null, signal)
        reauthenticate = self
        notice = employeeId ? 'Đã lưu liên kết nhân viên.' : 'Đã gỡ liên kết nhân viên.'
        if (self) notice += ' Hãy đăng nhập lại để tiếp tục.'
      }
      if (!signal.aborted) saved(notice, reauthenticate)
    } catch (failure) {
      if (signal.aborted) return
      setError(accountError(failure, action, Boolean(employeeId)))
      if (failure instanceof ApiError && failure.status === 409) {
        if (mode === 'create' && !employeeId) setFieldErrors({ username: 'Hãy nhập tên đăng nhập khác.' })
        if (mode === 'link' && employeeId) setFieldErrors({ employeeId: 'Hãy chọn hồ sơ khác hoặc mở lại hộp thoại để kiểm tra liên kết.' })
      }
    } finally {
      if (!signal.aborted) {
        setPassword('')
        setPending(false)
        request.current = null
      }
    }
  }

  const linkedLabel = employees.find((employee) => employee.id === linkedId)
  function dismiss() { if (!request.current) close() }
  return <dialog ref={dialog} className="admin-dialog accounts-dialog" aria-labelledby="account-dialog-title"
    onCancel={(event) => { event.preventDefault(); dismiss() }}>
    <div className="dialog-heading"><h2 id="account-dialog-title">{dialogTitles[mode]}</h2><button ref={closeButton} type="button" aria-disabled={pending} onClick={dismiss}>Đóng</button></div>
    {target && <p>Tài khoản: <strong>{target.username}</strong>{self && ' (bạn)'}</p>}
    {mode === 'password' && <p className="delete-note">Mật khẩu mới có hiệu lực ngay. {self ? 'Bạn sẽ được chuyển về trang đăng nhập sau khi lưu.' : 'Các phiên đăng nhập hiện tại của tài khoản sẽ hết hiệu lực.'}</p>}
    {mode === 'link' && <p className="delete-note">Mỗi hồ sơ nhân viên chỉ có thể liên kết với một tài khoản. {self ? 'Nếu thay đổi liên kết, bạn sẽ cần đăng nhập lại.' : 'Khi liên kết thay đổi, các phiên đăng nhập hiện tại của tài khoản sẽ hết hiệu lực.'}</p>}
    {mode === 'create' && <p className="delete-note">Tài khoản mới được kích hoạt mặc định.</p>}
    {mode === 'edit' && <p className="delete-note">{self ? 'Bạn không thể tự đổi vai trò hoặc vô hiệu hóa tài khoản của mình.' : 'Khi vai trò hoặc trạng thái thay đổi, các phiên đăng nhập hiện tại của tài khoản sẽ hết hiệu lực.'}</p>}
    {loading && <p role="status">Đang tải dữ liệu liên kết...</p>}
    {loadError && <div className="accounts-load-error"><p className="error-message" role="alert">{loadError} {mode === 'create' && 'Bạn vẫn có thể tạo tài khoản không liên kết.'}</p><button type="button" disabled={pending} onClick={() => setRetry((value) => value + 1)}>Tải lại dữ liệu</button></div>}
    <div role="alert" aria-atomic="true">{error && <p className="error-message">{error}</p>}</div>
    <form ref={form} onSubmit={submit} noValidate aria-busy={pending}>
      <fieldset disabled={pending}>
        {mode === 'create' && <div className="field"><label htmlFor="account-username">Tên đăng nhập</label><input data-initial-focus id="account-username" name="username" autoComplete="off" autoCapitalize="none" spellCheck={false} required maxLength={255} value={username} onChange={(event) => { setUsername(event.target.value); clearField('username') }} {...fieldProps('username')} />{fieldError('username')}</div>}
        {needsPassword && <div className="field"><label htmlFor="account-password">{mode === 'password' ? 'Mật khẩu mới' : 'Mật khẩu'}</label><input data-initial-focus id="account-password" name="new-password" type="password" autoComplete="new-password" required value={password} onChange={(event) => { setPassword(event.target.value); clearField('password') }} {...fieldProps('password', 'account-password-rules')} /><p className="delete-note" id="account-password-rules">Ít nhất 8 ký tự, tối đa 72 byte UTF-8.</p>{fieldError('password')}</div>}
        {(mode === 'create' || mode === 'edit') && <div className="field"><label htmlFor="account-role">Vai trò</label><select data-initial-focus id="account-role" name="role" required disabled={self} value={role} onChange={(event) => { setRole(event.target.value as Account['role']); setError('') }}>{accountRoles.map((option) => <option key={option} value={option}>{roleLabels[option]}</option>)}</select></div>}
        {mode === 'edit' && <div className="field"><label htmlFor="account-enabled">Trạng thái tài khoản</label><select id="account-enabled" name="enabled" required disabled={self} value={String(enabled)} onChange={(event) => { setEnabled(event.target.value === 'true'); setError('') }}><option value="true">Đang hoạt động</option><option value="false">Đã vô hiệu hóa</option></select></div>}
        {(mode === 'create' || mode === 'link') && <div className="field"><label htmlFor="account-employee">Hồ sơ nhân viên {mode === 'create' && '(không bắt buộc)'}</label><select id="account-employee" name="employeeId" disabled={loading || Boolean(loadError)} value={employeeId} onChange={(event) => { setEmployeeId(event.target.value); clearField('employeeId') }} {...fieldProps('employeeId')}>
          <option value="">Không liên kết</option>
          {linkedId && !linkedLabel && <option value={linkedId}>Hồ sơ hiện tại không còn khả dụng ({linkedId})</option>}
          {employees.map((employee) => <option key={employee.id} value={employee.id}>{employee.fullName} ({employee.code})</option>)}
        </select>{fieldError('employeeId')}</div>}
      </fieldset>
      {!loading && !loadError && noChange && !self && <p className="delete-note">Hãy thay đổi một giá trị để lưu.</p>}
      {!loading && !loadError && noChange && self && mode === 'link' && <p className="delete-note">Hãy thay đổi liên kết để lưu.</p>}
      <div className="dialog-actions"><button type="button" aria-disabled={pending} onClick={dismiss}>Hủy</button><button type="submit" disabled={blocked} className="primary-button">{pending ? 'Đang lưu...' : mode === 'create' ? 'Tạo tài khoản' : mode === 'password' ? 'Đặt lại mật khẩu' : 'Lưu thay đổi'}</button></div>
    </form>
    {pending && <p role="status" className="delete-note">Đang lưu, vui lòng chờ.</p>}
  </dialog>
}

export default function AdminAccounts({ client, reauthenticate }: { client: Client; reauthenticate: (notice: string) => void }) {
  const [page, setPage] = useState(0)
  const [data, setData] = useState<Page<Account> | null>(null)
  const [loading, setLoading] = useState(true)
  const [reload, setReload] = useState(0)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const [editor, setEditor] = useState<{ action: Action; trigger: HTMLButtonElement } | null>(null)

  useEffect(() => {
    const controller = new AbortController()
    async function load() {
      setLoading(true)
      setError('')
      try {
        const result = await client.adminAccounts.list(page, pageSize, controller.signal)
        if (controller.signal.aborted) return
        if (page > 0 && page >= result.totalPages) { setPage(Math.max(0, result.totalPages - 1)); return }
        setData(result)
      } catch (failure) {
        if (!controller.signal.aborted) setError(errorMessage(failure))
      } finally {
        if (!controller.signal.aborted) setLoading(false)
      }
    }
    void load()
    return () => controller.abort()
  }, [client, page, reload])

  function open(action: Action, trigger: HTMLButtonElement) { setNotice(''); setEditor({ action, trigger }) }
  function saved(message: string, signInAgain = false) {
    setEditor(null)
    if (signInAgain) reauthenticate(message)
    else {
      setNotice(message)
      setReload((value) => value + 1)
    }
  }

  return <section aria-labelledby="accounts-title">
    <div className="resource-heading"><h2 id="accounts-title">Danh sách tài khoản</h2><div className="resource-tools">
      <button type="button" aria-disabled={loading} onClick={() => { if (!loading) setReload((value) => value + 1) }}>Tải lại</button>
      <button type="button" className="primary-button" onClick={(event) => open({ mode: 'create' }, event.currentTarget)}>Tạo tài khoản</button>
    </div></div>
    <div role="status" className="resource-status">{notice || (loading ? 'Đang tải danh sách...' : '')}</div>
    {error && <p role="alert" className="error-message">{error}</p>}
    {data && <><div className="table-scroll" tabIndex={0} role="region" aria-label="Danh sách tài khoản, cuộn ngang nếu cần" aria-busy={loading}>
      <table><caption className="sr-only">Tài khoản, trang {data.page + 1}</caption><thead><tr><th scope="col">Tên đăng nhập</th><th scope="col">Vai trò</th><th scope="col">Trạng thái</th><th scope="col">Liên kết nhân viên</th><th scope="col">Thao tác</th></tr></thead>
        <tbody>{data.content.map((account) => <tr key={account.id}>
          <th scope="row">{account.username}{account.isSelf && ' (bạn)'}</th><td>{roleLabels[account.role]}</td><td><span className="status-badge">{account.enabled ? 'Đang hoạt động' : 'Đã vô hiệu hóa'}</span></td><td>{account.employeeId ? 'Đã liên kết' : 'Chưa liên kết'}</td>
          <td><div className="row-actions account-row-actions">
            {!account.isSelf && <button type="button" aria-label={`Sửa quyền và trạng thái của ${account.username}`} onClick={(event) => open({ mode: 'edit', account }, event.currentTarget)}>Sửa quyền và trạng thái</button>}
            <button type="button" aria-label={`Đặt lại mật khẩu cho ${account.username}`} onClick={(event) => open({ mode: 'password', account }, event.currentTarget)}>Đặt lại mật khẩu</button>
            <button type="button" aria-label={`Liên kết nhân viên cho ${account.username}`} onClick={(event) => open({ mode: 'link', account }, event.currentTarget)}>Liên kết nhân viên</button>
          </div></td>
        </tr>)}</tbody>
      </table>
    </div>
      {!data.content.length && !loading && <p className="empty-state">Chưa có tài khoản nào.</p>}
      <nav className="pagination" aria-label="Phân trang tài khoản"><span>{data.totalElements} tài khoản · Trang {data.totalPages ? data.page + 1 : 0}/{data.totalPages}</span><div>
        <button type="button" aria-disabled={loading || page === 0} onClick={() => { if (!loading && page > 0) setPage(page - 1) }}>Trước</button>
        <button type="button" aria-disabled={loading || page + 1 >= data.totalPages} onClick={() => { if (!loading && page + 1 < data.totalPages) setPage(page + 1) }}>Sau</button>
      </div></nav>
    </>}
    {editor && <AccountDialog {...editor} client={client} close={() => setEditor(null)} saved={saved} />}
  </section>
}

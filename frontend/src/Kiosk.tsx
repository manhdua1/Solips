import { useEffect, useRef, useState } from 'react'
import type { FormEvent } from 'react'
import './kiosk.css'
import { faceServiceFailure, KioskError, lightingMessage, multiFaceMessage, recognizeKiosk } from './kiosk-api.ts'
import { cameraFailure, hasLiveKioskVideo, openKioskCamera } from './kiosk-camera.ts'
import type { CameraFailure } from './kiosk-camera.ts'
import type { KioskReason, KioskResult } from './kiosk-api.ts'
import { captureKioskFrame, startKioskRecognitionLoop } from './kiosk-recognition-loop.ts'
import KioskAttendance from './KioskAttendance.tsx'
import { createKioskScanner } from './kiosk-scan.ts'
import type { ScanOutcome } from './kiosk-scan.ts'

const recognitionMessages: Record<KioskReason, string> = {
  MATCHED: 'Nhận diện khớp (demo, không ghi nhận chấm công)',
  NO_FACE: 'Đang chờ khuôn mặt…',
  MULTIPLE_FACES: multiFaceMessage,
  FACE_TOO_SMALL: 'Hãy đến gần camera hơn.',
  IMAGE_BLURRY: 'Ảnh bị mờ. Giữ yên và kiểm tra ống kính.',
  ILLUMINATION_POOR: lightingMessage,
  NO_ENROLLED_SAMPLES: 'Chưa có mẫu khuôn mặt đã đăng ký. Nhờ quản trị viên kiểm tra rồi thử lại.',
  UNKNOWN: 'Chưa nhận diện được khuôn mặt (demo).',
  AMBIGUOUS: 'Kết quả nhận diện chưa rõ ràng (demo).',
}

const cameraMessages: Record<CameraFailure, [string, string]> = {
  denied: ['Cần cấp quyền camera', 'Cho phép camera trong cài đặt trang web và hệ điều hành, sau đó thử lại.'],
  'not-found': ['Không tìm thấy camera', 'Kiểm tra kết nối camera, sau đó thử lại để dùng camera mặc định.'],
  busy: ['Không thể sử dụng camera', 'Đóng ứng dụng hoặc thẻ khác đang dùng camera, sau đó thử lại.'],
  ended: ['Camera đã ngắt kết nối', 'Kiểm tra kết nối và quyền camera, sau đó thử lại.'],
  error: ['Lỗi kết nối camera', 'Kiểm tra thiết bị camera rồi thử lại.'],
  unsupported: ['Không thể mở camera', 'Mở trang qua HTTPS hoặc localhost bằng trình duyệt có hỗ trợ camera.'],
}

export interface KioskProps {
  onExit: () => void
  authenticated?: boolean
  role?: string
}

export function FaceMark({ className = '' }: { className?: string }) {
  return (
    <svg className={className} viewBox="0 0 200 220" fill="none" aria-hidden="true">
      <path className="frame" d="M48 24H24v32m128-32h24v32M24 164v32h24m104 0h24v-32" />
      <path className="face" d="M61 91c0-34 15-52 39-52s39 18 39 52v18c0 34-18 59-39 59s-39-25-39-59V91Z" />
      <path className="face" d="M80 96h1m38 0h1m-20 4-4 21h9m-20 17c10 7 20 7 30 0M55 188c11-9 27-14 45-14s34 5 45 14" />
      <path className="guide" d="M7 110h186M100 8v204" />
    </svg>
  )
}

function formatVietnameseClock(date: Date) {
  const hours = String(date.getHours()).padStart(2, '0')
  const minutes = String(date.getMinutes()).padStart(2, '0')
  const seconds = String(date.getSeconds()).padStart(2, '0')
  const timeString = `${hours}:${minutes}:${seconds}`

  const daysOfWeek = ['Chủ Nhật', 'Thứ Hai', 'Thứ Ba', 'Thứ Tư', 'Thứ Năm', 'Thứ Sáu', 'Thứ Bảy']
  const dayName = daysOfWeek[date.getDay()]
  const day = String(date.getDate()).padStart(2, '0')
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const year = date.getFullYear()
  const dateString = `${dayName}, ngày ${day}/${month}/${year}`

  return { timeString, dateString }
}

export default function Kiosk({ onExit, authenticated }: KioskProps) {
  const [mode, setMode] = useState<'demo' | 'attendance' | null>(null)
  const [scanner, setScanner] = useState<ReturnType<typeof createKioskScanner> | null>(null)
  const [scanOutcome, setScanOutcome] = useState<ScanOutcome | null>(null)
  const [scanError, setScanError] = useState('')
  const [scanBusy, setScanBusy] = useState(false)
  const [scanOutage, setScanOutage] = useState('')
  const [retryAfter, setRetryAfter] = useState({ demo: 0, attendance: 0 })
  const scanAction = useRef<AbortController | null>(null)
  const scanPending = scanOutcome?.kind === 'uncertain'
  const [status, setStatus] = useState<'idle' | 'checking' | 'blocked' | 'requesting' | 'active' | CameraFailure>('idle')
  const [isMirrored, setIsMirrored] = useState(true)
  const [isFullscreen, setIsFullscreen] = useState(() => (typeof document !== 'undefined' ? Boolean(document.fullscreenElement) : false))
  const [devices, setDevices] = useState<MediaDeviceInfo[]>([])
  const [selectedDeviceId, setSelectedDeviceId] = useState('')
  const [currentTime, setCurrentTime] = useState(() => new Date())
  const retryAt = mode ? retryAfter[mode] : 0
  const retrySeconds = Math.max(0, Math.ceil((retryAt - currentTime.getTime()) / 1000))
  const [videoResolution, setVideoResolution] = useState<{ width: number; height: number } | null>(null)
  const [retryCount, setRetryCount] = useState(0)

  const videoRef = useRef<HTMLVideoElement | null>(null)
  const cameraSession = useRef<AbortController | null>(null)
  const [recognition, setRecognition] = useState<KioskResult | null>(null)
  const [recognitionError, setRecognitionError] = useState('')
  const [recognitionRetry, setRecognitionRetry] = useState(0)
  const loopRef = useRef<ReturnType<typeof startKioskRecognitionLoop> | null>(null)
  const drainRef = useRef<Promise<void>>(Promise.resolve())

  const stopRecognition = () => {
    if (loopRef.current) {
      loopRef.current.stop()
      drainRef.current = loopRef.current.drained
      loopRef.current = null
    }
  }

  useEffect(() => {
    let disposed = false
    if (status === 'active' && mode === 'demo' && !recognitionError && Date.now() >= retryAfter.demo) {
      void drainRef.current.then(() => {
        if (disposed || cameraSession.current?.signal.aborted !== false) return
        const loop = startKioskRecognitionLoop({
          encode: (signal) => captureKioskFrame(videoRef.current, signal),
          recognize: recognizeKiosk,
          result: setRecognition,
          paused: (failure) => {
            if (failure instanceof KioskError && failure.retryAfter) {
              const deadline = Date.now() + failure.retryAfter * 1000
              setRetryAfter((previous) => ({ ...previous, demo: deadline }))
            }
            setRecognition(null)
            setRecognitionError(failure instanceof KioskError ? failure.message : 'Không thể nhận diện. Vui lòng thử lại.')
          },
        })
        loopRef.current = loop
      })
    }
    return () => {
      disposed = true
      stopRecognition()
    }
  }, [mode, status, selectedDeviceId, retryCount, recognitionError, recognitionRetry, retryAfter.demo])

  useEffect(() => () => scanAction.current?.abort(), [])

  const connectAttendance = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const form = event.currentTarget
    const key = String(new FormData(form).get('key') ?? '').trim()
    form.reset()
    if (!key) {
      setScanError('Vui lòng nhập khóa thiết bị.')
      return
    }
    setScanError('')
    setScanner(createKioskScanner(key))
    setStatus('checking')
    setMode('attendance')
  }

  const stopMode = () => {
    if (scanAction.current || scanner?.hasPendingReceipt) return
    stopRecognition()
    cameraSession.current?.abort()
    setMode(null)
    setScanner(null)
    setStatus('idle')
    setVideoResolution(null)
    setScanOutcome(null)
    setScanError('')
    setScanOutage('')
    setRecognition(null)
  }

  const runScan = async (recover: boolean) => {
    if (!scanner || scanAction.current || (recover ? !scanner.hasPendingReceipt : scanner.hasPendingReceipt || status !== 'active' || Date.now() < retryAt)) return
    const cameraSignal = cameraSession.current?.signal
    const video = videoRef.current
    if (!recover && (!cameraSignal || cameraSignal.aborted || !hasLiveKioskVideo(video?.srcObject))) return
    const action = new AbortController()
    scanAction.current = action
    setScanBusy(true)
    setScanError('')
    if (!recover) {
      setScanOutcome(null)
      setScanOutage('')
    }
    try {
      if (recover) setScanOutcome(await scanner.recover(action.signal))
      else if (cameraSignal) {
        const captureSignal = AbortSignal.any([action.signal, cameraSignal])
        const frame = await captureKioskFrame(video, captureSignal)
        if (captureSignal.aborted || !hasLiveKioskVideo(video?.srcObject)) return
        if (!frame) throw new KioskError('Camera chưa có khung hình. Vui lòng thử lại.')
        // Once dispatched, losing the camera must not abort receipt recovery.
        setScanOutcome(await scanner.scan(frame, action.signal))
      }
    } catch (failure) {
      if (!action.signal.aborted) {
        if (failure instanceof KioskError && (faceServiceFailure(failure.status, failure.code) || failure.code === 1038 || failure.code === 1039)) {
          if (failure.retryAfter) {
            const deadline = Date.now() + failure.retryAfter * 1000
            setRetryAfter((previous) => ({ ...previous, attendance: deadline }))
          }
          setScanOutage(failure.message)
        } else {
          if (failure instanceof KioskError && (failure.status === 401 || failure.status === 403)) {
            cameraSession.current?.abort()
            setVideoResolution(null)
            setStatus('blocked')
          }
          setScanError(failure instanceof KioskError ? failure.message : 'Không thể chấm công. Vui lòng kiểm tra camera.')
        }
      }
    } finally {
      scanAction.current = null
      if (!action.signal.aborted) setScanBusy(false)
    }
  }

  const restartCamera = (deviceId = status === 'not-found' ? '' : selectedDeviceId) => {
    if (scanAction.current || scanner?.hasPendingReceipt) return
    stopRecognition()
    cameraSession.current?.abort()
    setStatus(mode === 'attendance' ? 'checking' : 'requesting')
    setScanError('')
    setRecognition(null)
    setVideoResolution(null)
    setSelectedDeviceId(deviceId)
    setRetryCount((count) => count + 1)
  }

  const exitKiosk = () => {
    if (scanAction.current) return
    stopRecognition()
    cameraSession.current?.abort()
    onExit()
  }

  // Real-time digital clock tick
  useEffect(() => {
    const timer = setInterval(() => {
      setCurrentTime(new Date())
    }, 1000)
    return () => clearInterval(timer)
  }, [])

  // Sync fullscreen state
  useEffect(() => {
    const handleFullscreenChange = () => {
      setIsFullscreen(Boolean(document.fullscreenElement))
    }
    document.addEventListener('fullscreenchange', handleFullscreenChange)
    return () => document.removeEventListener('fullscreenchange', handleFullscreenChange)
  }, [])

  useEffect(() => {
    const media = navigator.mediaDevices
    if (status !== 'active' || !media?.enumerateDevices) return
    let generation = 0
    let disposed = false
    async function refreshDevices() {
      const request = ++generation
      try {
        const allDevices = await media.enumerateDevices()
        if (!disposed && request === generation) setDevices(allDevices.filter((d) => d.kind === 'videoinput'))
      } catch {
        // Enumeration can fail independently of the live camera.
      }
    }
    void refreshDevices()
    media.addEventListener?.('devicechange', refreshDevices)
    return () => {
      disposed = true
      media.removeEventListener?.('devicechange', refreshDevices)
    }
  }, [status])

  useEffect(() => {
    if (!mode) return
    const session = new AbortController()
    const { signal } = session
    const video = videoRef.current
    cameraSession.current = session
    signal.addEventListener('abort', () => { if (video) video.srcObject = null }, { once: true })

    async function initCamera() {
      if (mode === 'attendance') {
        if (!scanner) return
        try {
          await scanner.checkStatus(signal)
        } catch (failure) {
          if (!signal.aborted) {
            setStatus('blocked')
            setScanError(failure instanceof KioskError ? failure.message : 'Không thể kiểm tra thiết bị.')
          }
          return
        }
        if (signal.aborted) return
      }
      const media = navigator.mediaDevices
      if (!media?.getUserMedia) {
        setStatus('unsupported')
        return
      }
      setStatus('requesting')
      try {
        const stream = await openKioskCamera(media, selectedDeviceId, signal, () => {
          stopRecognition()
          session.abort()
          setRecognition(null)
          setVideoResolution(null)
          setStatus('ended')
        })
        if (!stream || signal.aborted) return
        if (video) video.srcObject = stream
        setStatus('active')
      } catch (failure) {
        if (!signal.aborted) setStatus(cameraFailure(failure))
      }
    }

    void initCamera()
    return () => session.abort()
  }, [mode, scanner, selectedDeviceId, retryCount])

  const handleLoadedMetadata = () => {
    const video = videoRef.current
    if (video?.videoWidth && video.videoHeight && hasLiveKioskVideo(video.srcObject)) {
      setVideoResolution({ width: video.videoWidth, height: video.videoHeight })
    }
  }

  const toggleFullscreen = async () => {
    try {
      if (!document.fullscreenElement) {
        if (document.documentElement.requestFullscreen) {
          await document.documentElement.requestFullscreen()
        }
      } else {
        if (document.exitFullscreen) {
          await document.exitFullscreen()
        }
      }
    } catch {
      // User gesture restrictions or unsupported fullscreen
    }
  }

  const { timeString, dateString } = formatVietnameseClock(currentTime)
  const cameraIssue = status in cameraMessages ? cameraMessages[status as CameraFailure] : undefined

  return (
    <div className="kiosk-root" role="region" aria-label="Máy chấm công nhận diện khuôn mặt">
      {/* Header bar */}
      <header className="kiosk-header">
        <div className="kiosk-header-brand">
          <FaceMark className="kiosk-brand-mark" />
          <div className="kiosk-brand-text">
            <span className="kiosk-brand-title">
              solips<span className="brand-dot">.</span>
            </span>
            <span className="kiosk-brand-sub">Máy chấm công</span>
          </div>
        </div>

        {/* Digital real-time clock */}
        <div
          className="kiosk-clock-panel"
          aria-label={`Thời gian hiện tại: ${timeString}, ${dateString}`}
        >
          <div className="kiosk-clock-time">{timeString}</div>
          <div className="kiosk-clock-date">{dateString}</div>
        </div>

        {/* Quick action buttons */}
        <div className="kiosk-header-actions">
          <button
            type="button"
            className="kiosk-action-btn"
            onClick={toggleFullscreen}
            aria-label={isFullscreen ? 'Thu nhỏ toàn màn hình' : 'Mở toàn màn hình'}
            aria-pressed={isFullscreen}
            title={isFullscreen ? 'Thu nhỏ toàn màn hình' : 'Toàn màn hình'}
          >
            {isFullscreen ? (
              <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                <path d="M8 3v3a2 2 0 0 1-2 2H3m18 0h-3a2 2 0 0 1-2-2V3m0 18v-3a2 2 0 0 1 2-2h3M3 16h3a2 2 0 0 1 2 2v3" />
              </svg>
            ) : (
              <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                <path d="M8 3H5a2 2 0 0 0-2 2v3m18 0V5a2 2 0 0 0-2-2h-3m0 18h3a2 2 0 0 0 2-2v-3M3 16v3a2 2 0 0 0 2 2h3" />
              </svg>
            )}
            <span className="action-text">{isFullscreen ? 'Thu nhỏ' : 'Toàn màn hình'}</span>
          </button>

          <button
            type="button"
            className="kiosk-action-btn kiosk-action-btn--primary"
            onClick={exitKiosk}
            disabled={scanBusy}
            aria-label={authenticated ? 'Quay lại trang làm việc' : 'Đăng nhập'}
          >
            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
              <path d="M15 3h4a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2h-4M10 17l5-5-5-5M15 12H3" />
            </svg>
            <span className="action-text">{authenticated ? 'Về trang làm việc' : 'Đăng nhập'}</span>
          </button>
        </div>
      </header>

      {/* Main Viewport Content */}
      <main className="kiosk-main">
        <h1 className="sr-only">Camera máy chấm công</h1>
        {/* Status announcement badge */}
        <div className="kiosk-status-strip" role="status" aria-live="polite">
          <span
            className={`status-indicator-dot status-indicator-dot--${status === 'active' ? 'active' : status === 'requesting' || status === 'checking' ? 'busy' : 'alert'}`}
            aria-hidden="true"
          />
          <span className="status-indicator-text">
            {status === 'idle' && 'Camera đang tắt'}
            {status === 'checking' && 'Đang kiểm tra thiết bị chấm công…'}
            {status === 'blocked' && 'Camera chấm công chưa được mở'}
            {status === 'active' && 'Camera đã kết nối'}
            {status === 'requesting' && 'Đang kích hoạt camera…'}
            {cameraIssue?.[0]}
          </span>
        </div>

        {mode === null && (
          <section className="kiosk-recognition" aria-label="Chọn chế độ camera">
            <form className="kiosk-mode-form" onSubmit={connectAttendance} autoComplete="off">
              <label htmlFor="kiosk-scan-key">Khóa thiết bị chấm công</label>
              <input id="kiosk-scan-key" className="kiosk-select" name="key" type="password" required autoComplete="off"
                aria-invalid={!!scanError} aria-describedby={scanError ? 'kiosk-scan-key-error' : undefined} />
              <button className="kiosk-retry-btn" type="submit">Kiểm tra thiết bị và mở camera</button>
            </form>
            {scanError && <p id="kiosk-scan-key-error" role="alert">{scanError}</p>}
            <button className="kiosk-retry-btn" type="button" onClick={() => { setStatus('requesting'); setMode('demo') }}>
              Mở demo nhận diện (không lưu chấm công)
            </button>
          </section>
        )}
        {mode === 'attendance' && (
          <section className={`kiosk-recognition ${scanOutcome?.kind === 'recorded' ? 'kiosk-recognition--success' : ''}`} aria-label="Chấm công bằng khuôn mặt">
            <p className="kiosk-recognition-message" role="status" aria-atomic="true">
              {scanBusy ? 'Đang xác nhận kết quả chấm công…' : scanPending ? 'Chưa xác nhận được lượt chấm công. Hãy kiểm tra lại kết quả, không gửi ảnh mới. Nếu vẫn chưa có kết quả, hãy báo quản trị viên.' : scanOutcome?.kind === 'recorded' ? 'Đã ghi nhận chấm công.' : !scanOutage && status === 'active' && 'Nhìn thẳng vào camera rồi bấm Chấm công.'}
            </p>
            {scanError && <p role="alert">{scanError}</p>}
            {scanOutage && <p role="alert">{scanOutage} Lần này chưa ghi nhận chấm công.</p>}
            {!scanOutage && retrySeconds > 0 && <p role="status">Vui lòng đợi trước khi thử chấm công lại.</p>}
            {scanPending && <p className="kiosk-demo-notice">Mã yêu cầu: <code>{scanOutcome.requestId}</code>. Chỉ có thể kiểm tra lại tại đây khi chưa rời màn hình.</p>}
            {scanPending ? (
              <button className="kiosk-retry-btn" type="button" disabled={scanBusy} onClick={() => void runScan(true)}>Kiểm tra lại kết quả</button>
            ) : status === 'active' && (
              <button className="kiosk-retry-btn" type="button" disabled={scanBusy || retrySeconds > 0} onClick={() => void runScan(false)}>{scanOutage ? 'Thử chấm công lại' : 'Chấm công'}</button>
            )}
            {!scanPending && status === 'blocked' && (
              <button className="kiosk-retry-btn" type="button" disabled={scanBusy} onClick={() => restartCamera()}>Kiểm tra lại thiết bị</button>
            )}
          </section>
        )}
        {mode === 'demo' && <section
          className={`kiosk-recognition ${recognition?.success ? 'kiosk-recognition--success' : ''}`}
          aria-label="Kết quả nhận diện demo"
        >
          <p className="kiosk-recognition-message" role="status" aria-live="polite" aria-atomic="true">
            {status !== 'active' ? 'Nhận diện sẽ bắt đầu khi camera sẵn sàng.' : recognitionError || (recognition ? recognitionMessages[recognition.reason] : 'Đang chờ khuôn mặt…')}
          </p>
          <p className="kiosk-demo-notice">Chỉ kiểm tra nhận diện, không lưu chấm công</p>
          {status === 'active' && (recognitionError || recognition?.reason === 'NO_ENROLLED_SAMPLES') && (
            <button
              type="button"
              className="kiosk-retry-btn"
              disabled={retrySeconds > 0}
              onClick={() => {
                if (Date.now() < retryAt) return
                stopRecognition()
                setRecognitionError('')
                setRecognitionRetry((count) => count + 1)
              }}
            >
              Thử lại nhận diện
            </button>
          )}
        </section>}

        {mode && !scanPending && (
          <button className="kiosk-tool-btn" type="button" disabled={scanBusy} onClick={stopMode}>Dừng và đổi chế độ</button>
        )}

        {/* Camera Viewport Area */}
        <div className="kiosk-viewport-container" hidden={!mode || status === 'blocked' || status === 'checking'}>
          <div className="kiosk-viewport">
            <video
              ref={videoRef}
              autoPlay
              playsInline
              muted
              onLoadedMetadata={handleLoadedMetadata}
              className={`kiosk-video ${isMirrored ? 'kiosk-video--mirrored' : ''}`}
              aria-label="Khung hình camera máy chấm công"
            />

            {/* Face alignment reticle HUD */}
            {status === 'active' && (
              <div className="kiosk-hud" aria-hidden="true">
                <div className="kiosk-reticle">
                  {/* Corner bracket markers */}
                  <span className="reticle-corner reticle-corner--tl" />
                  <span className="reticle-corner reticle-corner--tr" />
                  <span className="reticle-corner reticle-corner--bl" />
                  <span className="reticle-corner reticle-corner--br" />

                  <div className="reticle-face-oval" />
                </div>
              </div>
            )}

            {/* Connecting State */}
            {status === 'requesting' && (
              <div className="kiosk-state-panel" role="status">
                <h2 className="kiosk-state-title">Đang kích hoạt camera…</h2>
                <p className="kiosk-state-desc">
                  Vui lòng bấm Cho phép (Allow) nếu trình duyệt hiển thị hộp thoại yêu cầu quyền camera.
                </p>
              </div>
            )}

            {/* Camera Error or Permission Denied State */}
            {cameraIssue && (
              <div className="kiosk-state-panel kiosk-state-panel--error" role="alert">
                <div className="kiosk-error-icon" aria-hidden="true">
                  <svg width="46" height="46" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
                    <line x1="1" y1="1" x2="23" y2="23" />
                    <path d="M21 21H3a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h3m3-3h6l2 3h4a2 2 0 0 1 2 2v9.34m-7.72-2.06a4 4 0 1 1-5.56-5.56" />
                  </svg>
                </div>
                <h2 className="kiosk-state-title">{cameraIssue[0]}</h2>
                <p className="kiosk-state-desc">{cameraIssue[1]}</p>
                {status !== 'unsupported' && !scanPending && (
                  <button
                    type="button"
                    className="kiosk-retry-btn"
                    disabled={scanBusy}
                    onClick={() => restartCamera()}
                  >
                    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                      <path d="M21.5 2v6h-6M21.34 15.57a10 10 0 1 1-.57-8.38l5.67-5.67" />
                    </svg>
                    <span>Thử lại kết nối</span>
                  </button>
                )}
              </div>
            )}
          </div>
        </div>

        {/* Camera Toolbar */}
        {mode && status === 'active' && <div className="kiosk-toolbar">
          <div className="kiosk-toolbar-group">
            {devices.length > 1 && (
              <div className="kiosk-device-select-wrapper">
                <label htmlFor="kiosk-camera-select" className="kiosk-toolbar-label">
                  <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                    <path d="M23 19a2 2 0 0 1-2 2H3a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h4l2-3h6l2 3h4a2 2 0 0 1 2 2z" />
                    <circle cx="12" cy="13" r="4" />
                  </svg>
                  <span>Camera:</span>
                </label>
                <select
                  id="kiosk-camera-select"
                  value={selectedDeviceId}
                  disabled={scanBusy || scanPending}
                  onChange={(e) => restartCamera(e.target.value)}
                  className="kiosk-select"
                  aria-label="Chọn thiết bị camera đầu vào"
                >
                  <option value="">Camera mặc định</option>
                  {devices.map((device, idx) => (
                    <option key={device.deviceId || idx} value={device.deviceId}>
                      {device.label || `Camera ${idx + 1}`}
                    </option>
                  ))}
                </select>
              </div>
            )}
          </div>

          <div className="kiosk-toolbar-group">
            <button
              type="button"
              className={`kiosk-tool-btn ${isMirrored ? 'kiosk-tool-btn--active' : ''}`}
              onClick={() => setIsMirrored((prev) => !prev)}
              aria-pressed={isMirrored}
              title={isMirrored ? 'Đang bật chế độ gương' : 'Đang tắt chế độ gương'}
            >
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                <path d="m14 18 4-4-4-4" />
                <path d="M18 14H10a4 4 0 0 1-4-4V6" />
                <path d="M10 6 6 10l4 4" />
              </svg>
              <span>{isMirrored ? 'Lật gương: Bật' : 'Lật gương: Tắt'}</span>
            </button>

            <button
              type="button"
              className="kiosk-tool-btn"
              onClick={() => restartCamera()}
              disabled={scanBusy || scanPending}
              title="Khởi động lại luồng camera"
              aria-label="Khởi động lại luồng camera"
            >
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                <path d="M21.5 2v6h-6M21.34 15.57a10 10 0 1 1-.57-8.38l5.67-5.67" />
              </svg>
              <span>Làm mới camera</span>
            </button>
          </div>
        </div>}

        {/* Instructions for employees */}
        <section className="kiosk-instructions" aria-labelledby="instructions-heading">
          <h2 id="instructions-heading" className="sr-only">Hướng dẫn sử dụng camera</h2>

          <div className="instruction-card">
            <span className="instruction-icon" aria-hidden="true">
              <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
                <path d="M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2" />
                <circle cx="12" cy="7" r="4" />
              </svg>
            </span>
            <div className="instruction-details">
              <strong>Nhìn thẳng vào camera</strong>
              <span>Giữ khuôn mặt ở giữa, cách 50–70 cm</span>
            </div>
          </div>

          <div className="instruction-card">
            <span className="instruction-icon" aria-hidden="true">
              <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
                <circle cx="6" cy="15" r="4" />
                <circle cx="18" cy="15" r="4" />
                <path d="M14 15a2 2 0 0 0-4 0" />
                <path d="M2.5 13 4 7c.3-1.2 1.3-2 2.5-2h11c1.2 0 2.2.8 2.5 2l1.5 6" />
              </svg>
            </span>
            <div className="instruction-details">
              <strong>Kiểm tra khung hình</strong>
              <span>{mode === 'demo' ? 'Nhận diện tự động, không lưu chấm công' : 'Chấm công chỉ được ghi nhận sau khi máy chủ xác nhận'}</span>
            </div>
          </div>

          <div className="instruction-card">
            <span className="instruction-icon" aria-hidden="true">
              <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
                <circle cx="12" cy="12" r="5" />
                <line x1="12" y1="1" x2="12" y2="3" />
                <line x1="12" y1="21" x2="12" y2="23" />
                <line x1="4.22" y1="4.22" x2="5.64" y2="5.64" />
                <line x1="18.36" y1="18.36" x2="19.78" y2="19.78" />
                <line x1="1" y1="12" x2="3" y2="12" />
                <line x1="21" y1="12" x2="23" y2="12" />
                <line x1="4.22" y1="19.78" x2="5.64" y2="18.36" />
                <line x1="18.36" y1="5.64" x2="19.78" y2="4.22" />
              </svg>
            </span>
            <div className="instruction-details">
              <strong>Đảm bảo đủ ánh sáng</strong>
              <span>Tránh ánh sáng ngược chói hoặc góc tối</span>
            </div>
          </div>
        </section>
        <KioskAttendance />
      </main>

      {/* Kiosk Footer */}
      <footer className="kiosk-footer">
        <div className="kiosk-system-badge">
          <span
            className={`system-status-dot system-status-dot--${status === 'active' ? 'ready' : status === 'requesting' ? 'busy' : 'offline'}`}
            aria-hidden="true"
          />
          <span>{status === 'active' ? 'Camera đã kết nối' : status === 'requesting' || status === 'checking' ? 'Đang chuẩn bị…' : 'Chưa kết nối'}</span>
        </div>
        <div className="kiosk-meta">
          <span>Solips FaceMark Kiosk</span>
          {videoResolution && <span>• {videoResolution.width} × {videoResolution.height} px</span>}
        </div>
      </footer>
    </div>
  )
}

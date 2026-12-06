export type CameraFailure = 'denied' | 'not-found' | 'busy' | 'ended' | 'error' | 'unsupported'

export function cameraFailure(error: unknown): CameraFailure {
  const name = error && typeof error === 'object' && 'name' in error ? error.name : undefined
  switch (name) {
    case 'NotAllowedError': case 'PermissionDeniedError': case 'SecurityError': return 'denied'
    case 'NotFoundError': case 'DevicesNotFoundError': case 'OverconstrainedError': case 'ConstraintNotSatisfiedError': return 'not-found'
    case 'NotReadableError': case 'TrackStartError': case 'AbortError': return 'busy'
    default: return 'error'
  }
}

export function hasLiveKioskVideo(stream: HTMLMediaElement['srcObject'] | undefined): boolean {
  const tracks = stream && 'getVideoTracks' in stream ? stream.getVideoTracks() : []
  return tracks.length > 0 && tracks.every((track) => track.readyState === 'live')
}

export async function openKioskCamera(
  media: Pick<MediaDevices, 'getUserMedia'>,
  deviceId: string,
  signal: AbortSignal,
  ended: () => void,
): Promise<MediaStream | null> {
  signal.throwIfAborted()
  const stream = await media.getUserMedia({
    video: deviceId ? { deviceId: { exact: deviceId } } : { facingMode: 'user', width: { ideal: 1280 }, height: { ideal: 720 } },
    audio: false,
  })
  const tracks = stream.getTracks()
  const videoTracks = stream.getVideoTracks()
  let closed = false
  function close() {
    closed = true
    signal.removeEventListener('abort', close)
    videoTracks.forEach((track) => track.removeEventListener('ended', onEnded))
    tracks.forEach((track) => track.stop())
  }
  function onEnded() {
    if (closed) return
    close()
    ended()
  }

  // A permission prompt can resolve after its camera session was replaced.
  if (signal.aborted) {
    close()
    return null
  }
  signal.addEventListener('abort', close, { once: true })
  videoTracks.forEach((track) => track.addEventListener('ended', onEnded))
  if (!hasLiveKioskVideo(stream)) {
    onEnded()
    return null
  }
  return stream
}

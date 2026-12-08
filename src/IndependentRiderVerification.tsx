import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react'
import type { SupabaseClient } from '@supabase/supabase-js'

type ConnectInstance = { setup(): void; open(): void }
type ConnectClass = new (options: Record<string, unknown>) => ConnectInstance
declare global { interface Window { Connect?: ConnectClass } }

const config = {
  appId: import.meta.env.VITE_DOJAH_APP_ID as string | undefined,
  publicKey: import.meta.env.VITE_DOJAH_PUBLIC_KEY as string | undefined,
  widgetId: import.meta.env.VITE_DOJAH_RIDER_WIDGET_ID as string | undefined,
}

let scriptPromise: Promise<void> | null = null
function loadWidget() {
  if (window.Connect) return Promise.resolve()
  scriptPromise ??= new Promise<void>((resolve, reject) => {
    const script = document.createElement('script')
    script.src = 'https://widget.dojah.io/widget.js'
    script.onload = () => window.Connect ? resolve() : reject(new Error('Dojah verification is unavailable'))
    script.onerror = () => { scriptPromise = null; reject(new Error('Could not load Dojah verification')) }
    document.head.appendChild(script)
  })
  return scriptPromise
}

export default function IndependentRiderVerification({ supabase, phone, onVerified }: {
  supabase: SupabaseClient; phone: string; onVerified: () => Promise<void>
}) {
  const [status, setStatus] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const [checking, setChecking] = useState(false)
  const [checkMessage, setCheckMessage] = useState('')
  const [savedPhone, setSavedPhone] = useState(phone)
  const [browserVerificationUrl, setBrowserVerificationUrl] = useState('')
  const [browserOpenError, setBrowserOpenError] = useState(false)
  const openTimer = useRef<ReturnType<typeof setTimeout> | null>(null)

  useEffect(() => {
    const onOpenResult = (event: Event) => {
      if (openTimer.current) clearTimeout(openTimer.current)
      openTimer.current = null
      if (!(event as CustomEvent<{ opened: boolean }>).detail?.opened) setBrowserOpenError(true)
    }
    window.addEventListener('kwik-parsel:verification', onOpenResult)
    return () => {
      window.removeEventListener('kwik-parsel:verification', onOpenResult)
      if (openTimer.current) clearTimeout(openTimer.current)
    }
  }, [])

  const refresh = useCallback(async (showResult = false) => {
    if (showResult) { setChecking(true); setCheckMessage(''); setError('') }
    try {
      const { data, error: checkError } = await supabase.rpc('my_independent_rider_verification')
      if (checkError) { setError(checkError.message); return }
      const record = Array.isArray(data) ? data[0] : null
      setStatus(record?.status ?? '')
      if (showResult) setCheckMessage(record?.status === 'pending'
        ? 'Still pending. We have not received a completed verification result from Dojah yet.'
        : record?.status === 'verified' ? 'Verification approved.'
        : record?.status === 'failed' ? 'Verification did not pass. You can try again.'
        : 'No verification request found. Start verification above.')
      if (record?.status === 'verified') await onVerified()
      if (record?.status === 'failed') setError(record.failure_reason ?? 'Verification did not pass. Try again.')
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : 'Could not check verification status')
    } finally { if (showResult) setChecking(false) }
  }, [supabase, onVerified])
  useEffect(() => { const timer = window.setTimeout(() => { void refresh() }, 0); return () => window.clearTimeout(timer) }, [refresh])

  async function openVerification(restart = false) {
    if (!config.appId || !config.publicKey || !config.widgetId) {
      setError('Rider verification is being set up. Please try again later.'); return
    }
    setBusy(true); setError('')
    try {
      const { data: reference, error: beginError } = await supabase.rpc(
        restart ? 'restart_independent_rider_verification' : 'begin_independent_rider_verification',
        { p_phone: savedPhone.trim() },
      )
      if (beginError) throw beginError
      if (typeof window.KwikParselNative?.postMessage === 'function') {
        const url = new URL('https://identity.dojah.io/')
        url.searchParams.set('widget_id', config.widgetId)
        url.searchParams.set('reference_id', String(reference))
        setBrowserVerificationUrl(url.toString())
        setBrowserOpenError(false)
        setStatus('pending')
        window.KwikParselNative.postMessage(JSON.stringify({ type: 'verification:open', widgetId: config.widgetId, referenceId: String(reference) }))
        openTimer.current = setTimeout(() => setBrowserOpenError(true), 4000)
        return
      }
      await loadWidget()
      if (!window.Connect) throw new Error('Dojah verification is unavailable')
      const widget = new window.Connect({
        app_id: config.appId, p_key: config.publicKey, type: 'custom', embed: false,
        config: { widget_id: config.widgetId }, reference_id: reference,
        onSuccess: () => { setStatus('pending'); void refresh() },
        onError: () => setError('Verification was interrupted. Please try again.'),
      })
      widget.setup(); widget.open(); setStatus('pending')
    } catch (cause) { setError(cause instanceof Error ? cause.message : 'Could not start verification') }
    finally { setBusy(false) }
  }

  return <section className="form-card narrow" aria-label="Rider verification">
    <h1>Verify your rider identity</h1>
    <p>Verify a government-issued ID and complete a live face check to receive deliveries.</p>
    <form className="form-grid" onSubmit={(event: FormEvent<HTMLFormElement>) => { event.preventDefault(); void openVerification() }}>
      <label className="field"><span>Phone number</span><input type="tel" value={savedPhone} onChange={event => setSavedPhone(event.target.value)} required /></label>
      <button className="primary-button" disabled={busy || status === 'verified'}>{busy ? 'Opening verification...' : status === 'failed' ? 'Try verification again' : status === 'pending' ? 'Continue verification' : 'Start verification'}</button>
    </form>
    {status === 'pending' && <p role="status">Verification pending. Delivery access opens after Dojah confirms your ID and live face checks.</p>}
    {status === 'pending' && <button className="secondary-button" type="button" disabled={busy} onClick={() => void openVerification(true)}>Start a new verification</button>}
    {browserOpenError && <p role="alert">Could not open your phone browser. Update the Kwik-Parsel app, then try again.</p>}
    {browserOpenError && browserVerificationUrl && <a className="secondary-button" href={browserVerificationUrl} target="_blank" rel="noopener noreferrer">Open verification link</a>}
    {error && <p role="alert">{error}</p>}
    <button className="secondary-button" type="button" disabled={checking} onClick={() => void refresh(true)}>{checking ? 'Checking...' : 'Check verification status'}</button>
    {checkMessage && <p role="status">{checkMessage}</p>}
  </section>
}

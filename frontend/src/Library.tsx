import { useState, type FormEvent } from 'react'
import { Gamepad2, ImagePlus, Pencil, Trash2 } from 'lucide-react'
import { put, useRequest } from './api'
import { Empty, PageHeader, RequestState } from './components'
import type { Game } from './types'

export function Cover({ image }: { image?: string | null }) {
  return image ? <img className="game-cover" loading="lazy" src={image} alt="" />
    : <span className="game-cover placeholder"><Gamepad2 aria-hidden="true" /></span>
}

async function resize(file: File) {
  const bitmap = await createImageBitmap(file)
  const canvas = document.createElement('canvas')
  canvas.width = 640
  canvas.height = 300
  const scale = Math.max(canvas.width / bitmap.width, canvas.height / bitmap.height)
  const width = bitmap.width * scale, height = bitmap.height * scale
  canvas.getContext('2d')!.drawImage(bitmap, (640 - width) / 2, (300 - height) / 2, width, height)
  bitmap.close()
  return canvas.toDataURL('image/jpeg', .84)
}

function GameCard({ game, apiKey }: { game: Game; apiKey: string }) {
  const [saved, setSaved] = useState(game)
  const [draft, setDraft] = useState<Game | null>(null)
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const current = draft ?? saved
  async function save(event: FormEvent) {
    event.preventDefault()
    if (!draft || !draft.title.trim()) return
    const title = draft.title.trim()
    setBusy(true)
    try {
      await put(`/games/${game.id}`, apiKey, {title, coverImage: draft.coverImage ?? null})
      setSaved({...draft, title})
      setDraft(null)
      setError('')
    } catch { setError('Could not save this game. Try again.') }
    finally { setBusy(false) }
  }
  async function select(file: File) {
    setBusy(true)
    setError('')
    try { setDraft({...current, coverImage: await resize(file)}) }
    catch { setError('Choose a readable JPEG, PNG or WebP image.') }
    finally { setBusy(false) }
  }
  return <article className="panel game-card">
    <Cover image={current.coverImage} />
    {draft ? <form onSubmit={save}>
      <label>Game name<input required maxLength={120} value={draft.title} onChange={e => setDraft({...draft, title:e.target.value})} /></label>
      <div className="actions">
        <label className="button file-button"><ImagePlus size={15} /> Choose cover<input className="sr-only" disabled={busy} type="file" accept="image/jpeg,image/png,image/webp" onChange={e => { const file = e.target.files?.[0]; if (file) void select(file); e.target.value = '' }} /></label>
        {draft.coverImage && <button className="button" type="button" aria-label="Remove cover" disabled={busy} onClick={() => setDraft({...draft, coverImage:null})}><Trash2 size={15} /></button>}
      </div>
      {error && <p role="alert">{error}</p>}
      <div className="actions"><button className="button save" disabled={busy || !draft.title.trim()}>Save</button><button type="button" className="button" disabled={busy} onClick={() => { setDraft(null); setError('') }}>Cancel</button></div>
    </form> : <div className="game-info"><div><h2>{saved.title}</h2><code>{game.executableName}</code><small>{game.ignoreTracking ? 'Ignored' : 'Tracked'}</small></div>
      <button className="button" aria-label={`Edit ${saved.title}`} onClick={() => setDraft(saved)}><Pencil size={15} /> Edit</button></div>}
  </article>
}

export function GamesPage({apiKey}: {apiKey: string}) {
  const request = useRequest<Game[]>('/games?artwork=true', apiKey)
  return <><PageHeader title="Game library" />
    <RequestState request={request}>{request.data?.length ? <div className="library">{request.data.map(game => <GameCard key={game.id} game={game} apiKey={apiKey} />)}</div> : <Empty icon={Gamepad2} title="No games recorded" detail="Launch a game on your PC to start building your library." />}</RequestState>
  </>
}

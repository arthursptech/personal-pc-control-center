import { energyChart, temperatureChart, gamingChart } from './charts.js'
import { load, save, forget, wrap, unwrap } from './vault.js'

const el = id => document.getElementById(id)
const text = (id, value) => { el(id).textContent = value }
const date = value => value ? new Date(value).toLocaleString() : 'Unknown'
const number = (value, unit = '') => value == null ? '—' : Math.round(value) + unit
const money = new Intl.NumberFormat('pt-BR', {style:'currency', currency:'BRL'})
const day = new Intl.DateTimeFormat('sv-SE', {timeZone:'America/Sao_Paulo'})
const kwh = d => (d.cpuWh + d.gpuWh + d.seconds * 40 / 3600) / 900
const price = value => money.format(value * 0.99588)
let access, report, request

function rows(id, values, metric = false) {
  el(id).replaceChildren(...values.map(([title, detail]) => {
    const item = document.createElement(metric ? 'div' : 'article')
    const label = document.createElement(metric ? 'small' : 'b')
    const value = document.createElement(metric ? 'b' : 'small')
    label.textContent = title
    value.textContent = detail
    item.append(label, value)
    return item
  }))
  if (!values.length) text(id, 'No records yet.')
}

function render(data) {
  const { host, sensors, days, sessions, drives } = data
  el('report').hidden = false
  const age = Date.now() - Date.parse(data.synced)
  const fresh = age >= -60000 && age < 150000
  const online = host.status === 'ONLINE'
  el('status').className = !fresh ? 'stale' : online ? 'online' : 'offline'
  text('status', !fresh ? 'No recent sync' : online ? 'Online at sync' : 'Collector offline')
  text('when', `Synced ${date(data.synced)} · Last seen ${date(host.lastSeenAt)} · Sensors ${date(sensors.recordedAt)}`)
  rows('sensors', [['CPU', number(sensors.cpu_temp_tctl_c,'°C')], ['GPU', number(sensors.gpu_temp_edge_c,'°C')],
    ['Hotspot', number(sensors.gpu_temp_hotspot_c,'°C')]], true)
  const today = day.format(new Date())
  const latest = days.find(d => d.day === today)
  const month = days.filter(d => d.day.startsWith(today.slice(0,7)))
  rows('cost', [['Today', latest ? price(kwh(latest)) : '—'],
    ['Month to sync', month.length ? price(month.reduce((total,d) => total + kwh(d),0)) : '—']], true)
  rows('days', [...days].reverse().map(d => [d.day, `${kwh(d).toFixed(3)} kWh · ${price(kwh(d))}`]))
  const picker = el('game')
  const selected = picker.value
  const games = new Map(sessions.map(s => [gameKey(s),s.gameTitle]))
  picker.replaceChildren(...Array.from(games, ([id,title]) => new Option(title,id)))
  picker.hidden = !games.size
  if (games.has(selected)) picker.value = selected
  drawEnergy()
  drawGames()
  drawTemps()
  text('scan', 'Last scan · ' + date(data.scan))
  rows('drives', drives.map(d => [d.model, `${d.status} · ${number(d.temperature,'°C')} · ${number(d.hours,' h')} · Wear ${number(d.wear,'%')} · Endurance ${number(d.remaining,'%')} · Errors ${number(d.mediaErrors)}`]))
  if (/^https:\/\/[a-z0-9.-]+\.ts\.net\/$/.test(data.live)) el('live').href = data.live
}

const gameKey = s => String(s.gameId ?? s.gameTitle)
function drawGames() {
  const sessions = report.sessions.filter(s => gameKey(s) === el('game').value)
  gamingChart(sessions)
  rows('games',sessions.map(s => [s.gameTitle, `${date(s.startedAt)} · ${number(s.durationSeconds/60,' min')} · ${number(s.avgFps,' FPS')} · 1% low ${number(s.fps1PercentLow)} · ${number(s.stutterFrames)} stutters`]))
}
function drawEnergy() { energyChart(report.days, day.format(new Date()), Number(el('range').value), kwh, price) }
function drawTemps() { temperatureChart(report, el('mode').value) }
el('game').onchange = drawGames
el('range').onchange = drawEnergy
el('mode').onchange = drawTemps
let resizeTimer
window.addEventListener('resize', () => {
  clearTimeout(resizeTimer)
  resizeTimer = setTimeout(() => { if (report) { drawEnergy(); drawGames(); drawTemps() } },150)
})

let saved, generation = 0, busy = false
function preferences(record) {
  saved = record
  el('forget').hidden = el('remove').hidden = !record
  el('passkey').hidden = !record?.id
  el('remember').disabled = Boolean(record?.id)
  el('protect').hidden = Boolean(record?.id) || !window.PublicKeyCredential
  text('security', record?.id ? 'Passkey required for saved access. The report locks when you leave the app.' :
    record ? 'Saved on this browser. Lock clears saved sign-in. A passkey adds device verification.' :
    'Session only. Save with a supported passkey to unlock with device verification. Keep your original snapshot key.')
}

async function decrypt(bytes, identity) {
  const clear = await crypto.subtle.decrypt({name:'AES-GCM', iv:bytes.slice(0,12)}, identity.key, bytes.slice(12))
  return JSON.parse(new TextDecoder().decode(clear))
}

async function refresh() {
  if (!access || request) return
  const identity = access
  const controller = request = new AbortController()
  const timeout = setTimeout(() => controller.abort(), 15000)
  try {
    const response = await fetch('/snapshot', {headers:{Authorization:'Bearer ' + identity.token},
      cache:'no-store', redirect:'error', signal:controller.signal})
    if (request !== controller) return
    if (response.status === 401) { lock(); text('notice','Check your snapshot key.'); return }
    if (response.status === 204) { text('notice','Waiting for the first sync.'); return }
    if (!response.ok) throw Error()
    const bytes = new Uint8Array(await response.arrayBuffer())
    const data = await decrypt(bytes,identity)
    if (request !== controller) return
    report = data
    render(report)
    text('notice','')
    if (identity.remember && !saved?.id) {
      identity.remember = false
      try {
        const record = await wrap(identity.bytes,false)
        if (request !== controller) return
        await save('device',record)
        if (request === controller) preferences(record)
      } catch { text('notice','Could not save sign-in. Using session only.') }
    }
    if (request === controller && saved) await save('snapshot',bytes).catch(() => {})
  } catch {
    if (request !== controller) return
    if (!report && saved) {
      try {
        const data = await decrypt(await load('snapshot'),identity)
        if (request !== controller) return
        report = data
        render(data)
      } catch { /* No matching local copy. */ }
    }
    if (request !== controller) return
    if (!report) lock()
    text('notice',report ? 'Refresh unavailable · Showing the last saved report.' : 'Could not refresh. Check your connection and snapshot key.')
  } finally {
    clearTimeout(timeout)
    if (request === controller) request = null
  }
}

function lock() {
  generation++
  el('live').removeAttribute('href')
  request?.abort()
  access?.bytes.fill(0)
  request = access = report = null
  el('report').hidden = el('lock').hidden = true
  el('unlock').hidden = false
  for (const id of ['status','when','sensors','cost','days','games','game','scan','drives','notice','usage','temps','fps','comparison','keyMessage']) text(id,'')
  el('key').value = ''
  el('remember').checked = false
  document.querySelectorAll('details').forEach(item => { item.open = false })
}

async function signIn(source, remember = false) {
  const attempt = ++generation
  try {
    const bytes = await source()
    const digest = await crypto.subtle.digest('SHA-256', bytes)
    const key = await crypto.subtle.importKey('raw',bytes,'AES-GCM',false,['decrypt'])
    if (attempt !== generation) return
    access = {bytes, key, remember, token:Array.from(new Uint8Array(digest), b => b.toString(16).padStart(2,'0')).join('')}
    el('key').value = ''
    el('unlock').hidden = true
    el('lock').hidden = false
    text('notice','Opening snapshot…')
    await refresh()
  } catch {
    if (attempt === generation) text('notice','Saved sign-in unavailable. Try again or use your snapshot key.')
  }
}

el('unlock').onsubmit = event => {
  event.preventDefault()
  const secret = el('key').value.trim().toLowerCase()
  if (!/^[a-f0-9]{64}$/.test(secret)) return text('notice','Enter the 64-character snapshot key.')
  signIn(() => Uint8Array.from(secret.match(/../g), pair => parseInt(pair,16)), el('remember').checked)
}
el('passkey').onclick = () => signIn(() => unwrap(saved))
el('protect').onclick = async () => {
  const identity = access
  if (!identity || busy) return
  busy = el('protect').disabled = true
  text('keyMessage','Confirm your passkey to save access.')
  try {
    const record = await wrap(identity.bytes,true)
    if (identity !== access) return
    await save('device',record)
    preferences(record)
    text('keyMessage','Passkey lock enabled. Keep your original key for recovery.')
    await refresh()
  } catch {
    if (identity === access) text('keyMessage','Setup cancelled or passkey encryption unavailable. Your previous sign-in setting still applies.')
  } finally { busy = el('protect').disabled = false }
}
async function remove() {
  lock()
  try { await forget(); preferences(null) }
  catch { text('notice','Could not remove saved access. Clear site data in your browser.') }
}
el('forget').onclick = el('remove').onclick = remove
el('lock').onclick = () => saved?.id ? lock() : remove()
el('refresh').onclick = refresh
window.addEventListener('pagehide',lock)
function update() {
  if (document.hidden || !access) return
  if (report) render(report)
  refresh()
}
document.addEventListener('visibilitychange', () => {
  if (document.hidden && saved?.id && access) lock()
  else update()
})
setInterval(update,60000)
async function restore() {
  const attempt = generation
  const record = await load('device').catch(() => null)
  if (attempt !== generation) return
  preferences(record)
  if (record?.key) signIn(() => unwrap(record))
}
window.addEventListener('pageshow', event => { if (event.persisted) restore() })
restore()
if ('serviceWorker' in navigator) navigator.serviceWorker.register('/sw.js').catch(() => {})

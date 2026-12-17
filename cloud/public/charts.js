const colors = ['#43f5b2', '#43d7ff', '#ffbd53']
const labelDate = new Intl.DateTimeFormat(undefined, {month:'short', day:'numeric', timeZone:'UTC'})
const time = timestamp => new Date(timestamp).toLocaleTimeString([], {hour:'2-digit', minute:'2-digit'})
const dayLabel = iso => labelDate.format(new Date(iso))
const valid = Number.isFinite
const rounded = value => valid(value) ? Math.round(value) : '—'

// The slider provides keyboard and screen-reader access to the same selection
// as tapping or scrubbing the canvas. Selection survives background refreshes.
function chart(id, points, labels, bars = false) {
  const root = document.getElementById(id)
  const old = root.querySelector('input')?.dataset.selection
  root.replaceChildren()
  const values = points.flatMap(p => p.values).filter(valid)
  if (!values.length) {
    root.textContent = 'No readings in this period.'
    return
  }
  const canvas = document.createElement('canvas')
  canvas.setAttribute('aria-hidden','true')
  const slider = document.createElement('input')
  slider.type = 'range'
  slider.min = 0
  slider.max = points.length - 1
  slider.hidden = points.length === 1
  slider.setAttribute('aria-label', `${labels.join(', ')} history`)
  const output = document.createElement('div')
  output.className = 'reading'
  const axis = document.createElement('div')
  axis.className = 'axis'
  for (const p of points.length === 1 ? [points[0]] : [points[0],points.at(-1)]) {
    const label = document.createElement('small')
    label.textContent = p.axis
    axis.append(label)
  }
  root.append(canvas, axis, slider, output)
  const max = Math.max(...values, 0.01) * 1.08
  const x = i => (i + .5) / points.length * canvas.clientWidth
  const y = value => 144 - value / max * 136
  function draw() {
    const width = canvas.clientWidth
    const ratio = window.devicePixelRatio || 1
    canvas.width = width * ratio
    canvas.height = 150 * ratio
    const ctx = canvas.getContext('2d')
    ctx.scale(ratio, ratio)
    ctx.fillStyle = '#2b3a51'
    for (let i = 0; i <= 4; i++) ctx.fillRect(0, 144 - i*34, width, 1)
    const current = slider.valueAsNumber
    ctx.fillStyle = '#adbbd3'
    ctx.fillRect(x(current), 4, 1, 140)
    labels.forEach((_, series) => {
      ctx.fillStyle = ctx.strokeStyle = colors[series]
      ctx.lineWidth = 2
      ctx.beginPath()
      points.forEach((point, i) => {
        const value = point.values[series]
        if (!valid(value)) return
        if (bars) {
          const w = Math.min(width / points.length * .68, 42)
          ctx.globalAlpha = i === current ? 1 : .55
          ctx.fillRect(x(i)-w/2, y(value), w, 144-y(value))
          ctx.globalAlpha = 1
        } else {
          if (valid(points[i-1]?.values[series])) ctx.lineTo(x(i), y(value))
          else ctx.moveTo(x(i), y(value))
          if (i === current || points.length < 20 || !valid(points[i-1]?.values[series])) {
            const r = i === current ? 4 : 2
            ctx.fillRect(x(i)-r, y(value)-r, r*2, r*2)
          }
        }
      })
      ctx.stroke()
    })
  }
  function select(index) {
    slider.value = index
    const point = points[slider.valueAsNumber]
    slider.dataset.selection = slider.valueAsNumber === points.length-1 ? '' : point.id
    const title = document.createElement('small')
    title.textContent = point.title
    output.replaceChildren(title)
    point.details.forEach(detail => {
      const span = document.createElement('span')
      span.textContent = detail
      output.append(span)
    })
    slider.setAttribute('aria-valuetext', [point.title, ...point.details].join(', '))
    draw()
    if (point.compare !== undefined) document.getElementById('comparison').textContent = point.compare
  }
  slider.oninput = () => select(slider.valueAsNumber)
  function scrub(event) {
    const rect = canvas.getBoundingClientRect()
    select(Math.floor((event.clientX-rect.left) / rect.width * points.length))
  }
  canvas.onpointerdown = event => { canvas.setPointerCapture(event.pointerId); scrub(event) }
  canvas.onpointermove = event => { if (canvas.hasPointerCapture(event.pointerId)) scrub(event) }
  const previous = points.findIndex(p => p.id === old)
  select(previous < 0 ? points.length - 1 : previous)
}

export function energyChart(days, today, count, kwh, price) {
  const points = []
  for (let i = count-1; i >= 0; i--) {
    const id = new Date(Date.parse(today) - i*86400000).toISOString().slice(0,10)
    const row = days.find(d => d.day === id)
    const value = row && kwh(row)
    points.push({id, axis:dayLabel(id), title:id, values:[value], details:row ?
      [`${value.toFixed(3)} kWh`, price(value), `${(row.seconds/3600).toFixed(1)} h measured`] : ['No readings']})
  }
  chart('usage', points, ['Daily electricity'], true)
}

export function temperatureChart(data, mode) {
  const step = 600000
  const end = Math.floor(Date.parse(data.synced)/step)*step
  const samples = new Map((data.trends || []).map(row => [Date.parse(row.recordedAt),row]))
  const labels = ['CPU','GPU','Hotspot']
  const points = Array.from({length:144}, (_, i) => {
    const timestamp = end - (143-i)*step
    const row = samples.get(timestamp)
    const values = ['cpu','gpu','hotspot'].map(key => row?.[key+mode])
    return {id:String(timestamp), axis:time(timestamp), title:new Date(timestamp).toLocaleString(), values,
      details:labels.map((label,j) => `${label} ${valid(values[j]) ? rounded(values[j])+'°C' : '—'}`)}
  })
  chart('temps', points, labels)
}

export function gamingChart(sessions) {
  const points = [...sessions].reverse().map((s,i,all) => {
    const previous = all[i-1]
    const delta = (key, label) => {
      if (!valid(s[key]) || !(previous?.[key] > 0)) return null
      const change = 100*(s[key]/previous[key]-1)
      return `${label} ${change>0?'+':''}${change.toFixed(1)}%`
    }
    const changes = [delta('avgFps','Average'), delta('fps1PercentLow','1% low')].filter(Boolean)
    const compare = changes.length ? `Vs. previous session · ${changes.join(' · ')}` : 'No earlier comparable session for this game in the snapshot.'
    return {id:s.startedAt, axis:dayLabel(s.startedAt), title:new Date(s.startedAt).toLocaleString() + (s.adrenalinVer ? ` · ${s.adrenalinVer}` : ''),
      values:[s.avgFps,s.fps1PercentLow], compare,
      details:[`${rounded(s.avgFps)} FPS`, `1% low ${rounded(s.fps1PercentLow)}`, `${rounded(s.stutterFrames)} stutters`]}
  })
  document.getElementById('comparison').textContent = ''
  chart('fps',points,['Average FPS','1% low'])
}

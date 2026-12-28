{ // as long as a page holds this line, the server stays
  const hold = () => { new WebSocket(`ws://${location.host}/here`).onclose = () => setTimeout(hold, 1000) }
  hold()
}

const $ = id => document.getElementById(id)
const canvas = $('country'), pen = canvas.getContext('2d', { alpha: false }), code = $('text')
const calm = matchMedia('(prefers-reduced-motion: reduce)').matches, mac = /Mac/.test(navigator.platform)
const look = { yaw: -0.5, pitch: 0.75, distance: 3.4 }, wanted = { yaw: 0, pitch: 0.42, distance: 2.4 }
let socket, moved = -1e9, frames = 0, since = performance.now(), next = null, state = null, told = null, monsters = 0, doing = false, chosen = null, started = false, curves = null, writer = null, writing = false, empty = false, printed = null, asking = false

const law = (give, get) => `// cookies to give away each day, in jars
float give(float jars) {
    return ${give};
}
// who gets them: a bigger number is a bigger share
float get(float jars) {
    return ${get};
}
`
const IDEAS = [ // in Java, and in words for the language model
  ['Everybody shares a little', 'jars * 0.05', '1'],
  ['Big hoards pay up', 'jars > 10 ? jars * 0.10 : 0', '1'],
  ['Feed the hungry', 'jars * 0.02', 'jars < 0.5 ? 1 : 0'],
  ['Feed the biggest', 'jars * 0.05', 'jars * jars'],
]
const WISHES = ['Nobody may keep more than 10 jars', 'Whoever has nothing gets a cookie', 'Big hoards feed the hungry', 'All cookies to the greediest']

function connect() {
  socket = new WebSocket(`ws://${location.host}/country`)
  socket.binaryType = 'arraybuffer'
  socket.onopen = ask
  socket.onmessage = e => typeof e.data === 'string' ? hear(JSON.parse(e.data)) : arrive(e.data)
  socket.onclose = e => {
    doing = false; writing = false; asking = false; started = false; lock()
    if (e.code === 4000) { say('The island moved to another tab. Reload this page to get it back.', true); return }
    say('Connection lost. Trying again.', true); next = null; curves = null; setTimeout(connect, 2000)
  }
}

function ask() {
  if (socket.readyState !== WebSocket.OPEN) return
  if (!calm && performance.now() - moved > 5000) wanted.yaw = Math.sin(performance.now() / 17000) * 0.35
  for (const k of ['yaw', 'pitch', 'distance']) look[k] += (wanted[k] - look[k]) * 0.05
  socket.send(JSON.stringify({ look: { ...look, pace: +$('pace').value } }))
}

/** Shows a picture with the next refresh of the screen, and lets the server draw another one meanwhile. */
function arrive(bytes) {
  const behind = next !== null
  next = bytes
  if (behind) return
  ask()
  requestAnimationFrame(() => {
    if (next === null) return // the connection was lost meanwhile
    const late = next !== bytes
    pen.putImageData(new ImageData(new Uint8ClampedArray(next), canvas.width, canvas.height), 0, 0)
    next = null; frames++
    const now = performance.now()
    if (now - since > 1000) { $('count').textContent = `${number(monsters)} monsters${state?.split >= 0 ? ' on each island' : ''}, ${Math.round(frames * 1000 / (now - since))} pictures a second`; frames = 0; since = now }
    if (late) ask()
  })
}

const number = n => Math.round(n).toLocaleString('en')
const many = n => n >= 1e6 ? `${(n / 1e6).toFixed(1)} million` : n >= 1e4 ? `${number(n / 1000)} thousand` : number(n)
const jars = n => `${n >= 10 ? number(n) : n.toFixed(1)} jars`

function hear(news) {
  if (news.done !== undefined) { finish(news); return }
  if (news.piece != null) { if (writing) { if (empty) { code.value = ''; empty = false; say('Writing a house rule') } code.value += news.piece; paint() } return }
  if (news.retry) { say(news.retry + '. Trying again.', true); empty = true; return }
  if (news.papers) { asking = false; print(news.papers); return }
  if (news.writer !== writer) {
    writer = news.writer
    if (writer === 'FAILED') { say(`The model did not start: ${news.trouble}.`, true); openModels(true) }
    if (writer === 'READY') asking = false
    lock(); ideas()
  }
  if (!news.ready) {
    say(news.problem ? 'The island did not start: ' + news.problem : 'Baking cookies', !!news.problem)
    if (!news.problem) setTimeout(ask, 300)
    return
  }
  monsters = news.monsters; state = news.state; told = news.told; curves = news.curves ?? curves
  if (!started) { started = true; if (!code.value) code.value = law(IDEAS[0][1], IDEAS[0][2]); paint(); if (writer !== 'FAILED') state.split < 0 ? greet() : say(`Two islands since day ${state.split}.`) }
  document.body.classList.toggle('two', state.split >= 0)
  $('day').lastChild.textContent = Math.floor(state.game / 12)
  $('world1').hidden = state.split < 0
  $('world0').firstChild.textContent = state.split < 0 ? 'Cookie Island' : 'As it was'
  state.facts.forEach((f, i) => { if (f) facts($('world' + i).querySelector('dl'), f) })
  draw(); compare(); lock(); press()
}

/** The answer to a rule, a wish or a new beginning. */
function finish(news) {
  const wished = writing
  doing = false; writing = false; empty = false; chosen = null
  if (news.law) { code.value = news.law; paint() }
  if (news.broken) say(news.broken === 'Stopped' ? 'Stopped. The rules did not change.' : news.broken, news.broken !== 'Stopped')
  else {
    printed = null; for (const p of document.querySelectorAll('.paper')) p.hidden = true
    if (news.parted != null) say(`${wished ? 'Your rule is in force' : 'Two islands'} since day ${news.parted}. The same monsters with the same luck. Only the rules differ.`)
    else { code.value = law(IDEAS[0][1], IDEAS[0][2]); paint(); greet() }
  }
  lock()
}

const greet = () => say('Every monster starts with one full cookie jar. They play rock, paper, scissors, and luck decides who gets some. Watch.')

/** The paper comes by itself ten days after the islands part, and then every fifty days. */
function press() {
  const now = Math.floor(state.game / 12), since = Math.max(0, state.split)
  if (writer !== 'READY' || doing || asking || +$('pace').value === 0) return
  if (now >= since + (state.split < 0 ? 50 : 10) && (printed == null || now >= printed + 50)) read()
}
function read() { if (!started || asking || doing || writer !== 'READY') return; asking = true; printed = Math.floor(state.game / 12); lock(); socket.send(JSON.stringify({ papers: true })) }
function print(edition) {
  if (!edition.papers.length) { printed = null; lock(); return }
  edition.papers.forEach((p, i) => {
    const at = $('world' + i).querySelector('.paper'), [mast, story] = at.querySelectorAll('p')
    mast.lastChild.textContent = `day ${edition.day}`; at.querySelector('h3').textContent = p.headline; story.textContent = p.story; at.hidden = false
  })
  lock()
}

function facts(list, f) {
  const rows = [['The luckiest 1% hold', `${number(f.top * 100)}% of all cookies`], ['Nearly empty jars', many(f.hungry)], ['The biggest hoard', `about ${jars(f.most)}`]]
  if (list.children.length !== rows.length) list.replaceChildren(...rows.map(() => { const d = document.createElement('div'); d.append(document.createElement('dt'), document.createElement('dd')); return d }))
  rows.forEach(([a, b], i) => { const [dt, dd] = list.children[i].children; if (dt.textContent !== a) dt.textContent = a; if (dd.textContent !== b) dd.textContent = b })
}

/** How the cookies gather, day by day, for both islands, and where jitCast expects it to go. The points are saved days. */
let drawn = ''
function draw() {
  const now = Math.floor(state.game / 12), box = $('time').getBoundingClientRect(), wide = box.width, high = box.height
  const key = JSON.stringify([curves?.version, told.days, told.compared?.day, chosen, wide])
  if (!curves || key === drawn) return
  drawn = key
  const ahead = curves.ahead.filter(Boolean), end = Math.max(100, now + 32), most = Math.min(1, Math.max(0.3, ...curves.shares.filter(Boolean).flat(), ...ahead.flatMap(a => a.high)) * 1.08)
  const x = d => 44 + (wide - 60) * d / end, y = v => high - 20 - (high - 28) * v / most
  const el = (name, a, text) => { const e = document.createElementNS('http://www.w3.org/2000/svg', name); for (const k in a) e.setAttribute(k, a[k]); if (text != null) e.textContent = text; return e }
  const path = points => points.map(([a, b], i) => `${i ? 'L' : 'M'}${a.toFixed(1)} ${b.toFixed(1)}`).join('')
  const parts = [], step = most > 0.6 ? 0.5 : most > 0.3 ? 0.2 : 0.1
  for (let v = 0; v <= most; v += step) parts.push(el('line', { x1: 44, x2: wide - 16, y1: y(v), y2: y(v), class: 'grid' }), el('text', { x: 36, y: y(v) + 4, class: 'much' }, `${Math.round(v * 100)}%`))
  curves.ahead.forEach((a, w) => {
    if (!a) return
    const at = i => x(a.from + 1 + i), start = [x(a.from), y(curves.shares[w][a.from])], name = w ? 'other' : 'main'
    parts.push(el('path', { d: path([start, ...a.high.map((v, i) => [at(i), y(v)]), ...a.low.map((v, i) => [at(i), y(v)]).reverse()]) + 'Z', class: 'band ' + name }), el('path', { d: path([start, ...a.middle.map((v, i) => [at(i), y(v)])]), class: 'dashed ' + name }))
  })
  curves.shares.forEach((s, w) => { if (s) parts.push(el('path', { d: path(s.slice(w ? state.split : 0).map((v, i) => [x(i + (w ? state.split : 0)), y(v)])), class: w ? 'other' : 'main' })) })
  let label = -99
  for (const d of told.days.filter(d => d <= now)) {
    const g = el('g', { class: d === chosen ? 'point chosen' : 'point', tabindex: 0, role: 'button', 'aria-label': `From day ${d}` }), cy = y(curves.shares[0][d])
    g.append(el('rect', { x: x(d) - 13, y: 0, width: 26, height: high, class: 'reach' }), el('circle', { cx: x(d), cy, r: d === chosen ? 7 : 4.5 }))
    if (x(d) - label > 44) { g.append(el('text', { x: x(d), y: high - 3 }, d)); label = x(d) }
    const pick = () => { chosen = chosen === d ? null : d; lock(); draw() }
    g.addEventListener('pointerdown', pick); g.addEventListener('keydown', e => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); pick() } })
    parts.push(g)
  }
  curves.shares.forEach(s => { if (s) parts.push(el('circle', { cx: x(now), cy: y(s[now]), r: 4.5, class: 'now' })) })
  $('time').replaceChildren(...parts)
  const w = curves.then[1] ? 1 : 0, then = curves.then[w], is = curves.shares[w]?.[now]
  $('legend').textContent = 'Cookies of the luckiest 1%.' + (ahead.length ? ' Dashed: what jitCast expects, knowing nothing about the rules.' : '') + (then && now > then.from ? ` On day ${then.from} it expected ${number(then.middle[now - then.from - 1] * 100)}% for today${w ? ' under the new rules' : ''}. It is ${number(is * 100)}%.` : '')
}

let shown = ''
function compare() {
  const c = told.compared, key = JSON.stringify(c); $('compared').hidden = !c
  if (!c || key === shown) return
  shown = key
  const h = document.createElement('h3'); h.textContent = `Day ${c.day}, monster by monster`
  const rows = c.answers.map(a => { const p = document.createElement('p'), b = document.createElement('b'); b.textContent = many(a.monsters); p.append(b, ' ' + a.about); return p })
  if (c.star) { const p = document.createElement('p'), b = document.createElement('b'); b.className = 'star'; b.textContent = `Monster ${number(c.star.monster)}`; p.append(b, ` has an empty jar as it was, and ${jars(c.star.jars)} under the new rules`); rows.push(p) }
  const d = document.createElement('details'), s = document.createElement('summary'), pre = document.createElement('pre')
  s.textContent = `jitSQL compared both Iceberg branches in ${Math.round(Math.max(...c.answers.map(a => a.millis)))} ms`; pre.textContent = c.answers[0].sql.trim(); d.append(s, pre); d.open = $('compared').querySelector('details')?.open ?? false
  $('compared').replaceChildren(h, ...rows, d)
}

function lock() {
  $('go').disabled = doing || !started; $('again').disabled = doing || !started; code.readOnly = writing
  const text = !started ? 'What if?' : writing ? 'Writing the rule' : doing ? 'Splitting history' : `What if, from day ${from()}?`
  if ($('go').textContent !== text) $('go').textContent = text
  const ready = started && writer === 'READY', none = writer === 'NONE' || writer === 'FAILED'
  $('plain').hidden = !started || !none; if (!none) openModels(false)
  $('wishes').hidden = !started || none || !writer
  $('wish').disabled = !ready || doing; $('grant').disabled = !writing && (!ready || doing)
  $('grant').textContent = writing ? 'Stop' : 'Write it'
  $('wish').placeholder = ready ? 'Say a house rule in plain words' : 'The language model is waking up'
  $('read').hidden = !ready; $('read').disabled = asking || doing; $('read').textContent = asking ? 'Printing' : 'Read the paper'
  for (const b of document.querySelectorAll('.ideas button')) b.disabled = doing || !started
}
function openModels(open) { $('models').hidden = !open; $('plain').setAttribute('aria-expanded', open); document.querySelector('.code').hidden = open; document.querySelector('.ideas').hidden = open }
function say(text, bad = false) { $('said').textContent = text; $('said').className = bad ? 'bad' : '' }
function send(wish) { if (doing || !started || socket.readyState !== WebSocket.OPEN) return; doing = true; lock(); socket.send(JSON.stringify(wish)) }
const from = () => chosen ?? Math.max(0, ...(told?.days ?? []).filter(d => d <= state.game / 12))
const go = () => send({ law: code.value, day: from() })
$('go').onclick = go
$('again').onclick = () => send({ again: true })
$('go').title = mac ? '⌘ Enter' : 'Ctrl Enter'
const fast = () => { const p = +$('pace').value; $('fast').textContent = p === 0 ? 'time stands still' : p === 1 ? '1 day a second' : `${p} days a second` }
$('pace').oninput = fast; fast()

/** Without a language model they fill in the Java; with one, it writes. */
function ideas() {
  const words = writer === 'READY'
  document.querySelector('.ideas').replaceChildren(...(words ? WISHES.map(w => [w]) : IDEAS).map(([name, give, get]) => {
    const b = document.createElement('button'); b.textContent = name; b.disabled = doing || !started
    b.onclick = () => { if (words) { $('wish').value = name; $('wishes').requestSubmit() } else { code.value = law(give, get); paint(); $('go').focus() } }
    return b
  }))
}
ideas()
$('wishes').onsubmit = e => {
  e.preventDefault()
  if (writing) { socket.send(JSON.stringify({ stop: true })); return }
  const wish = $('wish').value.trim()
  if (!wish || !started || writer !== 'READY' || doing) return
  writing = true; empty = true; say('Reading your wish'); send({ wish, day: from() })
}
$('plain').onclick = () => openModels($('models').hidden)
$('read').onclick = read
$('model').value = localStorage.getItem('model') ?? ''
$('models').onsubmit = e => {
  e.preventDefault()
  const model = $('model').value.trim()
  if (!model || socket.readyState !== WebSocket.OPEN) return
  localStorage.setItem('model', model); say('Waking the language model'); socket.send(JSON.stringify({ model }))
}

const KINDS = /(\/\*[\s\S]*?\*\/|\/\/[^\n]*)|\b(float|int|boolean|return|if|else)\b|(\b\d+\.?\d*f?\b)|(\b[a-zA-Z_]\w*(?=\s*\())/g
function paint() {
  const parts = []; let at = 0
  for (const m of code.value.matchAll(KINDS)) {
    parts.push(code.value.slice(at, m.index)); at = m.index + m[0].length
    const s = document.createElement('span'); s.className = m[1] ? 'c' : m[2] ? 'k' : m[3] ? 'n' : 'f'; s.textContent = m[0]; parts.push(s)
  }
  parts.push(code.value.slice(at) + '\n'); $('colors').replaceChildren(...parts)
}
code.addEventListener('input', paint)
addEventListener('keydown', e => {
  if ((e.metaKey || e.ctrlKey) && (e.key === 'Enter' || e.key === 's')) { e.preventDefault(); if (e.target === $('wish')) $('wishes').requestSubmit(); else go() }
  if (e.key === 'Escape') document.activeElement?.blur()
})

const fingers = new Map()
canvas.addEventListener('pointerdown', e => { canvas.setPointerCapture(e.pointerId); fingers.set(e.pointerId, e); document.activeElement?.blur() })
canvas.addEventListener('pointermove', e => {
  const before = fingers.get(e.pointerId)
  if (!before) return
  moved = performance.now()
  if (fingers.size === 1) {
    wanted.yaw -= (e.clientX - before.clientX) * 0.004
    wanted.pitch = Math.max(0.1, Math.min(1.45, wanted.pitch + (e.clientY - before.clientY) * 0.004))
  } else {
    const other = [...fingers.values()].find(f => f.pointerId !== e.pointerId), apart = f => Math.hypot(f.clientX - other.clientX, f.clientY - other.clientY)
    zoom(apart(before) / Math.max(1, apart(e)))
  }
  fingers.set(e.pointerId, e)
})
for (const kind of ['pointerup', 'pointercancel']) canvas.addEventListener(kind, e => fingers.delete(e.pointerId))
const zoom = by => { wanted.distance = Math.max(0.8, Math.min(4, wanted.distance * by)); moved = performance.now() }
canvas.addEventListener('wheel', e => { e.preventDefault(); zoom(Math.exp(Math.max(-60, Math.min(60, e.deltaY)) * 0.002)) }, { passive: false })

connect()

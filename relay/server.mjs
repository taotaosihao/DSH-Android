// dsh-remote relay: a registry plus a splice, and nothing else.
//
//   POST /register { host, token }             is a backend online? (kept for compatibility)
//   GET  /lease?host=<id>&token=<token>        the phone asks for the hop port
//   POST /hop-ticket { host, token }           the phone exchanges the token for a one-time ticket
//   GET  /healthz                              liveness
//
// TWO LISTENERS, ONE JOB EACH:
//
//   RELAY_BACKEND_PORT  the COMPUTER connects here and stays connected (a reverse tunnel: the
//                       computer is usually behind NAT, so the relay can never dial it). The first
//                       line is `AUTH <token> <host>`; then the socket is a raw pipe to that
//                       computer's dsh listener, spliced by the computer's own agent.
//   RELAY_HOP_PORT      the PHONE connects here, presents a one-time ticket as its first line, and
//                       is then spliced to that computer's backend socket.
//
// The relay therefore carries bytes and nothing else: it never terminates SSH, never sees a dsh
// token, and holds no credential but the shared token that authorises both sides.
import net from 'node:net'
import crypto from 'node:crypto'

const CONTROL_PORT = Number(process.env.RELAY_CONTROL_PORT || 8080)
const HOP_PORT = Number(process.env.RELAY_HOP_PORT || 0)
const BACKEND_PORT = Number(process.env.RELAY_BACKEND_PORT || 0)
const TOKEN = process.env.RELAY_TOKEN || ''
const PUBLIC_HOST = process.env.RELAY_PUBLIC_HOST || '127.0.0.1'

if (!TOKEN) { process.stderr.write('relay: RELAY_TOKEN is required\n'); process.exit(1) }
if (!HOP_PORT) { process.stderr.write('relay: RELAY_HOP_PORT is required\n'); process.exit(1) }
if (!BACKEND_PORT) { process.stderr.write('relay: RELAY_BACKEND_PORT is required\n'); process.exit(1) }

/** host id -> the computer's live backend socket. */
const backends = new Map()
/** host id -> last time the computer registered (used for /register and reporting only). */
const seen = new Map()
/** one-time hop tickets: id -> { host, expiresAt } */
const tickets = new Map()
const TICKET_MS = Number(process.env.RELAY_TICKET_MS || 15000)

setInterval(() => {
  const now = Date.now()
  for (const [id, ticket] of tickets) if (ticket.expiresAt < now) tickets.delete(id)
}, 15000).unref()

const json = (res, code, body) => {
  const text = JSON.stringify(body)
  res.writeHead(code, { 'content-type': 'application/json; charset=utf-8', 'content-length': Buffer.byteLength(text) })
  res.end(text)
}

const readBody = (req) => new Promise((resolve, reject) => {
  const chunks = []
  let size = 0
  req.on('data', (chunk) => {
    size += chunk.length
    if (size > 64 * 1024) { reject(new Error('body too large')); req.destroy(); return }
    chunks.push(chunk)
  })
  req.on('end', () => {
    try { resolve(JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}')) }
    catch { reject(new Error('body is not JSON')) }
  })
  req.on('error', reject)
})

/** Length-independent compare: the token is the only secret, so timing must not leak it. */
function tokenOk(given) {
  const a = Buffer.from(String(given || ''))
  const b = Buffer.from(TOKEN)
  if (a.length !== b.length) return false
  let diff = 0
  for (let i = 0; i < a.length; i++) diff |= a[i] ^ b[i]
  return diff === 0
}

/** Two sockets joined: bytes both ways, and either side closing takes the other with it. */
function splice(a, b) {
  a.pipe(b)
  b.pipe(a)
  const kill = () => { a.destroy(); b.destroy() }
  a.on('error', kill)
  b.on('error', kill)
  a.on('close', kill)
  b.on('close', kill)
}

/** Reads one newline-terminated line (the handshake), then hands back the remainder. */
function readLine(socket, onLine, onFail) {
  let buf = Buffer.alloc(0)
  const onData = (chunk) => {
    buf = Buffer.concat([buf, chunk])
    const at = buf.indexOf(0x0a)
    if (at < 0) {
      if (buf.length > 256) { cleanup(); onFail() }
      return
    }
    const line = buf.subarray(0, at).toString('utf8').trim()
    const rest = buf.subarray(at + 1)
    cleanup()
    onLine(line, rest)
  }
  const cleanup = () => {
    socket.removeListener('data', onData)
    socket.removeListener('error', onFail)
  }
  socket.on('data', onData)
  socket.once('error', onFail)
}


// ── the control channel: a plain TCP line protocol (JSON per line) ────────────────────────────
//
// HTTP is not used for the control API: on a mainland-China cloud, a plaintext HTTP port answers with
// the provider's ICP notice (403) instead of our own JSON, which would look like a relay failure.
// A non-HTTP port is not inspected, so the control channel is one socket speaking JSON lines:
//
//     {"op":"healthz"}                                   → {"ok":true,"backends":2}
//     {"op":"register","token":"…","host":"box"}         → {"ok":true,"online":true}
//     {"op":"lease","token":"…","host":"box"}            → {"ok":true,"host":"relay","port":8443}
//     {"op":"hop-ticket","token":"…","host":"box"}       → {"ok":true,"ticket":"…"}
//
// Each line is one request, answered by one line. A bad line closes the connection.
const controlServer = net.createServer((socket) => {
  let buf = Buffer.alloc(0)
  socket.on('data', (chunk) => {
    buf = Buffer.concat([buf, chunk])
    let at
    while ((at = buf.indexOf(0x0a)) >= 0) {
      const line = buf.subarray(0, at).toString('utf8').trim()
      buf = buf.subarray(at + 1)
      if (!line) continue
      let answer
      try {
        answer = handleControl(JSON.parse(line))
      } catch (error) {
        answer = { ok: false, message: String((error && error.message) || error) }
      }
      socket.write(JSON.stringify(answer) + '\n')
    }
  })
  socket.on('error', () => socket.destroy())
})

/** One control request, answered with the object the phone's RelayClient expects. */
function handleControl(message) {
  const token = message && message.token
  if (!tokenOk(token)) return { ok: false, message: 'bad token' }
  switch (message.op) {
    case 'healthz':
      return { ok: true, backends: backends.size }
    case 'register': {
      const host = String(message.host || '').trim()
      if (!host) return { ok: false, message: 'host is required' }
      seen.set(host, Date.now())
      return { ok: true, online: backends.has(host) }
    }
    case 'unregister': {
      const host = String(message.host || '').trim()
      seen.delete(host)
      backends.get(host)?.destroy()
      backends.delete(host)
      return { ok: true }
    }
    case 'lease': {
      const host = String(message.host || '').trim()
      if (!backends.has(host)) return { ok: false, message: 'not registered' }
      return { ok: true, host: PUBLIC_HOST, port: HOP_PORT }
    }
    case 'hop-ticket': {
      const host = String(message.host || '').trim()
      if (!backends.has(host)) return { ok: false, message: 'not registered' }
      const id = crypto.randomBytes(16).toString('hex')
      tickets.set(id, { host, expiresAt: Date.now() + TICKET_MS })
      return { ok: true, ticket: id, expiresInMs: TICKET_MS }
    }
    default:
      return { ok: false, message: 'unknown op ' + String(message.op) }
  }
}

// ── the computer's reverse tunnel ─────────────────────────────────────────────────────────────
const backendServer = net.createServer((socket) => {
  readLine(socket, (line, rest) => {
    const parts = line.split(/\s+/)
    if (parts[0] !== 'AUTH') { socket.destroy(); return }
    acceptBackend(socket, parts.slice(1), rest)
  }, () => socket.destroy())
  const deadline = setTimeout(() => socket.destroy(), TICKET_MS)
  socket.on('close', () => clearTimeout(deadline))
})

backendServer.on('error', (error) => {
  process.stderr.write('relay: backend listener failed: ' + error.message + '\n')
  process.exit(1)
})

// ── the phone's hop ───────────────────────────────────────────────────────────────────────────
const hopServer = net.createServer((socket) => {
  readLine(socket, (line, rest) => acceptHop(socket, line, rest), () => socket.destroy())
  const deadline = setTimeout(() => socket.destroy(), TICKET_MS)
  socket.on('close', () => clearTimeout(deadline))
})

hopServer.on('error', (error) => {
  process.stderr.write('relay: hop listener failed: ' + error.message + '\n')
  process.exit(1)
})

/** A computer's tunnel: `AUTH <token> <host>`, then a raw pipe to its dsh. */
function acceptBackend(socket, args, rest) {
  const token = args[0]
  const host = args.slice(1).join(' ').trim()
  if (!token || !host || !tokenOk(token)) {
    process.stderr.write('relay: rejected a backend handshake\n')
    socket.destroy()
    return
  }
  socket.write('OK\n')
  const previous = backends.get(host)
  if (previous && previous !== socket) previous.destroy()
  backends.set(host, socket)
  seen.set(host, Date.now())
  process.stderr.write('relay: backend up for ' + host + '\n')
  if (rest.length) socket.unshift(Buffer.from(rest))
  socket.on('close', () => {
    if (backends.get(host) === socket) {
      backends.delete(host)
      process.stderr.write('relay: backend down for ' + host + '\n')
    }
  })
  socket.on('error', () => socket.destroy())
}

/** A phone's hop: the first line is a one-time ticket; a replay is a stranger. */
function acceptHop(socket, line, rest) {
  const ticket = line.trim()
  const record = tickets.get(ticket)
  tickets.delete(ticket)
  if (!record || record.expiresAt < Date.now()) { socket.destroy(); return }
  const backend = backends.get(record.host)
  if (!backend || backend.destroyed) { socket.destroy(); return }
  if (rest.length) socket.unshift(Buffer.from(rest))
  splice(socket, backend)
}

controlServer.listen(CONTROL_PORT, '0.0.0.0', () => process.stderr.write('relay: control on :' + CONTROL_PORT + '\n'))
hopServer.listen(HOP_PORT, '0.0.0.0', () => process.stderr.write('relay: hop on :' + HOP_PORT + '\n'))
backendServer.listen(BACKEND_PORT, '0.0.0.0', () => process.stderr.write('relay: backends on :' + BACKEND_PORT + '\n'))


#!/usr/bin/env node
// SSH for core/remote, run by the app's own Node (Android ships no \`ssh\` binary).
//
// Two modes, each a one-shot process so a dead Host is a failed child rather than a stuck socket:
//
//   exec <timeoutSec> <command…>   run one command; stdout, then \`__SSH2_EXIT__ <code>\`
//   forward <remotePort> <readyMs> listen on a loopback port and pipe it to the Host's own
//                                  loopback listener; \`__SSH2_READY__ <port>\` once listening
//
// The forward uses direct-tcpip channels rather than \`ssh -L\`: it needs no server-side TCP
// forwarding (so \`AllowTcpForwarding=no\` Hosts work), and the app's own HttpURLConnection talks to
// a real 127.0.0.1 socket, so dsh's loopback-only bind and its \`Host\`-authority cookie both apply
// unchanged.
//
// The Host key is pinned, never prompted: \`host-sha256\` holds the SHA-256 of the Host key blob, and a
// mismatch is a hard failure. The private key is the app's own (\`id\`), and neither is ever logged.
import { readFileSync, existsSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import net from 'node:net'
import { Client } from 'ssh2'

// This file is ESM (the bundle is `"type": "module"`), so there is no `__dirname`.
const SELF_DIR = dirname(fileURLToPath(import.meta.url))
const HOME = process.env.DSH_REMOTE_HOME || join(SELF_DIR, 'home', 'largedroid')
const ID = join(HOME, 'id')
const HOST_SHA = join(HOME, 'host-sha256')
const SSH_PORT = Number(process.env.DSH_REMOTE_SSH_PORT || 22)
const SSH_USER = process.env.DSH_REMOTE_SSH_USER || 'arlinux'

const [mode, ...rest] = process.argv.slice(2)

/** The private key and pinned fingerprint, or a message thrown before any connection. */
function credentials() {
  if (!existsSync(ID)) throw new Error('no SSH private key at ' + ID)
  if (!existsSync(HOST_SHA)) throw new Error('no pinned Host fingerprint at ' + HOST_SHA)
  return {
    key: readFileSync(ID),
    hostHash: 'sha256',
    hostVerifier: (hash) => hash === readFileSync(HOST_SHA, 'utf8').trim(),
  }
}

/** Connects, runs [body], and always closes the connection. */
function connect(extra, body, onError) {
  const creds = credentials()
  const client = new Client()
  client.on('error', (error) => {
    process.stderr.write(String((error && error.message) || error) + '\n')
    process.exitCode = 1
    onError()
  })
  client.on('ready', () => body(client, () => client.end()))
  client.connect({
    host: '127.0.0.1',
    port: SSH_PORT,
    username: SSH_USER,
    ...creds,
    ...extra,
    readyTimeout: 15000,
  })
}

if (mode === 'exec') {
  const timeoutSec = Number(rest[0])
  // The probe's scripts read these from the remote shell environment (they are the Host's own
  // settings, not ours); a Host without them keeps dsh's default ~/.dsh. A single quote in a path
  // is closed and escaped the POSIX way, so the value stays one argument, never shell code.
  const Q = String.fromCharCode(39)
  const shq = (value) => Q + String(value).split(Q).join(Q + String.fromCharCode(92) + Q + Q) + Q
  const prefix = [
    process.env.DSH_REMOTE_DSH_HOME ? "export DSH_HOME=" + shq(process.env.DSH_REMOTE_DSH_HOME) : '',
    process.env.DSH_REMOTE_ENTRY ? "export DSH_REMOTE_ENTRY=" + shq(process.env.DSH_REMOTE_ENTRY) : '',
  ].filter(Boolean).join('; ')
  const command = (prefix ? prefix + '; ' : '') + rest.slice(1).join(' ')
  connect({}, (client, done) => {
    client.exec(command, (error, stream) => {
      if (error) {
        process.stderr.write(String(error.message) + '\n')
        process.exitCode = 1
        done()
        return
      }
      stream.pipe(process.stdout)
      stream.stderr.pipe(process.stderr)
      // A command that outlives its budget is killed by dropping the channel and the connection.
      const timer = setTimeout(() => {
        process.stderr.write('ssh command timed out after ' + timeoutSec + 's\n')
        process.exitCode = 1
        runQuietly(() => stream.close())
        runQuietly(done)
      }, timeoutSec * 1000)
      stream.on('close', (code) => {
        clearTimeout(timer)
        process.stdout.write('__SSH2_EXIT__ ' + (code === undefined ? 1 : code) + '\n')
        done()
      })
    })
  }, () => process.exit(1))
} else if (mode === 'forward') {
  const remote = Number(rest[0])
  const readyMs = Number(rest[1])
  const server = net.createServer((phone) => {
    // One Host connection per accepted phone socket: a plain two-way pipe.
    connect({}, (client, done) => {
      client.forwardOut('127.0.0.1', 0, '127.0.0.1', remote, (error, stream) => {
        if (error) {
          process.stderr.write(String(error.message) + '\n')
          phone.destroy()
          done()
          return
        }
        phone.pipe(stream)
        stream.pipe(phone)
        phone.on('error', () => runQuietly(done))
        phone.on('close', () => runQuietly(done))
        stream.on('error', () => phone.destroy())
      })
    }, () => phone.destroy())
  })
  server.on('error', (error) => {
    process.stderr.write(String(error.message) + '\n')
    process.exit(1)
  })
  server.listen(0, '127.0.0.1', () => {
    process.stdout.write('__SSH2_READY__ ' + server.address().port + '\n')
    // Hold the process while the forward lives; a closed stdin is the parent's stop signal.
    process.stdin.resume()
    process.stdin.on('end', () => server.close(() => process.exit(0)))
    process.stdin.on('close', () => server.close(() => process.exit(0)))
    // A bounded idle timer keeps the event loop referenced without pinning the process forever.
    const keepAlive = setInterval(() => {}, readyMs > 0 ? readyMs : 60_000)
    keepAlive.unref()
  })
} else if (mode === 'hop') {
  // Relay route: dial the relay's public hop port, present the one-time ticket as the first line,
  // then pipe the phone's socket straight to the relay (it joins this to the computer's dsh).
  const [relayHost, relayPortText, ticket, readyMsText] = rest
  const relayPort = Number(relayPortText)
  let listening = 0
  const server = net.createServer((phone) => {
    const upstream = net.connect(relayPort, relayHost)
    upstream.on('connect', () => {
      upstream.write(ticket + '\n')
      phone.pipe(upstream)
      upstream.pipe(phone)
    })
    upstream.on('error', () => phone.destroy())
    phone.on('error', () => upstream.destroy())
    phone.on('close', () => upstream.destroy())
    upstream.on('close', () => phone.destroy())
  })
  server.on('error', (error) => {
    process.stderr.write(String(error.message) + '\n')
    process.exit(1)
  })
  server.listen(0, '127.0.0.1', () => {
    listening = server.address().port
    process.stdout.write('__SSH2_READY__ ' + listening + '\n')
    process.stdin.resume()
    process.stdin.on('end', () => server.close(() => process.exit(0)))
    process.stdin.on('close', () => server.close(() => process.exit(0)))
  })
} else {
  process.stderr.write('usage: remote-ssh.cjs exec <timeoutSec> <command…> | forward <remotePort> <readyMs>\n')
  process.exit(2)
}

/** Best-effort close: a throwing cleanup must not mask the real failure. */
function runQuietly(close) {
  try { close() } catch {}
}

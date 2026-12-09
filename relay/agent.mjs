#!/usr/bin/env node
// The computer's side of the relay: keep a reverse tunnel open and splice it to dsh.
//
//   node agent.mjs --host <computerId> --relay <host> --token <shared> --dsh-port 3080
//
// The computer connects OUT to the relay (it is usually behind NAT, so the relay cannot dial it),
// authenticates with the shared token, and then keeps one long-lived connection. Every byte the
// relay sends on that connection is forwarded to this computer's own dsh listener, and every byte
// from dsh goes back. The relay therefore never dials the computer and holds no per-host state but
// the socket itself.
//
// The dsh listener must be on 127.0.0.1 (dsh's default bind): the agent connects to it locally and
// the relay never sees it.
import net from 'node:net'
import { hostname } from 'node:os'

const args = process.argv.slice(2)
const flag = (name, fallback) => {
  const at = args.indexOf('--' + name)
  return at >= 0 && args[at + 1] ? args[at + 1] : fallback
}

const computer = flag('host', hostname())
const relayHost = flag('relay', process.env.RELAY_HOST || '')
const relayPort = Number(flag('relay-port', process.env.RELAY_BACKEND_PORT || 9443))
const token = flag('token', process.env.RELAY_TOKEN || '')
const dshPort = Number(flag('dsh-port', process.env.DSH_PORT || 3080))
const retryMs = Number(flag('retry', process.env.RELAY_RETRY_MS || 5000)) || 5000

if (!relayHost || !token) {
  process.stderr.write('agent: --relay and --token are required\n')
  process.exit(2)
}
if (!Number.isInteger(dshPort) || dshPort <= 0 || dshPort > 65535) {
  process.stderr.write('agent: --dsh-port must be a port\n')
  process.exit(2)
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

/** Pipes the relay's socket to this computer's dsh listener, both ways. */
function toDsh(relay) {
  const dsh = net.connect(dshPort, '127.0.0.1')
  dsh.on('connect', () => {
    relay.pipe(dsh)
    dsh.pipe(relay)
  })
  const kill = () => { relay.destroy(); dsh.destroy() }
  dsh.on('error', kill)
  relay.on('error', kill)
  dsh.on('close', kill)
  relay.on('close', kill)
}

/** One tunnel attempt. Resolves when the tunnel ends; the caller reconnects. */
async function once() {
  return new Promise((resolve) => {
    const relay = net.connect(relayPort, relayHost)
    let handshake = ''
    let ready = false

    const fail = (reason) => {
      if (!ready) process.stderr.write('agent: ' + reason + '\n')
      relay.destroy()
    }

    relay.on('connect', () => {
      // The first line is the handshake: `AUTH <token> <computerId>`.
      relay.write('AUTH ' + token + ' ' + computer + '\n')
    })
    relay.on('data', (chunk) => {
      if (ready) return
      handshake += chunk.toString('utf8')
      const at = handshake.indexOf('\n')
      if (at < 0) return
      const line = handshake.slice(0, at).trim()
      const rest = handshake.slice(at + 1)
      if (line !== 'OK') {
        process.stderr.write('agent: relay refused the tunnel (' + line + ')\n')
        relay.destroy()
        return
      }
      ready = true
      process.stderr.write('agent: tunnel up for ' + computer + '\n')
      // Whatever followed the handshake is already part of the pipe.
      if (rest.length) relay.unshift(Buffer.from(rest))
      // Switch from the handshake reader to the raw pipe.
      relay.removeAllListeners('data')
      toDsh(relay)
    })
    relay.on('error', (error) => fail('tunnel error: ' + error.message))
    relay.on('close', () => {
      resolve()
    })
  })
}

process.stderr.write('agent: computer=' + computer + ' relay=' + relayHost + ':' + relayPort + ' dsh=127.0.0.1:' + dshPort + '\n')
let stopping = false
process.once('SIGINT', () => { stopping = true; process.exit(0) })
process.once('SIGTERM', () => { stopping = true; process.exit(0) })

while (!stopping) {
  try {
    await once()
  } catch (error) {
    process.stderr.write('agent: ' + String((error && error.message) || error) + '\n')
  }
  if (stopping) break
  await sleep(retryMs)          // a dropped tunnel is retried, never fatal
}

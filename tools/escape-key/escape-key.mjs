#!/usr/bin/env node
// Makes escape keys for Curbox. See README.md next to this file.
//
// Curbox's utils/EscapeKey.kt and the anti uninstall app's EscapeKey.kt read the same format, so
// change all three together.

import { spawnSync } from 'node:child_process'
import { createPrivateKey, createPublicKey, generateKeyPairSync, sign, verify } from 'node:crypto'
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { homedir } from 'node:os'
import { dirname, join } from 'node:path'

const ALPHABET = '0123456789ABCDEFGHJKMNPQRSTVWXYZ'
const REQUEST_LENGTH = 10
const DEFAULT_KEY_FILE = join(homedir(), '.config', 'curbox', 'escape-key.pem')
const DEFAULT_EXPIRY = '1d'
const UNITS = { m: 60_000, h: 3_600_000, d: 86_400_000, w: 604_800_000 }

function fail(message) {
  console.error(message)
  process.exit(1)
}

function usage() {
  fail(`Usage:
  node tools/escape-key/escape-key.mjs make <request code> [--expires 1d] [--copy] [--key <file>]
  node tools/escape-key/escape-key.mjs keygen [--key <file>]
  node tools/escape-key/escape-key.mjs public [--key <file>]

--expires takes 30m, 12h, 3d, 2w, or a date such as 2026-12-31T18:00 (your local time).
The default is ${DEFAULT_EXPIRY}. --copy also puts the key on the clipboard. The private key file defaults to ${DEFAULT_KEY_FILE}.`)
}

/** Upper case without spaces or dashes, reading O as 0 and I or L as 1. Null if anything else is left. */
function normalize(text) {
  const code = text.toUpperCase().replace(/[^0-9A-Z]/g, '').replace(/O/g, '0').replace(/[IL]/g, '1')
  return [...code].every((c) => ALPHABET.includes(c)) ? code : null
}

function base32(bytes) {
  let out = ''
  let buffer = 0
  let bits = 0
  for (const byte of bytes) {
    buffer = (buffer << 8) | byte
    bits += 8
    while (bits >= 5) {
      bits -= 5
      out += ALPHABET[(buffer >> bits) & 31]
    }
    buffer &= (1 << bits) - 1
  }
  if (bits > 0) out += ALPHABET[(buffer << (5 - bits)) & 31]
  return out
}

function parseExpiry(text, now) {
  const span = /^(\d+)\s*([mhdw])$/i.exec(text.trim())
  if (span) return now + Number(span[1]) * UNITS[span[2].toLowerCase()]
  const time = Date.parse(text)
  return Number.isNaN(time) ? null : time
}

function message(request, expiresAtMinutes) {
  return Buffer.from(`curbox-escape:1:${request}:${expiresAtMinutes}`, 'utf8')
}

function publicKeyText(key) {
  return createPublicKey(key).export({ type: 'spki', format: 'der' }).toString('base64')
}

function readPrivateKey(file) {
  if (!existsSync(file)) fail(`No private key at ${file}. Make one with: keygen`)
  return createPrivateKey(readFileSync(file))
}

function keygen(file) {
  if (existsSync(file)) {
    fail(`${file} already exists. A new key stops every older escape key from working once the apps ship it, so move the old one away first if you really mean it.`)
  }
  const { privateKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' })
  mkdirSync(dirname(file), { recursive: true, mode: 0o700 })
  writeFileSync(file, privateKey.export({ type: 'pkcs8', format: 'pem' }), { mode: 0o600, flag: 'wx' })
  console.log(`Private key saved to ${file}. Back it up somewhere safe and never commit it.`)
  console.log(`Put this public key in PUBLIC_KEY in both EscapeKey.kt files:\n${publicKeyText(privateKey)}`)
}

/** Tries the clipboard tool of each system in turn. Returns false if none worked. */
function copy(text) {
  const tools = [['pbcopy'], ['wl-copy'], ['xclip', '-selection', 'clipboard'], ['clip']]
  return tools.some(([command, ...args]) => spawnSync(command, args, { input: text }).status === 0)
}

function make(requestText, expiresText, file, shouldCopy) {
  const request = normalize(requestText ?? '')
  if (!request || request.length !== REQUEST_LENGTH) {
    fail(`"${requestText}" is not a request code. It has ${REQUEST_LENGTH} letters and numbers, like ABCDE-12345.`)
  }
  const now = Date.now()
  const expiresAt = parseExpiry(expiresText, now)
  if (expiresAt == null) fail(`Could not read the expiry "${expiresText}".`)
  if (expiresAt <= now) fail('That expiry is already over.')
  // Rounded down, so a key never lasts longer than asked.
  const expiresAtMinutes = Math.floor(expiresAt / 60_000)

  const privateKey = readPrivateKey(file)
  const signed = message(request, expiresAtMinutes)
  const signature = sign('sha256', signed, { key: privateKey, dsaEncoding: 'ieee-p1363' })
  if (!verify('sha256', signed, { key: createPublicKey(privateKey), dsaEncoding: 'ieee-p1363' }, signature)) {
    fail('The key did not check out. Nothing was made.')
  }
  const expiry = Buffer.alloc(4)
  expiry.writeUInt32BE(expiresAtMinutes)
  const key = base32(Buffer.concat([expiry, signature])).match(/.{1,5}/g).join('-')

  const shownRequest = `${request.slice(0, 5)}-${request.slice(5)}`
  console.error(`Escape key for ${shownRequest}, works until ${new Date(expiresAtMinutes * 60_000).toLocaleString()}:`)
  console.log(key)
  if (shouldCopy) console.error(copy(key) ? 'Copied to the clipboard.' : 'Could not reach the clipboard. Copy the key above.')
}

function option(args, name, fallback) {
  const index = args.indexOf(name)
  if (index < 0) return fallback
  const value = args[index + 1]
  if (value == null) usage()
  args.splice(index, 2)
  return value
}

const args = process.argv.slice(2)
const command = args.shift()
const keyFile = option(args, '--key', DEFAULT_KEY_FILE)
const expires = option(args, '--expires', DEFAULT_EXPIRY)
const copyIndex = args.findIndex((arg) => arg === '--copy' || arg === '-c')
const shouldCopy = copyIndex >= 0
if (shouldCopy) args.splice(copyIndex, 1)

switch (command) {
  case 'make':
    if (args.length !== 1) usage()
    make(args[0], expires, keyFile, shouldCopy)
    break
  case 'keygen':
    keygen(keyFile)
    break
  case 'public':
    console.log(publicKeyText(readPrivateKey(keyFile)))
    break
  default:
    usage()
}

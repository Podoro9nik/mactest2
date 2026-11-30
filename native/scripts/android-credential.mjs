import { spawnSync } from 'node:child_process';
import { randomBytes, createCipheriv } from 'node:crypto';
import { mkdir, writeFile } from 'node:fs/promises';
import { dirname, resolve } from 'node:path';

const source = process.env.CHIIKAWIZATOR_SECRET_FILE;
const target = process.env.CHIIKAWIZATOR_ANDROID_CREDENTIAL_FILE;
if (!source || !target || process.platform !== 'win32') throw new Error('Configure private credential file paths on Windows.');
// Child output is captured in memory, never forwarded to the terminal or a log.
const script = `[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
Add-Type -AssemblyName System.Security
$data = [IO.File]::ReadAllBytes($env:CHIIKAWIZATOR_SECRET_FILE)
$plain = [Security.Cryptography.ProtectedData]::Unprotect($data, $null, [Security.Cryptography.DataProtectionScope]::CurrentUser)
try { $out = [Console]::OpenStandardOutput(); $out.Write($plain, 0, $plain.Length); $out.Flush() } finally { [Array]::Clear($plain, 0, $plain.Length) }`;
const child = spawnSync('powershell.exe', ['-NoProfile', '-NonInteractive', '-EncodedCommand', Buffer.from(script, 'utf16le').toString('base64')], { windowsHide: true, maxBuffer: 4096 });
if (child.status !== 0 || !child.stdout?.length) throw new Error('Could not open the Windows-protected build credential.');
const plain = child.stdout;
const wrapping = randomBytes(32), nonce = randomBytes(12);
try {
  if (!plain.subarray(0,4).equals(Buffer.from('pza_')) || plain.length < 20 || /\s/.test(plain.toString())) throw new Error('Invalid API credential format.');
  const cipher = createCipheriv('aes-256-gcm', wrapping, nonce);
  const payload = Buffer.concat([cipher.update(plain), cipher.final(), cipher.getAuthTag()]);
  await mkdir(dirname(resolve(target)), { recursive: true });
  await writeFile(target, JSON.stringify({WRAP:wrapping.toString('base64'),NONCE:nonce.toString('base64'),PAYLOAD:payload.toString('base64')}), {mode:0o600});
  console.log('Prepared encrypted Android credential material.');
} finally { plain.fill(0); wrapping.fill(0); }

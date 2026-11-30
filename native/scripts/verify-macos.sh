#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"
APP="$ROOT/native/desktop/target/release/bundle/macos/Chiikawizator.app"
BIN="$APP/Contents/MacOS/chiikawizator"
OUT="$ROOT/native/verification"
mkdir -p "$OUT"
"$BIN" --self-test > "$OUT/self-test.json"
# Both runs are read-only: the second validates retrieval from the macOS Keychain.
for check in first keychain; do
  # Reports uploaded from public CI must not disclose the personal account balance.
  "$BIN" --check-connection | node --input-type=module -e '
    let data=""; for await(const part of process.stdin)data+=part;
    const r=JSON.parse(data);
    if(!r.ok||!Number.isFinite(r.available)||r.currency!=="RUB")process.exit(1);
    console.log(JSON.stringify({ok:true,currency:r.currency,quoteModel:r.quote.model,balanceValidated:true}));
  ' > "$OUT/connection-$check.json"
done
codesign --verify --deep --strict --verbose=2 "$APP" 2> "$OUT/codesign.txt"
for language in ru en ja; do
  report="$OUT/gui-$language.json"
  data="$(mktemp -d "${TMPDIR:-/tmp}/chiikawa-smoke.XXXXXX")"
  CHIIKAWIZATOR_OFFLINE=1 CHIIKAWIZATOR_TEST_DATA="$data" CHIIKAWIZATOR_TEST_LANGUAGE="$language" \
    caffeinate -dimsu "$BIN" --smoke-report "$report" > "$OUT/gui-$language.log" 2>&1 &
  pid=$!
  ready=false
  for attempt in $(seq 1 90); do
    if [[ -s "$report" ]]; then ready=true; break; fi
    if ! kill -0 "$pid" 2>/dev/null; then break; fi
    sleep 1
  done
  if [[ "$ready" != true ]]; then
    kill "$pid" 2>/dev/null || true
    echo "Native WebKit UI smoke timed out ($language)" >&2
    exit 1
  fi
  sleep 2
  screencapture -x "$OUT/gui-$language.png"
  kill "$pid" 2>/dev/null || true
  wait "$pid" 2>/dev/null || true
  pkill -f "^$BIN --smoke-report $report$" 2>/dev/null || true
  sleep 1
done
node --input-type=module -e '
import fs from "node:fs";
const root="native/verification/";
for(const name of ["self-test","connection-first","connection-keychain"]){const r=JSON.parse(fs.readFileSync(root+name+".json"));if(!r.ok)throw Error(name+" failed");}
for(const lang of ["ru","en","ja"]){const r=JSON.parse(fs.readFileSync(root+"gui-"+lang+".json"));if(!r.ready||r.language!==lang||!r.nativeWindowFitsWorkArea)throw Error("Native UI failed: "+lang);}
'
for image in native/desktop/target/release/bundle/dmg/*.dmg; do
  hdiutil verify "$image" >> "$OUT/dmg-verification.txt"
  shasum -a 256 "$image" >> "$OUT/SHA256SUMS.txt"
done

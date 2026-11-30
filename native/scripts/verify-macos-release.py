"""Verify a locally unpacked macOS application without printing personal credentials."""
import base64,hashlib,importlib.util,json,plistlib,struct,sys
from pathlib import Path
root=Path(__file__).resolve().parents[2]
spec=importlib.util.spec_from_file_location('credential_verifier',root/'native/scripts/verify-android-release.py')
module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
app=Path(sys.argv[1]);arch=sys.argv[2]
key=module.key_bytes()
patterns=[key,key.decode().encode('utf-16le'),base64.b64encode(key)]
files=[p for p in app.rglob('*') if p.is_file()]
leaks=[];obsolete=[]
for file in files:
 data=file.read_bytes()
 if any(p in data for p in patterns):leaks.append(str(file.relative_to(app)))
 if any(p in data for p in [b'elyum.ai',b'ELYUM_MCP_KEY',b'ek_mcp_']):obsolete.append(str(file.relative_to(app)))
plist=plistlib.loads((app/'Contents/Info.plist').read_bytes())
binary=(app/'Contents/MacOS/chiikawizator').read_bytes()
magic,cpu=struct.unpack('<II',binary[:8])
expected=0x100000c if arch=='arm64' else 0x1000007
minimum=None
offset=32
for _ in range(struct.unpack_from('<I',binary,16)[0]):
 command,size=struct.unpack_from('<II',binary,offset)
 if command in (0x32,0x24):
  version=struct.unpack_from('<I',binary,offset+(12 if command==0x32 else 8))[0]
  minimum=(version>>16,(version>>8)&255,version&255)
 offset+=size
checks={'version':plist.get('CFBundleShortVersionString')=='5.0.0','upgradeIdentity':plist.get('CFBundleIdentifier')=='app.chiikawizator.rune','executable':plist.get('CFBundleExecutable')=='chiikawizator','architecture':magic==0xfeedfacf and cpu==expected,'deploymentTarget':minimum==(11,0,0),'noPlaintextKey':not leaks,'noObsoleteProvider':not obsolete}
result={'passed':all(checks.values()),'architecture':arch,'minimumMacOS':minimum,'checks':checks,'filesScanned':len(files),'binarySha256':hashlib.sha256(binary).hexdigest()}
print(json.dumps(result,indent=2));sys.exit(0 if result['passed'] else 1)

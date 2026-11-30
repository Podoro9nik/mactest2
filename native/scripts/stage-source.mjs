// Stage the current desktop renderer and shared core, never private files or old providers.
import { lstat, mkdir, readdir, readFile, realpath, writeFile, unlink } from 'node:fs/promises';
import { dirname, isAbsolute, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
const root=resolve(dirname(fileURLToPath(import.meta.url)),'../..');
const withAndroid=process.argv.includes('--with-android');
const target=resolve(process.argv.slice(2).find(arg=>!arg.startsWith('--'))||join(root,'build/mactest2-ci'));
const build=await realpath(join(root,'build'));
await mkdir(target,{recursive:true});
const relTarget=relative(build,await realpath(target));
if(!relTarget||relTarget.startsWith('..')||isAbsolute(relTarget))throw Error('Staging must remain below workspace/build.');
const excluded=new Set(['node_modules','target','build','.git','.gradle','.kotlin','.idea','__pycache__','verification','encrypted-artifacts','ui-dist','artifacts','vendor']);
const files=[];
async function visit(directory){for(const item of await readdir(directory,{withFileTypes:true})){
 const source=join(directory,item.name),rel=relative(root,source).replaceAll('\\','/');
 if(excluded.has(item.name)&&rel!=='native/ui/vendor')continue;
 if(item.isSymbolicLink()||(await lstat(source)).isSymbolicLink()||/\.(?:jks|keystore|log|enc|exe|apk|dmg|zip|pdb|key|pem|pfx)$/.test(item.name)||item.name==='local.properties'||item.name.includes('.secret.')||item.name.startsWith('.env'))continue;
 if(item.isDirectory())await visit(source);else files.push({source,rel});
}}
for(const path of ['native/desktop','native/ui','native/shared','native/scripts','rune-app/src/backend','rune-app/assets/characters'])await visit(join(root,path));
if(withAndroid)await visit(join(root,'native/android'));
for(const rel of ['native/package.json','native/package-lock.json','native/README.md','native/CHANGELOG.md','native/CONTRACT.md','native/build-windows.ps1',...(withAndroid?['native/build-android.ps1']:[]),'rune-app/src/credentials.rs','.github/workflows/native-build.yml','.github/workflows/macos-arm64-fallback.yml','.gitignore']){
 try{await lstat(join(root,rel));files.push({source:join(root,rel),rel});}catch(error){if(error.code!=='ENOENT')throw error;}
}
for(const file of files){file.bytes=await readFile(file.source);if(/pza_[A-Za-z0-9]{28,}|(?:ek_mcp_|ek_live_)[A-Za-z0-9_-]{20,}|-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----/.test(file.bytes.toString('utf8')))throw Error('Credential-like string in '+file.rel);}
// Only generated publication paths are synchronized; root workspace and .git are untouched.
const keep=new Set(files.map(x=>x.rel));
async function prune(directory){for(const entry of await readdir(directory,{withFileTypes:true})){
 const path=join(directory,entry.name);if(entry.isSymbolicLink()||(await lstat(path)).isSymbolicLink())throw Error('Unsafe publication symlink.');
 const rel=relative(target,path).replaceAll('\\','/');if(entry.isDirectory())await prune(path);else if(!keep.has(rel))await unlink(path);
}}
for(const folder of ['native/desktop','native/ui','native/shared','native/scripts','rune-app',...(withAndroid?['native/android']:[])]){try{await prune(join(target,folder));}catch(error){if(error.code!=='ENOENT')throw error;}}
for(const rel of ['.github/workflows/rune-build.yml','rune-source-manifest.json'])await unlink(join(target,rel)).catch(e=>{if(e.code!=='ENOENT')throw e;});
for(const {rel,bytes}of files){await mkdir(dirname(join(target,rel)),{recursive:true});await writeFile(join(target,rel),bytes);}
await writeFile(join(target,'README.md'),await readFile(join(root,'native/README.md')));
await writeFile(join(target,'desktop-source-manifest.json'),JSON.stringify({version:'5.0.0',files:files.map(x=>x.rel).sort()},null,2)+'\n');
console.log(`Staged ${files.length} reviewed desktop files; credential scan passed.`);

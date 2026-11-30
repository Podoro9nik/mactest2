import { mkdir, copyFile, cp } from 'node:fs/promises';
import { resolve, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
const root=resolve(dirname(fileURLToPath(import.meta.url)),'..');
const source=resolve(root,'ui'), dest=resolve(root,'ui-dist');
await mkdir(dest,{recursive:true});
for(const file of ['index.html','app.js','i18n.js','styles.css']) await copyFile(resolve(source,file),resolve(dest,file));
for(const folder of ['assets','vendor']) await cp(resolve(source,folder),resolve(dest,folder),{recursive:true});
console.log('Staged production interface without test fixtures or screenshots.');


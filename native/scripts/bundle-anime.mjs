import { copyFile, mkdir } from 'node:fs/promises';
import { resolve, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
const root=resolve(dirname(fileURLToPath(import.meta.url)),'..');
await mkdir(resolve(root,'ui/vendor'),{recursive:true});
await copyFile(resolve(root,'node_modules/animejs/dist/bundles/anime.esm.min.js'),resolve(root,'ui/vendor/anime.esm.min.js'));
await copyFile(resolve(root,'node_modules/animejs/LICENSE.md'),resolve(root,'ui/vendor/ANIMEJS-LICENSE.txt'));
console.log('Bundled Anime.js locally; no CDN runtime dependency.');


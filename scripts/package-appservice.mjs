import {cp, mkdir, readFile, writeFile, rm} from 'node:fs/promises';
const app = process.argv[2];
if (!['interval', 'field'].includes(app)) throw Error('Choose interval or field.');
const output = `release/appservice-${app}`;
await rm(output, {recursive:true, force:true});
await mkdir(`${output}/api`, {recursive:true});
await cp(`apps/${app}/site`, `${output}/site`, {recursive:true});
await cp(`apps/${app}/api/handlers.js`, `${output}/api/handlers.js`);
await cp(`apps/${app}/api/lib`, `${output}/api/lib`, {recursive:true});
await cp('scripts/appservice-server.cjs', `${output}/server.cjs`);
await writeFile(`${output}/appservice-app.json`, JSON.stringify({app})+'\n');
const pkg = JSON.parse(await readFile(`apps/${app}/api/package.json`, 'utf8'));
pkg.main = 'server.cjs';
pkg.scripts = {start:'node server.cjs'};
await writeFile(`${output}/package.json`, JSON.stringify(pkg,null,2)+'\n');
// Package name, dependencies and engines are unchanged. Install production
// dependencies from the same lock using Node 22 on the deployment platform.
await cp(`apps/${app}/api/package-lock.json`, `${output}/package-lock.json`);
console.log(`Packaged ${app} for Node 22 App Service: ${output}`);

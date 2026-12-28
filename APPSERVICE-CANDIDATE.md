# Local candidate: FIELD and Interval on Azure App Service Free

Status: **local candidate only**. No Azure changes, source pushes, workflow changes, or deployment. Base `8fba64d` from GrimSyntaxCloud/javascript-showcase. Local tests used Node 22.24.0; existing static Pages check ran under Node 25.9 (root requires >=24).

Both projects currently point to the old Static Web Apps resources. The old workflow and source are preserved. The additional generator produces standalone single-origin Node entry points:
- `release/appservice-field` and `release/appservice-interval`
- `npm start` invokes `node server.cjs`, defaults to `0.0.0.0` and the platform's `PORT`
- static assets and existing API routes on the same origin; old handler logic untouched
- original CSP, frame, content-type and referrer headers carried across; HSTS and restricted Permissions-Policy added (FIELD optional same-origin geolocation retained)
- explicit static file allowlist; no API sources/config/package metadata publicly served
- 16 KiB raw registration body bound before parsing; existing validation and discard-only behavior retained; no credential/form/URL logging added

## Verify from clean checkout locally

With Node 22:
```sh
npm ci --prefix apps/field/api
npm ci --prefix apps/interval/api
npm audit --prefix apps/field/api --audit-level=low
npm audit --prefix apps/interval/api --audit-level=low
npm test --prefix apps/field/api
npm test --prefix apps/interval/api
node scripts/package-appservice.mjs field
node scripts/package-appservice.mjs interval
npm ci --omit=dev --prefix release/appservice-field
npm ci --omit=dev --prefix release/appservice-interval
npm audit --omit=dev --prefix release/appservice-field --audit-level=low
npm audit --omit=dev --prefix release/appservice-interval --audit-level=low
node --test tests/appservice-smoke.cjs
```

Use Node >=24 separately for `npm run check` (existing GitHub Pages artifact remains only Meme Press/Still).
The smoke suite launches isolated loopback child processes on random ports, uses a disposable local MongoMemoryServer and a seeded cache hit (no Azure connection, location request, MET traffic, or real form data). It checks health, weather response/invalid coordinate/cache hit, assets, security headers, registration valid/invalid/oversized including chunked, unchanged statistics, source 404 and clean unavailable response without FIELD DB config.

## Deployment prerequisites — no resource creation authorized here

1. Confirm active Azure for Students, spending protection intact and no paid SKU changes. Check spare Web App slots and load in an existing Free F1 plan; keep public cold-start limitations explicit. A separate application for each candidate, not a redeploy over any of the seven existing demos, would preserve other runtime and credential boundaries. Interval needs no database or external settings.
2. FIELD dependency audit was blocked by MongoDB 6.22.0: critical GHSA-qmhq-mh7j-xr7c, moderate GHSA-c5cf-gf4q-92vj. Full audit additionally flagged the test driver's nested MongoDB via mongodb-memory-server/core. Candidate pins production MongoDB 7.9.1 and test server 12.1.0. Both full and production audits return zero findings; original tests and package smoke passed. **Do not deploy FIELD until actual Student Cosmos Mongo wire/API compatibility is confirmed** (old documented Cosmos 4.2 is not enough for the new driver; 4.4+ required). A local MongoMemoryServer result does not establish Cosmos parity.
3. Confirm existing Free Tier Cosmos DB limits. Use a separate FIELD-scoped DB user/credential, collection and configuration, not a cross-app owner key. Preserve 64 fixed cache slots plus the global gate, Cosmos Mongo `_ts` TTL 345600 seconds, and the existing hard cache expiry and provider backoff. A fresh cache is acceptable (weather-only, no customer history). Keep the connection value in App Service environment, never source or command outputs. Use `MONGODB_URI`, `MONGODB_DATABASE`, `MONGODB_COLLECTION`, with the existing TLS and retryWrites=false settings. Verify the exact actual engine/wire support and an ordinary read/write from the scoped collection before enabling the public weather route.
4. Package source with production dependency install from the lock on Azure's Linux Node22 runtime (or a verified compatible Linux artifact). **Never upload the Mac-generated node_modules.** In App Service set the platform startup to `npm start`, optionally use authorized Oryx build automation, HTTPS-only TLS and deployment auth protection matching other demos. No tokens/settings embedded in the ZIP. Verify deployed package identity and status, and do not replace original SWA workflow/source without an approved separate migration.
5. First smoke Interval /, assets, /api/health, /api/statistics and fictional registration (including failure), verify discard-only state and literal text. Smoke FIELD /, local city index, /api/health, one ordinary manual city forecast, unit conversion, invalid coordinates and provider cache behavior. Keep geolocation optional. Confirm HTML/asset/app identity and actual endpoint, not merely 200. Only then relink the portfolio. Review browser resize, motion switch, and actual cold-start behavior. Existing source documentation remains historical SWA, update deployment notes only when new host actually verified.

No public writes were made during this preparation. Local package release folders are ignored by git. Current candidate's tests and helper scripts can be reviewed before any external changes.

## Updated blocker: confirmed Cosmos MongoDB 4.2 (Dec 29)

Live student account's Features explicitly reports MongoDB server 4.2, Online, opted-in Free Tier with 1000 RU/s account cap. Do not deploy the Node FIELD candidate: MongoDB Node driver 7.6 and later require MongoDB 4.4 or newer ([driver upgrade documentation](https://www.mongodb.com/docs/drivers/node/current/reference/upgrade/)). [GHSA-qmhq-mh7j-xr7c](https://github.com/advisories/GHSA-qmhq-mh7j-xr7c) affects driver versions >=3.3.3 and <7.8.0; [GHSA-c5cf-gf4q-92vj](https://github.com/advisories/GHSA-c5cf-gf4q-92vj) affects >=6.7.0 and <7.9.0. The intersection leaves no supported modern Node driver that is both compatible with 4.2 and audit-clean. Fixed TLS non-SRV hosts are an official mitigation for the first advisory, and FIELD has no OIDC callbacks, but those facts do not eliminate npm audit's findings. Do not bypass the audit, use an unofficial patched driver, downgrade to obsolete driver releases, or change the shared Cosmos account version merely to restore a portfolio demo.

**Alternative validated at the driver level:** official MongoDB Java Sync driver 5.17.0 is current on Maven Central and still declares minimum supported MongoDB server **4.2**, wire version **8**, in [the exact tagged source](https://github.com/mongodb/mongo-java-driver/blob/r5.17.0/driver-core/src/main/com/mongodb/connection/ServerDescription.java). Both OSV and GitHub Advisory Database exact Maven package-version lookups for org.mongodb:mongodb-driver-sync, mongodb-driver-core, and bson 5.17.0 returned no advisories. This is not a full future-app audit. Official [Azure Java runtime policy](https://learn.microsoft.com/azure/app-service/language-support-policy) includes Java 21; [Azure Java deployment docs](https://learn.microsoft.com/en-us/azure/app-service/configure-language-java) support packaged executable JARs. Verify actual Java SE 21 option and quota on the student's existing F1 plan before creating any new app. No new paid database or server-version change is required in principle.

Recommended implementation: port only FIELD's two server routes and existing cache/gate to a small Java SE service using the official driver, keep all HTML/CSS/JS/assets unchanged. Preserve global Mongo conditional atomic update, 1.5-second gate, provider Last-Modified, Expires, 403/429 shared backoff, 64-slot bounded storage, hard 96-hour expiry, 96-hour Cosmos _ts TTL, fixed HTTPS provider, attribution, no user history or raw coordinates. Verify exact dependency graph, Java 21 JAR, package/static headers, local integration against original behavior and then scoped student Cosmos parity and real forecast before relinking. Treat all older SWA documents and links as historical. Interval remains independent and locally ready.

No Java app has been created, deployed or tested against live Cosmos; no changes to Azure, billing, or GitHub were made.

# Azure for Students App Service deployment

2026-12-28. Both apps use an existing Linux App Service Free (F1) plan in Belgium Central. No paid plan, subscription upgrade, or extra provisioned database throughput was requested. The existing seven apps were not redeployed. This branch preserves the original Static Web Apps workflow/source for history; it is **not** the old production release path.

## Source and package identity

The deployed source is commit `a43c25f756d984ab5fbc5916606397d30dac144b`.
- Interval: https://gsc-interval-student-be.azurewebsites.net/ — Node 22 LTS, startup `npm start`. A Linux Cloud Shell built the package with Node 24.24.0, production-only pinned npm install and zero npm audit findings; local package tests ran on Node 22.24.0. Production ZIP SHA-256: `5a9dccc9a4d9a65b3df31529a12810802c9e0ab67aa38bdc02781325e13f3044`.
- FIELD: https://gsc-field-student-be.azurewebsites.net/ — Java SE 21, startup `java -Xms32m -Xmx128m -XX:ActiveProcessorCount=2 -jar /home/site/wwwroot/app.jar`. The Cloud Shell JDK 17 compiled the same production source for Java 17 bytecode; the packaged app runs in Java 21. The Java 21 integration tests were compiled and run independently before release. The four Maven Central runtime JARs match the pinned SHA-256 manifest. Production ZIP SHA-256: `23a472783f54e48edd89eb09cd1c13c64c2ca0d0b0b0a13be3aaaffb5744a613`.

Both packages were ZIP-deployed with build automation disabled after staging dependencies from the lock/checksums. HTTPS-only, minimum TLS 1.2, FTP disabled and SCM/FTP basic publishing auth disabled on the new apps. No credentials belong in the repo, packages, logs, or documentation.

## FIELD cache
The active Cosmos DB for MongoDB account is 4.2; patched supported Node drivers for the currently reported advisories require 4.4+. The Java sync driver 5.17.0 supports wire version 8 and had zero known OSV advisories across the four runtime dependencies checked. The Java implementation reuses the exact original browser assets. It uses one isolated weather-cache collection with an `_id` shard key, `_id` index and `_ts` TTL 345600 seconds, shared 400 RU/s database throughput, bounded cache entries, a shared provider rate gate and only find/insert/update privileges over that collection. The scoped connection uses direct MongoDB over verified TLS, with retryable writes disabled. A new scoped credential was generated within the authorized cloud shell and stored only in the new App Service configuration.

## Live acceptance
- Interval: homepage, CSS/JS/font returned 200; API health confirms no persistence; fictional valid registration returned a clear discarded/no-real-registration confirmation; invalid input returned 400; statistics were unchanged before/after; source paths returned 404.
- FIELD: platform startup probe eventually passed after transient startup failures. Homepage and all frontend assets returned 200 with security headers; actual scoped Cosmos health returned shared/ok; invalid coordinates returned 400; a cold named Paris forecast returned real model time series, with geometry omitted, and a repeat returned equal JSON. Private server source paths returned 404.

Java release build can be regenerated on Linux using the checked-in source/lock hash manifest. With only JDK 17 available, use `FIELD_JAVA_RELEASE=17 FIELD_ARTIFACT_ONLY=1 sh build-local.sh` to package production classes; run the Java 21 integration tests separately (see README). The original Node backend is historical and is not the deployed FIELD adapter. Do not switch to the Node candidate on Cosmos 4.2 or trigger old SWA production deployment expecting it to repair the current apps.

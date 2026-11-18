# Third-party notices

`catalog.json` records reviewed external runtime coordinates, exact artifact SHA-256 and content-addressed license/notice documents. `texts/` contains complete offline text; `poms/` preserves the published metadata used for review. `provenance.json` records extracted or upstream sources and raw/text hashes. This does not grant a license to Xallor itself.

Current profile-enabled graphs after the 2026-11-18 upgrade: Android debug 113 external components, Android release 110, server 26 (134 unique coordinates in that configuration; 137 across both profile variants). Every resolved artifact is checked before display deduplication. Android includes two asset-source entries: Simple Icons 16.36.0 and SVGL at c0ec7ab121354ac1096b17b3aebbb293c8ce5600. The native registry now contains the prototype's 13 brands, with reviewed source SVGs and generated resource hashes in `brand-assets/`. Twelve use native vectors; Google's filter/gradient SVG is rendered to a transparent 256px PNG during maintenance, preserving the original source. GitHub/Notion have dark variants; AWS uses both upstream variants. The HTML qrcode-generator is not an Android dependency; native QR functionality uses ZXing. Actual new APK packaging/device validation is recorded separately in the milestone evidence and [upgrade record](../docs/dependency-target-upgrade-2026-11-18.md).

The catalog retains archive-embedded LICENSE/NOTICE texts, CameraX's additional libyuv BSD text, Bouncy Castle's actual embedded license, Kotlin JVM stdlib's Boost/ThreeTen and origin attributions, and kotlin-reflect's bundled Protocol Buffers notice. Eclipse/SLF4J/SQLite texts are copied from their actual runtime JARs. The unmodified corresponding source JAR for `org.eclipse.angus:jakarta.mail:2.0.5` is included in `source-archives/`, with its Maven Central URL and hash; the server distribution includes it. Source archives are not executed by the application.

The upgrade retains Camera core 1.6.2's additional libyuv text, reviews exact Guava parent/legacy POM license declarations, and includes Checker Framework 3.43.0's actual embedded MIT text. Unknown additional licenses, unreviewed inherited coordinates and changes to the pinned Checker text remain rejected. JUnit 6 and UIAutomator belong to the test graphs and do not add entries to the product runtime catalog.

The 2026-11-03 brand build's actual debug APK contains 95 entries and 10 complete documents; exact graph and text hashes passed. The installed API 30 resource test also reads both asset-source licenses. See `evidence/native-brands-2026-11-03/`. This does not supersede the separate historical server distribution check or prove release APK packaging.

`gradle/third-party.gradle` generates variant-specific offline assets and server distribution material. Missing coordinates, artifact drift and missing/modified text fail the task. Every package/check invocation audits actual resolved artifacts; normal builds do not fetch license websites. Generated output is pruned inside the declared build directory so removed dependencies do not leave stale notices. Application shrinkers may remove some code; notices conservatively cover the complete resolved runtime graph before shrinking.

Maintenance (JDK 17 and project environment):

```powershell
. ./scripts/dev.ps1
./gradlew.bat thirdPartyInventory
Copy-Item build/reports/third-party/inventory.json build/reports/third-party/with-profile.json
./gradlew.bat -PprofileExtensions=false thirdPartyInventory
Copy-Item build/reports/third-party/inventory.json build/reports/third-party/without-profile.json
python scripts/fetch-notice-sources.py
# Review all version, POM, source, embedded native and licensing changes before regeneration.
python scripts/prepare-third-party.py --inventory build/reports/third-party/with-profile.json --inventory build/reports/third-party/without-profile.json
./gradlew.bat :app:generateDebugThirdPartyNotices :app:generateReleaseThirdPartyNotices :server:generateServerThirdPartyNotices
```

The fetch command accepts only content matching `source-manifest.json`, including npm package integrity. An upstream change is not automatically approved. Source texts were taken from official artifact archives or upstream repositories. Apache's [license text](https://www.apache.org/licenses/LICENSE-2.0.txt) and Kotlin's [versioned notice inventory](https://github.com/JetBrains/kotlin/blob/v2.3.20/license/README.md) informed the additional attributions. Trademark/brand usage review remains separate from code-license collection.

The profile-disabled build resolves five additional coordinates (Kotlin stdlib 2.2.21, coroutines Android/core 1.8.1 and serialization core/JSON 1.9.0). Their actual POM licenses and artifacts were checked; Kotlin's [2.2.21 origins](https://github.com/JetBrains/kotlin/blob/v2.2.21/license/README.md) and four versioned license files were separately fetched and hashed. The catalog now retains 119 unique runtime coordinates across both variants. Existing entries and asset documents are unchanged. Repeated `--inventory` inputs preserve both graphs and reject conflicting hashes; generating from a single graph can intentionally remove entries required by another variant, so use both for repository maintenance. Packaging always selects only the current resolved graph. Evidence: `evidence/profile-device-2026-11-03`.

The Android platform correction replaces `okhttp-jvm:5.5.1` in shipped app graphs with `okhttp-android:5.5.1`, and resolves annotation-jvm 1.10.0 / startup-runtime 1.2.0. Their actual POMs declare Apache-2.0; artifact hashes and consumer rules were inspected. Both enabled/disabled inventories were merged, retaining 119 coordinates and all shared entries/assets unchanged. The SDK/AGP migration then produced an identical runtime graph. Actual debug APK notices contain 95 entries and release 91 (each 10 full texts), verified with the corresponding graph. Use `--apk-variant release` for a release APK; default remains debug. Evidence: `evidence/release-build-2026-11-03`.

Build guard tests deliberately change the catalog/one notice and restore exact original bytes in `finally`; run them serially, never alongside another build:

```powershell
python scripts/test-notice-gates.py --output evidence/local/notice-gates
python scripts/test-brand-resource-gates.py --output evidence/local/brand-resource-gates
python scripts/verify-packaged-notices.py --apk app/build/outputs/apk/debug/app-debug.apk --server server/build/distributions/server-0.1.0-dev.zip --output evidence/local/packaged-notices.json
```

These checks prove catalog/runtime correspondence and preservation of collected texts, not an independent legal review of every upstream source file. The privacy page describes current implementation; public operator, deployment region, retention and service-provider details remain required before public launch. No public launch or store submission is performed by these scripts.

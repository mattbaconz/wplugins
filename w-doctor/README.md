# WDoctor

Static Paper upgrade readiness scanner, Paper 26.4 config-merge auditor, and Ed25519-signed Knowledge Base toolchain (Apache-2.0). The bundled knowledge-base data has its own terms: [KB-TERMS.md](KB-TERMS.md).

## Scan from Paper 26.3 to 26.4

Download `WDoctor-CLI-0.2.1.jar` from [the release assets](https://github.com/mattbaconz/wplugins/releases/tag/wdoctor-v0.2.1). Put it next to the Paper jar in a copy of a 26.3 server that has started at least once. Run this in that folder.

```bash
java -jar WDoctor-CLI-0.2.1.jar scan plugins --target=26.4 --md=report.md
```

Open `report.md`. Look for **Paper 26.4 build 53** and **baseline 26.3** at the top. If the report says “No newer Paper target checked”, the upgrade comparison was skipped. Check that the copy includes the server’s `versions/` and `libraries/` directories.

Use the warnings to choose what to test. A plugin can start even if a command inside it calls a missing method.

## Check a specific build

Start the target Paper build once in a separate server directory, then stop it. From the 26.3 copy, replace the example path with the target directory.

```bash
java -jar WDoctor-CLI-0.2.1.jar scan plugins --baseline . --against ../target-server --md=comparison.md
```

Keep `--baseline .` when running from the source server folder. Without it, the report can show a target and still omit the comparison with your current version. For a separate folder of plugin jars, replace `plugins` with that folder’s path and `.` with the path to your started source server. Check both versions at the top of `comparison.md`.

## Modules
- **`w-doctor-engine`** (Java 17): ASM static jar scanner (never class-loads), dependency cascade (`DEPEND_BROKEN` / `DEPEND_MISSING` / `provides:`), KB-backed zero-bytecode target signature index (`PlatformIndex` full & removal-only delta modes), Ed25519 KB signing & monotonic serial verification (`KbSigner`, `KbFetcher`), host JVM Java 25 check + Paper 26.4 config-merge auditor (`ConfigAuditor`), neutral capability reporting + known-malicious SHA-256 alarm, and redacted support bundle builder (`SupportBundle` + PlugTrace `RedactionService`).
- **`w-doctor-cli`** (Java 17): `WDoctor-CLI-<version>.jar` — `wdoctor scan`, `wdoctor audit`, `wdoctor kb keygen|build|sign|verify|info`.
- **`w-doctor-paper`** (Java 21, `api-version: '1.21'`, `folia-supported: true`): `WDoctor-<version>.jar` for Paper & Purpur `1.21.4`–`26.x` (`/wdoctor scan|report|audit|support|kb`).

## Build
```bash
export JAVA_HOME=/path/to/jdk-21
./gradlew build
```

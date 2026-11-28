# WDoctor

Static Paper upgrade readiness scanner, Paper 26.4 config-merge auditor, and Ed25519-signed Knowledge Base toolchain (Apache-2.0). The bundled knowledge-base data has its own terms: [KB-TERMS.md](KB-TERMS.md).

## Modules
- **`w-doctor-engine`** (Java 17): ASM static jar scanner (never class-loads), dependency cascade (`DEPEND_BROKEN` / `DEPEND_MISSING` / `provides:`), KB-backed zero-bytecode target signature index (`PlatformIndex` full & removal-only delta modes), Ed25519 KB signing & monotonic serial verification (`KbSigner`, `KbFetcher`), host JVM Java 25 check + Paper 26.4 config-merge auditor (`ConfigAuditor`), neutral capability reporting + known-malicious SHA-256 alarm, and redacted support bundle builder (`SupportBundle` + PlugTrace `RedactionService`).
- **`w-doctor-cli`** (Java 17): `WDoctor-CLI-<version>.jar` — `wdoctor scan`, `wdoctor audit`, `wdoctor kb keygen|build|sign|verify|info`.
- **`w-doctor-paper`** (Java 21, `api-version: '1.21'`, `folia-supported: true`): `WDoctor-<version>.jar` for Paper & Purpur `1.21.4`–`26.x` (`/wdoctor scan|report|audit|support|kb`).

## Build
```bash
export JAVA_HOME=/path/to/jdk-21
./gradlew build
```

# WPlugins (Starter)

Modular, Folia-native, Paper API-only Minecraft server core targeting **Paper & Folia `1.21.11`–`26.x`** on **Java 21 bytecode**.

The modular lineup (`WPlugins`):
- **Kernel** (`w-kernel`): shared typed config + JSON Schema 2020-12 (`@Doc`, `@Range`, `@Privileged`), SQLite WAL storage + checksummed migrations, Adventure client-locale i18n, append-only event journal, PlaceholderAPI + MiniPlaceholders bridges, `/wplugins` (`/wp`), and the **WStudio Bridge** (`/wplugins studio export|preview|apply|rollback|serve|stop`).
- **WEconomy** (`w-economy`): double-entry ledger, Vault 1 + native VaultUnlocked (`vault2`), EssentialsX importer, JSON export/import, placeholders.
- **WClaims** (`w-claims`): golden-shovel land claims, subclaims, server claims, trust groups, WorldGuard check, inactive-claim cleanup + journal restore, GriefPrevention importer, BlueMap/squaremap/Dynmap markers, vanilla Dialog menu (Bedrock Forms via Geyser/Floodgate).
- **WRules** (`w-rules`): typed gameplay rules (`pvp`, `keep-inventory`, `death-penalty`, Folia-safe **combat tag**, **Lifesteal** hearts + `/withdraw` + `/revive`, PvP/dimension **bans**, per-chunk **farm caps**, MiniMessage join/quit messages, **spawn protection**, and 1-command `/rules preset cozy|economy-smp|lifesteal`).
- **WEssentials** (`w-essentials`): Folia-native (`teleportAsync` + `getChunkAtAsync`) `/home`, `/sethome`, `/delhome`, `/homes` (Dialog UI + Bedrock Forms), `/warp`, `/setwarp`, `/delwarp`, `/warps` (Dialog UI), `/spawn`, `/setspawn`, `/tpa`, `/tpahere`, `/tpaccept`, `/tpdeny`, `/tptoggle`, `/rtp`, `/back`, optional MiniMessage chat format, and 1-command `/wessentials import essentialsx [--dry-run]`.
- **WPlugins Bundle** (`w-plugins`): all-in-one zero-friction drop-in jar (`WPlugins-<version>.jar`, `provides: [w-kernel]`) with per-module toggles in `plugins/WPlugins/config.yml`.

Sibling projects in `W Plugins/`:
- **`../w-doctor/`** — **WDoctor 0.1** (Apache-2.0): static Paper upgrade scanner, Paper 26.4 config-merge auditor, Ed25519-signed KB, and redacted `/wdoctor support` bundle.
- **`../studio/`** — **WStudio** (React + TypeScript + Vite): local-first visual workbench (Paper Dialog + Bedrock Form builder, Economy Ledger & Anti-Dupe inspector, Rules Archetype Switcher, JSON Schema Config Editor, and WDoctor Report Inspector).

## Build

Needs JDK 21 (builds Java 21 bytecode that runs natively on Java 21 for `1.21.11` and Java 25 for `26.x`).

```bash
export JAVA_HOME=/path/to/jdk-21
./gradlew build
```

Artifacts:
- **Recommended 1-jar drop-in:** `w-plugins/build/libs/WPlugins-<version>.jar`
- **Individual modular jars:** `w-kernel/`, `w-economy/`, `w-claims/`, `w-rules/`, `w-essentials/` under `build/libs/`

## Licences

| Part | Licence |
|---|---|
| `w-api` | Apache-2.0 (`LICENSE-APACHE`) |
| `w-kernel`, modules, and `w-plugins` bundle | GPL-3.0-only (`LICENSE-GPL`), with the section 7 permission in `LICENSE-EXCEPTION.md` |

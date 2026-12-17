# WPlugins (Starter)

Modular, Folia-native, Paper API-only Minecraft server core targeting **Paper & Folia `1.21.11`–`26.x`** on **Java 21 bytecode**.

The modular lineup (`WPlugins`):
- **Kernel** (`w-kernel`): shared typed config + JSON Schema 2020-12 (`@Doc`, `@Range`, `@Privileged`), SQLite WAL storage + checksummed migrations, Adventure client-locale i18n, append-only event journal, PlaceholderAPI + MiniPlaceholders bridges, `/wplugins` (`/wp`), and the **WStudio Bridge** (`/wplugins studio export|preview|apply|rollback|serve|stop`).
- **WEconomy** (`w-economy`): double-entry ledger, Vault 1 + native VaultUnlocked (`vault2`), EssentialsX importer, JSON export/import, placeholders.
- **WClaims** (`w-claims`): golden-shovel land claims, subclaims, server claims, trust groups, WorldGuard check, inactive-claim cleanup + journal restore, GriefPrevention importer, BlueMap/squaremap/Dynmap markers, vanilla Dialog menu (Bedrock Forms via Geyser/Floodgate).
- **WRules** (`w-rules`): typed gameplay rules (`pvp`, `keep-inventory`, `death-penalty`, Folia-safe **combat tag**, **Lifesteal** hearts + `/withdraw` + `/revive`, PvP/dimension **bans**, per-chunk **farm caps**, MiniMessage join/quit messages, **spawn protection**, and 1-command `/rules preset cozy|economy-smp|lifesteal`).
- **WEssentials** (`w-essentials`): Folia-native (`teleportAsync` + `getChunkAtAsync`) `/home`, `/sethome`, `/delhome`, `/homes` (Dialog UI + Bedrock Forms), `/warp`, `/setwarp`, `/delwarp`, `/warps` (Dialog UI), `/spawn`, `/setspawn`, `/tpa`, `/tpahere`, `/tpaccept`, `/tpdeny`, `/tptoggle`, `/rtp`, `/back`, optional MiniMessage chat format, and 1-command `/wessentials import essentialsx [--dry-run]`.
- **WRewards** (`w-rewards`): crates with virtual and physical keys, an in-game editor, and a preview whose chances come from the same weights the roll uses. See [Crates](#crates).
- **WPlugins Bundle** (`w-plugins`): all-in-one zero-friction drop-in jar (`WPlugins-<version>.jar`, `provides: [w-kernel]`) with per-module toggles in `plugins/WPlugins/config.yml`.

Sibling projects in `W Plugins/`:
- **`../w-doctor/`** — **WDoctor 0.1** (Apache-2.0): static Paper upgrade scanner, Paper 26.4 config-merge auditor, Ed25519-signed KB, and redacted `/wdoctor support` bundle.
- **`../studio/`** — **WStudio** (React + TypeScript + Vite): local-first visual workbench (Paper Dialog + Bedrock Form builder, Economy Ledger & Anti-Dupe inspector, Rules Archetype Switcher, JSON Schema Config Editor, and WDoctor Report Inspector).

## Crates

`w-rewards` is on in a new install. On a server that already has `plugins/WPlugins/config.yml` from 0.2.1 or older it stays off, so an update never adds commands or rewards nobody asked for. The console says so once at startup; set `rewards: true` under `modules` in that file and restart to turn it on.

**Make one in game** (`w.rewards.admin`): `/crates edit`, click **New crate**, then click an item in your inventory to add a copy of it as a reward. Set its chance in percent, its rarity, and any money, keys or console commands that come with it. **Place it**, then right-click a block. Sneak and break that block to remove it. Two example crates, `vote` and `treasure`, come with the module.

| Command | Who | What |
|---|---|---|
| `/crates`, `/crates preview <crate>` | everyone | The crates, your keys and the real chances |
| `/crates open <crate> [amount\|all]` | everyone | Opens it from anywhere, unless the crate only opens where it is placed |
| `/crates claim` | everyone | Takes rewards that didn't fit in your inventory |
| `/crates keys [player]` | everyone, `w.rewards.keys` for others | Counts keys |
| `/crates key give <player\|*> <crate> [amount] [physical]` | `w.rewards.keys` | Virtual keys work for offline players; `physical` gives items |
| `/crates key take <player> <crate> [amount]` | `w.rewards.keys` | Takes virtual keys |
| `/crates edit\|create\|delete\|place` | `w.rewards.admin` | The editor |

At a placed crate, left-click shows the rewards, right-click opens one, and sneak + right-click opens as many as you have keys for (up to `mass-open` in `rewards/config.yml`).

For vote rewards, have your vote plugin run `crates key give {player} vote` with its own name for the player.

- **3D crates and keys:** the two example crates and their keys have 3D models, and players are offered the resource pack when they join, but only while a crate uses a model. Give any crate one with **3D model** in the editor or `model:` in `crates.yml` (`wplugins:vote_crate` or `wplugins:treasure_crate`). Without the pack, players see the plain block and a vanilla key. If your server already sends its own pack, set `pack.send: false` in `rewards/config.yml` and merge in `plugins/WPlugins/rewards/WPlugins-pack.zip`.
- **Keys** are marked with item data that can't be typed or renamed onto an item. A crate can also need no key, with a cooldown instead.
- **Chances:** the preview and the roll use one calculation, including win limits and the optional guaranteed win after a set number of opens.
- **Rewards are saved before they are handed over.** If the server stops, or the player leaves or dies while a crate is opening, they get the reward when they are back. What doesn't fit waits for `/crates claim` and is never dropped on the ground.
- **Commands in rewards** that may already have run when the server crashed are written to the console instead of being run twice.
- **By hand:** crates live in `rewards/crates.yml`, where the comments explain every setting. The editor keeps changes you made to the file, but rewrites it, so comments of your own are lost.
- Placeholders: `%w_rewards_keys_<crate>%` (virtual keys), `%w_rewards_opens_<crate>%`, `%w_rewards_guaranteed_in_<crate>%`.
- `w.rewards.admin` lets a player add console commands to a reward, so give it only to people you would make op.

## Build

Needs JDK 21 (builds Java 21 bytecode that runs natively on Java 21 for `1.21.11` and Java 25 for `26.x`).

```bash
export JAVA_HOME=/path/to/jdk-21
./gradlew build
```

Artifacts:
- **Recommended 1-jar drop-in:** `w-plugins/build/libs/WPlugins-<version>.jar`
- **Individual modular jars:** `w-kernel/`, `w-economy/`, `w-claims/`, `w-rules/`, `w-essentials/`, `w-rewards/` under `build/libs/`

## Licences

| Part | Licence |
|---|---|
| `w-api` | Apache-2.0 (`LICENSE-APACHE`) |
| `w-kernel`, modules, and `w-plugins` bundle | GPL-3.0-only (`LICENSE-GPL`), with the section 7 permission in `LICENSE-EXCEPTION.md` |

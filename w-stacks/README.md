# WStacks — Living Minecraft Server Stacks

Reproducible, hash-locked server stack packager for Paper & Folia (Apache-2.0, see [LICENSE](LICENSE) and [NOTICE](NOTICE)). Named `WStacks` (instead of "Blueprints") to avoid colliding with Pterodactyl's `Blueprint` framework.

## Commands
- `python wstacks.py lock <dir> --jars <jars-dir> [--offline]` — pins Paper/Folia + Modrinth/local/owner jars into `stack.lock` (SHA-256 / SHA-512).
- `python wstacks.py build <dir> <out> --jars <jars-dir> [--accept-eula]` — builds the server folder offline. Missing or changed jars, changed overlays, overlays that collide with locked files, and non-blank declared secret fields cause the build to fail before publishing the output directory. Use `--accept-eula` after accepting the Minecraft EULA.
- `python wstacks.py export-docker <dir> <out>` — generates an `itzg/minecraft-server` Compose scaffold for Java 21 or 25. It resolves its server at startup. Use `build` for the hash-verified folder.
- `python wstacks.py export-egg <dir> <out.json>` — generates a `PTDL_v2` Egg scaffold. Populate the server directory from `build` before starting it.
- `python wstacks.py doctor <built-server>/plugins --wdoctor-cli <jar> --against <booted-target> [--baseline <booted-source>] [--fail-on broken]` — checks installed jars against the target. Supply booted Paper or Folia folders to include their runtime libraries in the scan.
- `python wstacks.py fingerprint <dir>` — prints a deterministic SHA-256 tree hash.

## Included Templates
- `templates/economy-smp/` — EconomySMP (Paper 26.3, WPlugins + WDoctor)
- `templates/lifesteal-smp/` — Lifesteal SMP (Paper 26.3, Lifesteal + Combat Tag + Mace/Crystal bans)
- `templates/cozy-smp/` — Cozy SMP (Folia 26.2, opt-in PvP, keep-items, 24-block spawn guard)

Each template currently locks WPlugins and WDoctor. Bedrock connections require a separate Geyser setup.

# WPlugins and WDoctor

**Setting up an SMP?** [Get WPlugins 0.3.2](https://github.com/mattbaconz/wplugins/releases/tag/wplugins-v0.3.2) for claims, homes, economy and 3D crates in one jar.

**Updating Paper?** [Get WDoctor 0.2.1](https://github.com/mattbaconz/wplugins/releases/tag/wdoctor-v0.2.1) to check your plugins before you switch versions. The CLI runs without installing a plugin.

Both are free and in beta. Back up first and try them on a copy.

## Set up WPlugins

1. Download `WPlugins-0.3.2.jar` from [the release assets](https://github.com/mattbaconz/wplugins/releases/tag/wplugins-v0.3.2). For Paper, use 1.21.11 with Java 21 or 26.1–26.3 with Java 25.
2. Put the jar in `plugins/` and start the server. Run `/wplugins setup` in game to choose Cozy, Economy or Lifesteal.
3. Run `/crates edit` to set rewards. Players can preview the odds before spending a key. Turn modules on or off in `plugins/WPlugins/config.yml`.

![A player opening a treasure crate in WPlugins 0.3.2](media/wplugins/crates.gif)

## Check a Paper 26.3 server before trying 26.4

Download `WDoctor-CLI-0.2.1.jar` from [the release assets](https://github.com/mattbaconz/wplugins/releases/tag/wdoctor-v0.2.1). Put it next to the Paper jar in a copy of a 26.3 server that has started at least once. Run this in that folder.

```bash
java -jar WDoctor-CLI-0.2.1.jar scan plugins --target=26.4 --md=report.md
```

Open `report.md`. Look for **Paper 26.4 build 53** and **baseline 26.3** at the top. If the report says “No newer Paper target checked”, the upgrade comparison was skipped. Check that the copy includes the server’s `versions/` and `libraries/` directories.

Use the warnings to choose what to test. A plugin can start even if a command inside it calls a missing method.

[Check a specific Paper build or use a separate plugins folder](w-doctor/README.md#check-a-specific-build)

## All tools

| Part | What it does | Folder | Licence |
|---|---|---|---|
| WDoctor | Scans your plugin jars against a Paper server you plan to move to, and tells you which plugin and which dependency are behind a problem. Ships as a command-line jar and a server plugin. | [`w-doctor/`](w-doctor/) | Apache-2.0. The bundled knowledge-base data has its own [terms](w-doctor/KB-TERMS.md) |
| WPlugins | Economy, land claims with flags, server rules, homes and teleports, chat, kits, crates and staff tools in one plugin jar, set up from one dialog. | [`starter/`](starter/) | GPL-3.0-only with a [section 7 permission](starter/LICENSE-EXCEPTION.md). `w-api` is Apache-2.0 |
| WStacks | Locks a server's inputs by hash and builds the same server folder from them every time. Includes Economy, Lifesteal and Cozy SMP templates. | [`w-stacks/`](w-stacks/) | Apache-2.0 |
| WStudio | A local web workbench for reading WDoctor reports and previewing or reverting WPlugins config changes. | Release download only | Free to use, source not published |

[All releases and checksums](https://github.com/mattbaconz/wplugins/releases)

## Build from source

Needs JDK 21 and Python 3 with PyYAML.

```bash
export JAVA_HOME=/path/to/jdk-21
(cd starter && ./gradlew build)
(cd w-doctor && ./gradlew build)
(cd w-stacks && python test_wstacks.py)
```

The jars land in `starter/w-plugins/build/libs/`, `w-doctor/w-doctor-cli/build/libs/` and `w-doctor/w-doctor-paper/build/libs/`.

## Status

W is in beta. Expect rough edges, and back up before you try anything. Bug reports are welcome in Issues.

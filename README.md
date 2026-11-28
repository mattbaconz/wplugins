# W

W is a set of tools for running a Minecraft SMP on Paper and Folia. This is the first preview, `0.1.0`.

| Part | What it does | Folder | Licence |
|---|---|---|---|
| WDoctor | Scans your plugin jars against a Paper server you plan to move to, and tells you which plugin and which dependency are behind a problem. Ships as a command-line jar and a server plugin. | [`w-doctor/`](w-doctor/) | Apache-2.0; the bundled knowledge-base data has its own [terms](w-doctor/KB-TERMS.md) |
| WPlugins | Economy, land claims, server rules and basic teleport commands in one plugin jar. | [`starter/`](starter/) | GPL-3.0-only with a [section 7 permission](starter/LICENSE-EXCEPTION.md); `w-api` is Apache-2.0 |
| WStacks | Locks a server's inputs by hash and builds the same server folder from them every time. Includes Economy, Lifesteal and Cozy SMP templates. | [`w-stacks/`](w-stacks/) | Apache-2.0 |
| WStudio | A local web workbench for reading WDoctor reports and previewing or reverting WPlugins config changes. | Release download only | Free to use, source not published |

Downloads, checksums and the tested server builds are on the [Releases](../../releases) page.

## Try it on a copy

Always test on a copy of your server, never on the live one.

1. Copy your server folder.
2. Boot the Paper version you want to move to once, in its own folder, so it downloads its libraries.
3. Scan the copy's plugins against it:

   ```bash
   java -jar WDoctor-CLI-0.1.0.jar scan copy/plugins --against target-server --md report.md
   ```

4. Read `report.md`. Each finding names the plugin, the reason and, where one is involved, the dependency.

WPlugins goes in `plugins/` like any other plugin; turn its modules on or off in `plugins/WPlugins/config.yml`.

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

This is a preview. Expect rough edges, and back up before you try anything. Bug reports are welcome in Issues.

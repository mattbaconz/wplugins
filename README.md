# W

W is a set of tools for running a Minecraft SMP on Paper and Folia. WPlugins is at `0.2.0` and the WDoctor command-line jar at `0.1.2`.

| Part | What it does | Folder | Licence |
|---|---|---|---|
| WDoctor | Scans your plugin jars against a Paper server you plan to move to, and tells you which plugin and which dependency are behind a problem. Ships as a command-line jar and a server plugin. | [`w-doctor/`](w-doctor/) | Apache-2.0; the bundled knowledge-base data has its own [terms](w-doctor/KB-TERMS.md) |
| WPlugins | Economy, land claims with flags, server rules, homes and teleports, chat, kits and staff tools in one plugin jar, set up from one dialog. | [`starter/`](starter/) | GPL-3.0-only with a [section 7 permission](starter/LICENSE-EXCEPTION.md); `w-api` is Apache-2.0 |
| WStacks | Locks a server's inputs by hash and builds the same server folder from them every time. Includes Economy, Lifesteal and Cozy SMP templates. | [`w-stacks/`](w-stacks/) | Apache-2.0 |
| WStudio | A local web workbench for reading WDoctor reports and previewing or reverting WPlugins config changes. | Release download only | Free to use, source not published |

Downloads, checksums and the tested server builds are on the [Releases](../../releases) page.

## Try it on a copy

Always test on a copy of your server, never on the live one.

1. Copy your server folder. It needs to have been started once, which any server you run has.
2. Scan the copy's plugins:

   ```bash
   java -jar WDoctor-CLI-0.1.2.jar scan copy/plugins --md report.md
   ```

3. Read `report.md`. It checks against the next Paper version, using the signed index built into the jar, and each finding names the plugin, the reason and, where one is involved, the dependency.

The built-in index covers Paper 26.1.2 to 26.3. If your server runs another version, the scan says so. For the closest check, boot the Paper version you want to move to once in its own folder and add `--against target-server`. The scan then uses that version's real classes instead of the index.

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

W is in beta. Expect rough edges, and back up before you try anything. Bug reports are welcome in Issues.

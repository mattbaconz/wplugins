#!/usr/bin/env python3
"""WStacks — Living Minecraft Server Stack packager (Apache-2.0).

Turns a declarative stack.yml + verified stack.lock into reproducible server artifacts:
  wstacks lock <dir> --jars <dir>             Pin Paper/Folia + Modrinth/local/owner jars by SHA-256/SHA-512
  wstacks build <dir> <out> --jars <dir>      Materialize deterministic server folder offline (refuses hash/secret drift)
  wstacks export-docker <dir> <out>           Generate reproducible itzg/minecraft-server docker-compose.yml + overlay
  wstacks export-egg <dir> <out.json>         Generate Pterodactyl / Pelican compatible Egg JSON for hosts & panels
  wstacks doctor <plugins-dir> --against <server> Run WDoctor's target-specific compatibility checks
  wstacks fingerprint <dir>                   Compute deterministic SHA-256 tree hash
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.request
from pathlib import Path
from typing import Any, NoReturn

try:
    import yaml
except ImportError:
    sys.exit("error: PyYAML is required (pip install pyyaml)")

UA = {"User-Agent": "WStacks/0.1.0 (+https://pluglabs.dev)"}
SERVER_LOADERS = {"paper", "bukkit", "spigot", "purpur", "folia"}


def die(msg: str) -> NoReturn:
    sys.exit(f"refused: {msg}")


def digest(path: Path, algo: str) -> str:
    h = hashlib.new(algo)
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def walk_files(root: Path):
    if not root.exists():
        return
    for dp, dns, fns in os.walk(root):
        dns.sort()
        for fn in sorted(fns):
            p = Path(dp) / fn
            yield p.relative_to(root).as_posix(), p


def tree_hash(root: Path) -> tuple[str, int]:
    lines = sorted(f"{rel}\t{digest(p, 'sha256')}\n" for rel, p in walk_files(root))
    return hashlib.sha256("".join(lines).encode("utf-8")).hexdigest(), len(lines)


def load_stack(stack_dir: Path) -> dict[str, Any]:
    path = stack_dir / "stack.yml"
    if not path.is_file():
        die(f"missing {path}")
    data = yaml.safe_load(path.read_text(encoding="utf-8"))
    if not isinstance(data, dict):
        die(f"{path} must be a YAML mapping")
    return data


def http_json(url: str) -> Any:
    req = urllib.request.Request(url, headers=UA)
    with urllib.request.urlopen(req, timeout=60) as resp:
        return json.load(resp)


def check_secrets_blank(stack: dict[str, Any], overlay_dir: Path) -> None:
    for s in stack.get("secrets", []):
        target = overlay_dir / s["file"]
        if not target.is_file():
            continue
        text = target.read_text(encoding="utf-8")
        vals = [
            m.group(1)
            for m in re.finditer(rf"^\s*{re.escape(s['key'])}\s*:\s*(.*?)\s*$", text, re.M)
        ]
        if any(v not in ("''", '""', "") for v in vals):
            die(f"secret {s['file']}:{s['key']} is not blank in overlay (refusing to package secret)")


def cmd_lock(args: argparse.Namespace) -> None:
    stack_dir = Path(args.dir)
    jars_dir = Path(args.jars) if args.jars else None
    stack = load_stack(stack_dir)
    pf = stack["platform"]
    server_type = pf.get("server", "paper").lower()
    if server_type not in ("paper", "folia"):
        die(f"unsupported server '{server_type}' (expected paper or folia)")

    if args.offline:
        if not jars_dir:
            die("--offline requires --jars containing the server jar")
        jar_name = pf.get("jar") or f"{server_type}-{pf['minecraft']}-{pf['build']}.jar"
        hit = [p for _, p in walk_files(jars_dir) if p.name == jar_name]
        if len(hit) != 1:
            die(f"offline lock expects 1 server jar named '{jar_name}' in {jars_dir}, found {len(hit)}")
        platform_entry = {
            "server": server_type,
            "minecraft": str(pf["minecraft"]),
            "build": str(pf["build"]),
            "file": hit[0].name,
            "sha256": digest(hit[0], "sha256"),
            "size": hit[0].stat().st_size,
            "verified": "local-offline",
        }
    else:
        b = http_json(f"https://fill.papermc.io/v3/projects/{server_type}/versions/{pf['minecraft']}/builds/{pf['build']}")
        dl = b["downloads"]["server:default"]
        platform_entry = {
            "server": server_type,
            "minecraft": str(pf["minecraft"]),
            "build": str(pf["build"]),
            "file": dl["name"],
            "url": dl["url"],
            "sha256": dl["checksums"]["sha256"],
            "size": dl["size"],
            "channel": b.get("channel", "STABLE"),
            "verified": "papermc-api",
        }

    overlay_dir = stack_dir / stack.get("overlay", "overlay")
    ov_hash, ov_count = tree_hash(overlay_dir) if overlay_dir.is_dir() else (hashlib.sha256(b"").hexdigest(), 0)
    local_by_sha512 = {digest(p, "sha512"): p for _, p in walk_files(jars_dir)} if jars_dir else {}
    local_by_name = {p.name: p for _, p in walk_files(jars_dir)} if jars_dir else {}

    plugins = []
    for entry in stack.get("plugins", []):
        if "local" in entry:
            p = (stack_dir / entry["local"]).resolve()
            if not p.is_file():
                die(f"local plugin missing: {entry['local']}")
            plugins.append({
                "as": entry.get("as", p.name),
                "source": "local",
                "path": entry["local"],
                "sha512": digest(p, "sha512"),
                "sha256": digest(p, "sha256"),
                "size": p.stat().st_size,
                "verified": "local-file",
            })
        elif "vendor" in entry:
            p = stack_dir / "vendor" / entry["vendor"]
            if not p.is_file():
                die(f"vendored jar missing: {p}")
            plugins.append({
                "as": entry.get("as", entry["vendor"]),
                "source": "vendor",
                "licence": entry.get("licence", "unknown"),
                "sha512": digest(p, "sha512"),
                "sha256": digest(p, "sha256"),
                "size": p.stat().st_size,
                "verified": "vendor",
            })
        elif "owner" in entry:
            p = local_by_name.get(entry["owner"])
            if p is None:
                die(f"owner jar '{entry['owner']}' not found in {jars_dir}")
            plugins.append({
                "as": entry.get("as", entry["owner"]),
                "source": "owner",
                "sha512": digest(p, "sha512"),
                "sha256": digest(p, "sha256"),
                "size": p.stat().st_size,
                "verified": "owner-copy",
            })
        elif "modrinth" in entry:
            if args.offline:
                fname = entry.get("as")
                p = local_by_name.get(fname) if fname else None
                if p is None:
                    die(f"offline lock needs '{fname}' in --jars for modrinth plugin {entry['modrinth']}")
                plugins.append({
                    "as": fname,
                    "source": "modrinth",
                    "slug": entry["modrinth"],
                    "version": str(entry["version"]),
                    "sha512": digest(p, "sha512"),
                    "sha256": digest(p, "sha256"),
                    "size": p.stat().st_size,
                    "verified": "local-offline",
                })
            else:
                if "id" in entry:
                    v = http_json(f"https://api.modrinth.com/v2/version/{entry['id']}")
                    vs = [v] if v["version_number"] == str(entry["version"]) else []
                else:
                    all_v = http_json(f"https://api.modrinth.com/v2/project/{entry['modrinth']}/version")
                    vs = [
                        v for v in all_v
                        if v["version_number"] == str(entry["version"]) and SERVER_LOADERS & set(v.get("loaders", []))
                    ]
                if len(vs) != 1:
                    die(f"{entry['modrinth']} {entry['version']}: {len(vs)} matching versions; pin with id:")
                v = vs[0]
                f = next((x for x in v["files"] if x.get("primary")), v["files"][0])
                plugins.append({
                    "as": entry.get("as", f["filename"]),
                    "source": "modrinth",
                    "slug": entry["modrinth"],
                    "project": v["project_id"],
                    "version_id": v["id"],
                    "url": f["url"],
                    "sha512": f["hashes"]["sha512"],
                    "size": f["size"],
                    "in_jars": f["hashes"]["sha512"] in local_by_sha512,
                    "verified": "modrinth-api",
                })
        else:
            die(f"unknown plugin spec: {entry}")

    lock_doc = {
        "format": 1,
        "name": stack["name"],
        "version": str(stack["version"]),
        "stack_sha256": digest(stack_dir / "stack.yml", "sha256"),
        "overlay_sha256": ov_hash,
        "overlay_files": ov_count,
        "platform": platform_entry,
        "plugins": plugins,
    }
    lock_path = stack_dir / "stack.lock"
    lock_path.write_text(
        "# Generated by WStacks lock. Do not edit by hand.\n"
        + yaml.safe_dump(lock_doc, sort_keys=False, width=200),
        encoding="utf-8",
        newline="\n",
    )
    print(f"Locked {stack['name']} {stack['version']}: {len(plugins)} plugins + {platform_entry['file']} -> {lock_path}")


def cmd_build(args: argparse.Namespace) -> None:
    stack_dir = Path(args.dir)
    out_dir = Path(args.out)
    jars_dir = Path(args.jars) if args.jars else None
    stack = load_stack(stack_dir)
    lock_path = stack_dir / "stack.lock"
    if not lock_path.is_file():
        die(f"missing {lock_path}; run `wstacks lock` first")
    lk = yaml.safe_load(lock_path.read_text(encoding="utf-8"))

    if digest(stack_dir / "stack.yml", "sha256") != lk["stack_sha256"]:
        die("stack.yml changed since stack.lock was written; re-run `wstacks lock`")
    overlay_dir = stack_dir / stack.get("overlay", "overlay")
    ov_hash = tree_hash(overlay_dir)[0] if overlay_dir.is_dir() else hashlib.sha256(b"").hexdigest()
    if ov_hash != lk["overlay_sha256"]:
        die("overlay/ changed since stack.lock was written; re-run `wstacks lock`")
    if overlay_dir.is_dir():
        check_secrets_blank(stack, overlay_dir)

    if out_dir.exists() and any(out_dir.iterdir()):
        die(f"{out_dir} is not empty")

    want = [(lk["platform"]["sha256"], "server.jar", lk["platform"].get("url", "local"))]
    destinations = {"server.jar", "eula.txt"}
    for entry in lk["plugins"]:
        name = entry["as"]
        if not re.fullmatch(r'[^/\\:<>\"|?*\x00-\x1f]+\.jar', name, re.IGNORECASE):
            die(f"invalid plugin jar filename in stack.lock: {name!r}")
        dst = f"plugins/{name}"
        if dst.casefold() in destinations:
            die(f"duplicate plugin destination in stack.lock: {dst}")
        destinations.add(dst.casefold())
        want.append((entry["sha512"], dst, entry.get("url", entry["source"])))

    overlay_files = list(walk_files(overlay_dir))
    for rel, _ in overlay_files:
        path = rel.casefold()
        if path == "plugins" or any(path == dest or path.startswith(dest + "/") for dest in destinations):
            die(f"overlay overlaps a locked destination: {rel}")

    # Index all trusted local jars by SHA-512 and SHA-256.
    by_hash: dict[str, Path] = {}
    search_roots = [stack_dir / "vendor"]
    if jars_dir and jars_dir.is_dir():
        search_roots.append(jars_dir)
    for root in search_roots:
        for _, p in walk_files(root):
            by_hash[digest(p, "sha512")] = p
            by_hash[digest(p, "sha256")] = p
    for p_entry in lk["plugins"]:
        if p_entry.get("source") == "local":
            lp = (stack_dir / p_entry["path"]).resolve()
            if lp.is_file():
                by_hash[digest(lp, "sha512")] = lp

    missing = [(dst, src) for h, dst, src in want if h not in by_hash]
    if missing:
        die("missing verified jar(s): " + "; ".join(f"{dst} ({src})" for dst, src in missing))

    out_dir.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".wstacks-", dir=out_dir.parent) as tmp:
        stage = Path(tmp) / "server"
        (stage / "plugins").mkdir(parents=True)
        for h, dst, _ in want:
            target = stage / dst
            shutil.copyfile(by_hash[h], target)
            if digest(target, "sha256" if dst == "server.jar" else "sha512") != h:
                die(f"jar changed during build: {dst}")

        overlay_stage = Path(tmp) / "overlay"
        for rel, src in overlay_files:
            target = overlay_stage / rel
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(src, target)
        if tree_hash(overlay_stage)[0] != lk["overlay_sha256"]:
            die("overlay changed during build")
        check_secrets_blank(stack, overlay_stage)
        if overlay_stage.is_dir():
            shutil.copytree(overlay_stage, stage, dirs_exist_ok=True)

        if args.accept_eula:
            (stage / "eula.txt").write_text("eula=true\n", encoding="utf-8", newline="\n")

        fp, count = tree_hash(stage)
        if out_dir.is_dir():
            out_dir.rmdir()  # Refuses a directory populated by another process since preflight.
        stage.rename(out_dir)
    print(f"Built {stack['name']} -> {out_dir} ({count} files, sha256={fp})")


def cmd_export_docker(args: argparse.Namespace) -> None:
    stack_dir = Path(args.dir)
    out_dir = Path(args.out)
    stack = load_stack(stack_dir)
    pf = stack["platform"]
    mc = str(pf["minecraft"])
    server_type = pf.get("server", "paper").upper()
    java_tag = "java25" if mc.startswith("26.") else "java21"

    out_dir.mkdir(parents=True, exist_ok=True)
    compose = f"""# Generated by WStacks for {stack['name']} {stack['version']}
services:
  mc:
    image: itzg/minecraft-server:{java_tag}
    container_name: {re.sub(r'[^a-z0-9_-]', '-', stack['name'].lower())}
    tty: true
    stdin_open: true
    restart: unless-stopped
    ports:
      - "25565:25565"
    environment:
      EULA: "TRUE"
      TYPE: "{server_type}"
      VERSION: "{mc}"
      MEMORY: "{stack.get('memory', '4G')}"
      USE_AIKAR_FLAGS: "true"
    volumes:
      - ./data:/data
      - ./overlay:/plugins-overlay:ro
"""
    (out_dir / "docker-compose.yml").write_text(compose, encoding="utf-8", newline="\n")
    print(f"Exported itzg/minecraft-server compose file -> {out_dir / 'docker-compose.yml'}")


def cmd_export_egg(args: argparse.Namespace) -> None:
    """Exports a Pterodactyl / Pelican compatible Egg JSON for 1-click host deployment."""
    stack_dir = Path(args.dir)
    out_file = Path(args.out)
    stack = load_stack(stack_dir)
    pf = stack["platform"]
    mc = str(pf["minecraft"])
    server_type = pf.get("server", "paper").lower()
    java_img = "ghcr.io/pterodactyl/yolks:java_25" if mc.startswith("26.") else "ghcr.io/pterodactyl/yolks:java_21"
    slug = re.sub(r"[^a-z0-9_-]", "-", stack["name"].lower())

    egg = {
        "_comment": "Generated by WStacks — Pterodactyl / Pelican Living Stack Egg",
        "meta": {"version": "PTDL_v2", "update_url": None},
        "exported_at": "2026-11-25T00:00:00+00:00",
        "name": f"WStack — {stack['name']}",
        "author": "pluglabs@pluglabs.dev",
        "description": stack.get("description", f"Living WPlugins stack ({stack['name']} {stack['version']})"),
        "features": ["eula", "java_version", "pid_limit"],
        "docker_images": {
            "Java 25" if mc.startswith("26.") else "Java 21": java_img
        },
        "startup": "java -Xms128M -XX:MaxRAMPercentage=95.0 -Dterminal.jline=false -Dterminal.ansi=true -jar {{SERVER_JARFILE}}",
        "config": {
            "files": json.dumps({"server.properties": {"parser": "properties", "find": {"server-port": "{{server.build.default.port}}"}}}),
            "startup": json.dumps({"done": ")! For help, type "}),
            "logs": "{}",
            "stop": "stop",
        },
        "scripts": {
            "installation": {
                "script": (
                    "#!/bin/ash\nset -e\ncd /mnt/server\nmkdir -p plugins\n"
                    f"echo 'Installing WStack {slug} ({server_type} {mc} build {pf['build']})...'\n"
                    "echo 'Place verified stack.lock jars or run wstacks build to hydrate plugins/.'\n"
                ),
                "container": "ghcr.io/pterodactyl/installers:alpine",
                "entrypoint": "ash",
            }
        },
        "variables": [
            {
                "name": "Server Jar File",
                "description": "Server jar filename.",
                "env_variable": "SERVER_JARFILE",
                "default_value": "server.jar",
                "user_viewable": True,
                "user_editable": False,
                "rules": "required|regex:/^([\\w\\d._-]+)(\\.jar)$/",
            },
            {
                "name": "WPlugins Rules Preset",
                "description": "Default WRules archetype applied on first boot (cozy, economy-smp, lifesteal).",
                "env_variable": "W_RULES_PRESET",
                "default_value": stack.get("preset", "economy-smp"),
                "user_viewable": True,
                "user_editable": True,
                "rules": "required|string|in:cozy,economy-smp,lifesteal",
            },
        ],
    }
    out_file.parent.mkdir(parents=True, exist_ok=True)
    out_file.write_text(json.dumps(egg, indent=2) + "\n", encoding="utf-8", newline="\n")
    print(f"Exported Pterodactyl/Pelican Egg JSON -> {out_file}")


def cmd_doctor(args: argparse.Namespace) -> None:
    cli_jar = Path(args.wdoctor_cli)
    if not cli_jar.is_file():
        die(f"WDoctor CLI jar not found at {cli_jar}")
    cmd = ["java", "-jar", str(cli_jar), "scan", args.plugins_dir, "--discord"]
    if args.against:
        cmd += ["--against", args.against]
    if args.kb:
        cmd += ["--kb", args.kb]
    if args.kb_pubkey:
        cmd += ["--kb-pubkey", args.kb_pubkey]
    if args.baseline:
        cmd += ["--baseline", args.baseline]
    if args.fail_on:
        cmd += ["--fail-on", args.fail_on]
    res = subprocess.run(cmd)
    raise SystemExit(res.returncode)


def cmd_fingerprint(args: argparse.Namespace) -> None:
    fp, count = tree_hash(Path(args.dir))
    print(f"{fp} {count}")


def main() -> None:
    ap = argparse.ArgumentParser(prog="wstacks", description="WStacks — reproducible Living Minecraft Server Stacks")
    sp = ap.add_subparsers(dest="cmd", required=True)

    p = sp.add_parser("lock")
    p.add_argument("dir")
    p.add_argument("--jars")
    p.add_argument("--offline", action="store_true")
    p.set_defaults(fn=cmd_lock)

    p = sp.add_parser("build")
    p.add_argument("dir")
    p.add_argument("out")
    p.add_argument("--jars")
    p.add_argument("--accept-eula", action="store_true")
    p.set_defaults(fn=cmd_build)

    p = sp.add_parser("export-docker")
    p.add_argument("dir")
    p.add_argument("out")
    p.set_defaults(fn=cmd_export_docker)

    p = sp.add_parser("export-egg")
    p.add_argument("dir")
    p.add_argument("out")
    p.set_defaults(fn=cmd_export_egg)

    p = sp.add_parser("doctor")
    p.add_argument("plugins_dir")
    p.add_argument("--wdoctor-cli", required=True)
    p.add_argument("--against", help="Booted target server directory or jar")
    p.add_argument("--kb")
    p.add_argument("--kb-pubkey")
    p.add_argument("--baseline")
    p.add_argument("--fail-on", choices=["broken", "check"])
    p.set_defaults(fn=cmd_doctor)

    p = sp.add_parser("fingerprint")
    p.add_argument("dir")
    p.set_defaults(fn=cmd_fingerprint)

    args = ap.parse_args()
    args.fn(args)


if __name__ == "__main__":
    main()

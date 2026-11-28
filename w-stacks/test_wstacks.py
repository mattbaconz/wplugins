"""Tests for WStacks deterministic lock, offline build, secret refusal, Docker & Pterodactyl Egg export."""
import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

WSTACKS = Path(__file__).parent / "wstacks.py"
ECON_TPL = Path(__file__).parent / "templates" / "economy-smp"


def run(*args):
    env = {**os.environ, "PYTHONIOENCODING": "utf-8"}
    return subprocess.run([sys.executable, str(WSTACKS), *args], capture_output=True, encoding="utf-8", env=env)


def test_overlay_cannot_replace_locked_jar():
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        jars = root / "jars"
        jars.mkdir()
        (jars / "paper-26.3-231.jar").write_bytes(b"server fixture")
        (jars / "Example.jar").write_bytes(b"locked plugin fixture")
        (root / "stack.yml").write_text(
            'name: Example\nversion: 1\nplatform: {minecraft: "26.3", build: 231}\n'
            'plugins: [{owner: Example.jar}]\n',
            encoding="utf-8",
        )
        overlay = root / "overlay" / "plugins"
        overlay.mkdir(parents=True)
        (overlay / "Example.jar").write_bytes(b"different plugin fixture")

        lock = run("lock", str(root), "--jars", str(jars), "--offline")
        assert lock.returncode == 0, lock.stderr + lock.stdout
        output = root / "build"
        build = run("build", str(root), str(output), "--jars", str(jars))
        assert build.returncode != 0, "build accepted an overlay that replaces the locked plugin"
        assert "overlaps a locked destination" in build.stderr, build.stderr
        assert not output.exists()


def test_lock_build_reproducible_and_exports():
    with tempfile.TemporaryDirectory() as tmp:
        tmp_path = Path(tmp)
        stack_copy = shutil.copytree(ECON_TPL, tmp_path / "w-stacks/templates/economy-smp")
        jars = tmp_path / "jars"
        fixtures = {
            jars / "paper-26.3-231.jar": b"Paper fixture",
            tmp_path / "starter/w-plugins/build/libs/WPlugins-0.1.0.jar": b"WPlugins fixture",
            tmp_path / "w-doctor/w-doctor-paper/build/libs/WDoctor-0.1.0.jar": b"WDoctor fixture",
        }
        for path, data in fixtures.items():
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)

        # 1. Offline lock against local fixture bytes.
        r_lock = run("lock", str(stack_copy), "--jars", str(jars), "--offline")
        assert r_lock.returncode == 0, r_lock.stderr + r_lock.stdout
        assert (stack_copy / "stack.lock").is_file()

        # 2. Build twice into two clean directories -> identical SHA-256 tree fingerprint!
        out1 = tmp_path / "build1"
        out2 = tmp_path / "build2"
        r_b1 = run("build", str(stack_copy), str(out1), "--jars", str(jars), "--accept-eula")
        r_b2 = run("build", str(stack_copy), str(out2), "--jars", str(jars), "--accept-eula")
        assert r_b1.returncode == 0, r_b1.stderr + r_b1.stdout
        assert r_b2.returncode == 0, r_b2.stderr + r_b2.stdout

        fp1 = run("fingerprint", str(out1)).stdout.strip()
        fp2 = run("fingerprint", str(out2)).stdout.strip()
        assert fp1 == fp2 and len(fp1.split()[0]) == 64
        assert (out1 / "server.jar").read_bytes() == b"Paper fixture"
        assert (out1 / "plugins/WPlugins.jar").read_bytes() == b"WPlugins fixture"
        assert (out1 / "plugins/WDoctor.jar").read_bytes() == b"WDoctor fixture"

        # 3. Docker & Pterodactyl/Pelican Egg export
        docker_dir = tmp_path / "docker"
        egg_file = tmp_path / "economy-smp-egg.json"
        assert run("export-docker", str(stack_copy), str(docker_dir)).returncode == 0
        assert "itzg/minecraft-server:java25" in (docker_dir / "docker-compose.yml").read_text(encoding="utf-8")
        assert run("export-egg", str(stack_copy), str(egg_file)).returncode == 0
        egg = json.loads(egg_file.read_text(encoding="utf-8"))
        assert egg["meta"]["version"] == "PTDL_v2"
        assert egg["name"] == "WStack — EconomySMP"

        # 4. Non-blank secret in overlay MUST be refused!
        config = stack_copy / "overlay/plugins/WPlugins/config.yml"
        config.write_text("token: leaked123\n", encoding="utf-8")
        assert run("lock", str(stack_copy), "--jars", str(jars), "--offline").returncode == 0
        r_leak = run("build", str(stack_copy), str(tmp_path / "build3"), "--jars", str(jars))
        assert r_leak.returncode != 0
        assert "not blank" in (r_leak.stderr + r_leak.stdout)
        assert "leaked123" not in (r_leak.stderr + r_leak.stdout), "never print secret values"

        print(f"WSTACKS_TEST_PASS fingerprint={fp1}")


if __name__ == "__main__":
    test_overlay_cannot_replace_locked_jar()
    test_lock_build_reproducible_and_exports()

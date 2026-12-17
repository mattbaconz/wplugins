"""Puts the Blockbench models and textures in this folder into the resource pack source, src/main/pack.

Run after build-models.js has saved the models. Gradle zips src/main/pack into the jar.
Every item definition falls back to the vanilla one, so the pack changes nothing but crate items.
"""
import json
import shutil
from pathlib import Path

from PIL import Image

ART = Path(__file__).parent
PACK = ART.parent / "src/main/pack"
ICON = ART.parents[2] / "media/wplugins/icon.png"
CRATES = ["vote", "treasure"]
TEXTURES = ["vote_crate", "treasure_crate", "vote_key", "treasure_key"]
MODELS = ["vote_crate", "vote_crate_open", "treasure_crate", "treasure_crate_open", "vote_key", "treasure_key"]

# The vanilla definitions (identical in 1.21.11 and 26.1) that the pack's cases fall back to.
VANILLA = {
    "air": {"type": "minecraft:model", "model": "minecraft:item/air"},
    "trial_key": {"type": "minecraft:model", "model": "minecraft:item/trial_key"},
    "ominous_trial_key": {"type": "minecraft:model", "model": "minecraft:item/ominous_trial_key"},
    "tripwire_hook": {"type": "minecraft:model", "model": "minecraft:item/tripwire_hook"},
    "ender_chest": {"type": "minecraft:special", "base": "minecraft:item/ender_chest",
                    "model": {"type": "minecraft:chest", "texture": "minecraft:ender"}},
    "chest": {"type": "minecraft:select", "property": "minecraft:local_time", "pattern": "MM-dd",
              "cases": [{"when": ["12-24", "12-25", "12-26"], "model": {
                  "type": "minecraft:special", "base": "minecraft:item/chest",
                  "model": {"type": "minecraft:chest", "texture": "minecraft:christmas"}}}],
              "fallback": {"type": "minecraft:special", "base": "minecraft:item/chest",
                           "model": {"type": "minecraft:chest", "texture": "minecraft:normal"}}},
}


def model(name):
    return {"type": "minecraft:model", "model": f"wplugins:item/{name}"}


def crate(name):
    """The crate, with its lid up while the plugin sets flag 0."""
    return {"type": "minecraft:condition", "property": "minecraft:custom_model_data", "index": 0,
            "on_true": model(f"{name}_open"), "on_false": model(name)}


def pick(item, by_crate):
    """The vanilla item, unless its custom model data names a W crate."""
    return {"model": {"type": "minecraft:select", "property": "minecraft:custom_model_data", "index": 0,
                      "cases": [{"when": f"wplugins:{c}_crate", "model": by_crate(c)} for c in CRATES],
                      "fallback": VANILLA[item]}}


def write(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8", newline="\n")


if PACK.exists():
    shutil.rmtree(PACK)
write(PACK / "pack.mcmeta", {"pack": {"description": "WPlugins: 3D crates and keys", "min_format": 75, "max_format": 999}})
Image.open(ICON).convert("RGBA").resize((128, 128), Image.Resampling.LANCZOS).save(PACK / "pack.png", optimize=True)
for name in TEXTURES:
    (PACK / "assets/wplugins/textures/item").mkdir(parents=True, exist_ok=True)
    shutil.copy(ART / f"{name}.png", PACK / f"assets/wplugins/textures/item/{name}.png")
for name in MODELS:
    write(PACK / f"assets/wplugins/models/item/{name}.json", json.loads((ART / f"{name}.json").read_text(encoding="utf-8")))
for c in CRATES:
    # For owners who want the models on their own items: item_model=wplugins:vote_crate, and so on.
    write(PACK / f"assets/wplugins/items/{c}_crate.json", {"model": crate(f"{c}_crate")})
    write(PACK / f"assets/wplugins/items/{c}_key.json", {"model": model(f"{c}_key")})
# Placed crates show item_model=minecraft:air, which is empty without the pack.
write(PACK / "assets/minecraft/items/air.json", pick("air", lambda c: crate(f"{c}_crate")))
for item in ["trial_key", "ominous_trial_key", "tripwire_hook"]:
    write(PACK / f"assets/minecraft/items/{item}.json", pick(item, lambda c: model(f"{c}_key")))
for item in ["chest", "ender_chest"]:
    write(PACK / f"assets/minecraft/items/{item}.json", pick(item, lambda c: model(f"{c}_crate")))
print(sorted(str(p.relative_to(PACK)).replace("\\", "/") for p in PACK.rglob("*") if p.is_file()))

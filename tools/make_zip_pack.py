import json
import os
import sys
import zipfile
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent


def list_candidate_folders() -> list[Path]:
    ignored = {"__pycache__", ".git", ".venv", "venv"}
    folders = []
    for p in sorted(BASE_DIR.iterdir()):
        if p.is_dir() and p.name not in ignored:
            has_json = (p / "catalog.json").exists() or any(p.glob("*.json"))
            if has_json:
                folders.append(p)
    return folders


def find_catalog_json(pack_dir: Path) -> Path:
    preferred = pack_dir / "catalog.json"
    if preferred.exists():
        return preferred
    json_files = [p for p in sorted(pack_dir.glob("*.json")) if p.name != "manifest.json"]
    if not json_files:
        raise FileNotFoundError(f"В папке '{pack_dir.name}' не найден JSON-файл каталога")
    return json_files[0]


def find_schemes_dir(pack_dir: Path) -> Path | None:
    for candidate in ("schemes", "images", "img"):
        p = pack_dir / candidate
        if p.exists() and p.is_dir():
            return p
    return None


def make_pack_id(name: str) -> str:
    clean = "".join(c if c.isalnum() or c in ("-", "_") else "_" for c in name).strip("_")
    return clean or "catalog_pack"


def add_single_pack_to_zip(zf: zipfile.ZipFile, pack_dir: Path, prefix: str = "", version: str = "1.0") -> dict:
    catalog_path = find_catalog_json(pack_dir)
    schemes_dir = find_schemes_dir(pack_dir)

    data = json.loads(catalog_path.read_text(encoding="utf-8"))
    model_title = data.get("model") or pack_dir.name
    pack_id = make_pack_id(pack_dir.name)

    p_prefix = f"{prefix.rstrip('/')}/" if prefix else ""

    manifest = {
        "pack_id": pack_id,
        "model": model_title,
        "version": version,
        "catalog_file": "catalog.json"
    }
    zf.writestr(
        f"{p_prefix}manifest.json",
        json.dumps(manifest, ensure_ascii=False, indent=2).encode("utf-8")
    )
    zf.write(catalog_path, arcname=f"{p_prefix}catalog.json")

    if schemes_dir is not None:
        for root_dir, _, files in os.walk(schemes_dir):
            for fname in sorted(files):
                fpath = Path(root_dir) / fname
                rel = fpath.relative_to(schemes_dir).as_posix()
                zf.write(fpath, arcname=f"{p_prefix}schemes/{rel}")

    return {"pack_id": pack_id, "model": model_title, "folder": pack_dir.name}


def build_single_zip(pack_dir: Path, version: str = "1.0") -> Path:
    pack_id = make_pack_id(pack_dir.name)
    out_zip = BASE_DIR / f"{pack_id}_update.zip"
    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        add_single_pack_to_zip(zf, pack_dir, prefix="", version=version)
    return out_zip


def build_bundle_zip(pack_dirs: list[Path], version: str = "1.0") -> Path:
    out_zip = BASE_DIR / "catalogs_bundle_update.zip"
    packs_meta = []
    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for idx, pdir in enumerate(pack_dirs, start=1):
            sub_prefix = f"packs/{make_pack_id(pdir.name)}_{idx}"
            info = add_single_pack_to_zip(zf, pdir, prefix=sub_prefix, version=version)
            info["path"] = sub_prefix
            packs_meta.append(info)

        bundle_manifest = {
            "bundle": True,
            "version": version,
            "packs": packs_meta
        }
        zf.writestr(
            "bundle_manifest.json",
            json.dumps(bundle_manifest, ensure_ascii=False, indent=2).encode("utf-8")
        )
    return out_zip


def select_folders(args: list[str]) -> tuple[list[Path], bool, str]:
    version = "1.0"
    force_all = False
    named_folders = []

    for a in args:
        if a in ("--all", "-a", "all"):
            force_all = True
        elif a.startswith("--ver="):
            version = a.split("=", 1)[1].strip() or "1.0"
        else:
            named_folders.append(a)

    candidates = list_candidate_folders()
    if not candidates:
        raise FileNotFoundError(
            f"Рядом со скриптом ({BASE_DIR}) нет папок с JSON каталога."
        )

    if named_folders:
        selected = []
        for name in named_folders:
            p = BASE_DIR / name
            if not p.exists() or not p.is_dir():
                raise FileNotFoundError(f"Папка '{name}' не найдена рядом со скриптом")
            selected.append(p)
        return selected, len(selected) > 1, version

    if force_all:
        return candidates, len(candidates) > 1, version

    if len(candidates) == 1:
        return candidates, False, version

    print("Найдено несколько папок с каталогами:")
    for idx, folder in enumerate(candidates, start=1):
        print(f"  {idx}. {folder.name}")
    print("Введите номера через запятую (например: 1,2), слово 'all' для всех или один номер:")

    while True:
        raw = input("> ").strip().lower()
        if raw in ("all", "все", "*"):
            return candidates, True, version
        parts = [x.strip() for x in raw.split(",") if x.strip()]
        if parts and all(x.isdigit() and 1 <= int(x) <= len(candidates) for x in parts):
            chosen = []
            for x in parts:
                f = candidates[int(x) - 1]
                if f not in chosen:
                    chosen.append(f)
            return chosen, len(chosen) > 1, version
        print("Некорректный ввод. Пример: 1,2 или all")


if __name__ == "__main__":
    try:
        folders, is_multi, ver = select_folders(sys.argv[1:])
        if is_multi:
            result = build_bundle_zip(folders, version=ver)
        else:
            result = build_single_zip(folders[0], version=ver)
        print(f"Готово! Упаковано каталогов: {len(folders)}")
        print(f"Архив создан рядом со скриптом: {result}")
    except Exception as exc:
        print(f"Ошибка: {exc}")
        sys.exit(1)

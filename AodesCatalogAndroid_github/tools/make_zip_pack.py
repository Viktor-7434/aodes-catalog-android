import json
import os
import sys
import zipfile
from pathlib import Path

def build_pack(json_path: Path, schemes_dir: Path, out_zip: Path, model_title: str | None = None, version: str = "1.0"):
    data = json.loads(json_path.read_text(encoding="utf-8"))
    title = model_title or data.get("model") or json_path.stem
    pack_id = "".join(c if c.isalnum() or c in ("-", "_") else "_" for c in json_path.stem).strip("_")

    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        manifest = {
            "pack_id": pack_id,
            "model": title,
            "version": version,
            "catalog_file": "catalog.json"
        }
        zf.writestr("manifest.json", json.dumps(manifest, ensure_ascii=False, indent=2).encode("utf-8"))
        zf.write(json_path, arcname="catalog.json")

        if schemes_dir.exists():
            for root_dir, _, files in os.walk(schemes_dir):
                for fname in files:
                    fpath = Path(root_dir) / fname
                    rel = fpath.relative_to(schemes_dir).as_posix()
                    zf.write(fpath, arcname=f"schemes/{rel}")

    print(f"Готово! Архив создан: {out_zip.resolve()}")

if __name__ == "__main__":
    if len(sys.argv) < 4:
        print("Использование: python make_zip_pack.py <catalog.json> <папка_со_схемами> <выходной_архив.zip> [Название модели]")
        sys.exit(1)
    build_pack(
        Path(sys.argv[1]),
        Path(sys.argv[2]),
        Path(sys.argv[3]),
        sys.argv[4] if len(sys.argv) > 4 else None
    )

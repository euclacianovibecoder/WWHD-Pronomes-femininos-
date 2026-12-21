from flask import Flask, jsonify, request, abort
from pathlib import Path
from datetime import datetime
import secrets
import sys
import json
import zipfile
import shutil
import uuid

app = Flask(__name__)
app.config["MAX_CONTENT_LENGTH"] = 1024 * 1024 * 1024

HOME = Path.home()
PROJECT = HOME / "WWHD_Feminino"
ANALYSIS = PROJECT / "analise"
STUDIO = HOME / "WWHD_Feminino_Studio"
IMPORTS = STUDIO / "importados"
REPORTS = ANALYSIS / "relatorios_zip"

CONFIG = HOME / ".config" / "wwhd-feminino"
TOKEN_FILE = CONFIG / "token"

CONFIG.mkdir(parents=True, exist_ok=True)
IMPORTS.mkdir(parents=True, exist_ok=True)
REPORTS.mkdir(parents=True, exist_ok=True)

if not TOKEN_FILE.exists():
    TOKEN_FILE.write_text(secrets.token_urlsafe(32))
    TOKEN_FILE.chmod(0o600)

TOKEN = TOKEN_FILE.read_text().strip()


def authenticated():
    supplied = request.headers.get("Authorization", "")
    return secrets.compare_digest(supplied, f"Bearer {TOKEN}")


@app.before_request
def protect_api():
    if request.path == "/api/health":
        return
    if not authenticated():
        abort(401)


@app.get("/api/health")
def health():
    return jsonify({
        "service": "WWHD Feminino Studio",
        "status": "online",
        "python": sys.version.split()[0],
        "project_exists": PROJECT.is_dir()
    })


@app.get("/api/status")
def status():
    return jsonify({
        "connected": True,
        "project": str(PROJECT),
        "analysis_folder_exists": ANALYSIS.is_dir(),
        "scripts_folder_exists": ANALYSIS.is_dir()
    })


@app.get("/api/scripts")
def scripts():
    result = []

    if ANALYSIS.is_dir():
        for path in sorted(ANALYSIS.glob("*.py")):
            result.append({
                "id": path.stem,
                "filename": path.name,
                "execution": "pending_validation"
            })

    return jsonify({"scripts": result})


def classify_file(name):
    n = name.lower()
    ext = Path(n).suffix

    categories = {
        "textos e diálogos": [
            ".msbt", ".bmg", ".txt", ".json", ".po", ".mo",
            ".xml", ".csv", ".yaml", ".yml"
        ],
        "arquivos compactados": [
            ".arc", ".szs", ".sarc", ".u8", ".rarc", ".zip"
        ],
        "modelos e recursos 3D": [
            ".bfres", ".brres", ".bmd", ".bdl", ".bmt",
            ".bcmdl", ".bcsar"
        ],
        "texturas e imagens": [
            ".bflim", ".bntx", ".tpl", ".tex", ".png",
            ".dds", ".tga", ".jpg", ".jpeg"
        ],
        "áudio": [
            ".bfstm", ".brstm", ".bcstm", ".wav",
            ".ogg", ".mp3", ".nus3audio"
        ],
        "executáveis e dados de jogo": [
            ".rpx", ".rpl", ".dol", ".elf", ".gcm",
            ".iso", ".app", ".h3", ".tik", ".tmd"
        ],
        "patches e modificações": [
            ".ips", ".bps", ".ups", ".xdelta",
            ".patch", ".pnach"
        ]
    }

    for category, extensions in categories.items():
        if ext in extensions:
            return category

    if "texture" in n or "textura" in n:
        return "possível mod de texturas"
    if "model" in n or "modelo" in n:
        return "possível mod de modelos"
    if "language" in n or "traducao" in n or "translation" in n:
        return "possível tradução"

    return "não classificado"


def identify_platform(files):
    gc_score = 0
    wiiu_score = 0
    indicators = []

    for name in files:
        n = name.lower()
        parts = n.split("/")

        if any(x in n for x in [
            "sys/main.dol", "sys/boot.bin",
            "files/rel/", "gamecube"
        ]):
            gc_score += 3
            indicators.append("Estrutura ou arquivo típico de GameCube: " + name)

        if n.endswith((".dol", ".gcm")):
            gc_score += 2

        if any(x in n for x in [
            "code/", "content/", "meta/",
            "code/app.xml", "code/cos.xml", "wiiu"
        ]):
            wiiu_score += 3
            indicators.append("Estrutura ou arquivo típico de Wii U: " + name)

        if n.endswith((".rpx", ".rpl", ".wud", ".wux")):
            wiiu_score += 3

    if gc_score > wiiu_score and gc_score > 0:
        platform = "GameCube"
    elif wiiu_score > gc_score and wiiu_score > 0:
        platform = "Wii U"
    elif gc_score == wiiu_score and gc_score > 0:
        platform = "Possivelmente GameCube e Wii U"
    else:
        platform = "Não identificada"

    return platform, indicators


def safe_extract(zf, destination):
    files = []
    total_size = 0
    entries = zf.infolist()

    if len(entries) > 20000:
        raise ValueError("ZIP contém entradas demais.")

    for entry in entries:
        name = entry.filename.replace("\\", "/")
        path = Path(name)

        if path.is_absolute() or ".." in path.parts:
            raise ValueError("ZIP contém caminho inseguro.")

        if not name or name.startswith("/"):
            raise ValueError("Nome de arquivo inválido.")

        # Não extrair links simbólicos.
        mode = (entry.external_attr >> 16) & 0o170000
        if mode == 0o120000:
            continue

        if entry.is_dir():
            continue

        total_size += entry.file_size

        if entry.file_size > 512 * 1024 * 1024:
            raise ValueError("Arquivo individual excede 512 MB.")

        if total_size > 2 * 1024 * 1024 * 1024:
            raise ValueError("Conteúdo descompactado excede 2 GB.")

        target = (destination / path).resolve()
        target.relative_to(destination.resolve())
        target.parent.mkdir(parents=True, exist_ok=True)

        with zf.open(entry) as source, target.open("wb") as output:
            shutil.copyfileobj(source, output)

        files.append({
            "path": name,
            "size": entry.file_size,
            "category": classify_file(name)
        })

    return files


@app.post("/api/import")
def import_zip():
    uploaded = request.files.get("file")

    if uploaded is None or not uploaded.filename:
        return jsonify({"error": "Nenhum arquivo enviado."}), 400

    if not uploaded.filename.lower().endswith(".zip"):
        return jsonify({"error": "Formato não aceito. Envie um ZIP."}), 400

    package_id = datetime.now().strftime("%Y%m%d_%H%M%S") + "_" + uuid.uuid4().hex[:6]
    destination = IMPORTS / package_id
    destination.mkdir(parents=True, exist_ok=False)

    zip_path = destination / "pacote_original.zip"

    try:
        uploaded.save(zip_path)

        if not zipfile.is_zipfile(zip_path):
            raise ValueError("O arquivo enviado não é um ZIP válido.")

        with zipfile.ZipFile(zip_path) as zf:
            bad_file = zf.testzip()
            if bad_file:
                raise ValueError("ZIP corrompido: " + bad_file)

            files = safe_extract(zf, destination / "extraido")

        platform, indicators = identify_platform(
            [item["path"] for item in files]
        )

        categories = {}
        for item in files:
            category = item["category"]
            categories[category] = categories.get(category, 0) + 1

        report = {
            "id": package_id,
            "original_filename": uploaded.filename,
            "platform": platform,
            "total_files": len(files),
            "total_size": sum(item["size"] for item in files),
            "categories": categories,
            "indicators": indicators,
            "files": files,
            "status": "analisado",
            "note": "Classificação preliminar por nomes, extensões e estrutura. Não confirma compatibilidade nem conteúdo interno."
        }

        report_path = REPORTS / f"{package_id}.json"
        report_path.write_text(
            json.dumps(report, ensure_ascii=False, indent=2),
            encoding="utf-8"
        )

        return jsonify({
            "success": True,
            "message": "Pacote recebido e analisado.",
            "report": report
        })

    except Exception as error:
        shutil.rmtree(destination, ignore_errors=True)
        return jsonify({"error": str(error)}), 400


@app.get("/api/reports")
def reports():
    result = []

    for path in sorted(REPORTS.glob("*.json")):
        result.append({
            "id": "relatorios_zip/" + path.name,
            "filename": path.name,
            "size": path.stat().st_size
        })

    if ANALYSIS.is_dir():
        for path in sorted(ANALYSIS.glob("*.txt")):
            result.append({
                "id": path.relative_to(ANALYSIS).as_posix(),
                "filename": path.name,
                "size": path.stat().st_size
            })

    return jsonify({"reports": result})


@app.get("/api/report")
def report():
    report_id = request.args.get("id", "")
    target = (ANALYSIS / report_id).resolve()

    try:
        target.relative_to(ANALYSIS.resolve())
    except ValueError:
        abort(403)

    if not target.is_file() or target.suffix.lower() not in (".txt", ".json"):
        abort(404)

    if target.stat().st_size > 5_000_000:
        return jsonify({"error": "Relatório muito grande."}), 413

    return jsonify({
        "id": report_id,
        "content": target.read_text(encoding="utf-8", errors="replace")
    })


if __name__ == "__main__":
    print("WWHD Feminino Studio — serviço local")
    print("Endereço: http://127.0.0.1:8765")
    app.run(host="127.0.0.1", port=8765, debug=False)

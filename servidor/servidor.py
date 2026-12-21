from flask import Flask, jsonify, request, abort
from pathlib import Path
import secrets
import sys
import json

app = Flask(__name__)

HOME = Path.home()
PROJECT = HOME / "WWHD_Feminino"
ANALYSIS = PROJECT / "analise"
STUDIO = HOME / "WWHD_Feminino_Studio"

CONFIG = HOME / ".config" / "wwhd-feminino"
TOKEN_FILE = CONFIG / "token"

CONFIG.mkdir(parents=True, exist_ok=True)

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
    if not ANALYSIS.is_dir():
        return jsonify({"scripts": []})

    result = []
    for path in sorted(ANALYSIS.glob("*.py")):
        result.append({
            "id": path.stem,
            "filename": path.name,
            "execution": "pending_validation"
        })

    return jsonify({"scripts": result})

@app.get("/api/reports")
def reports():
    result = []

    if ANALYSIS.is_dir():
        for path in sorted(ANALYSIS.rglob("*")):
            if path.is_file() and path.suffix.lower() in (".txt", ".json"):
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

    if target.stat().st_size > 1_000_000:
        return jsonify({"error": "Relatório muito grande"}), 413

    return jsonify({
        "id": report_id,
        "content": target.read_text(encoding="utf-8", errors="replace")
    })

if __name__ == "__main__":
    print("WWHD Feminino Studio — serviço local")
    print("Endereço: http://127.0.0.1:8765")
    app.run(host="127.0.0.1", port=8765, debug=False)

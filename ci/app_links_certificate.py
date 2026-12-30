"""Only the public ephemeral QA certificate is exported; no signing key or APK leaves CI."""
import argparse
import json
import os
import re
import subprocess
import time
import urllib.request
from pathlib import Path

HOST = "soldi.danielegalati.com"
PACKAGE = "com.gernalix.soldi.qa"
RELATION = "delegate_permission/common.handle_all_urls"
BRANCH = "refs/heads/task/soldi-app-links-smoke-20261231"

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None

def require(condition, message):
    if not condition:
        raise SystemExit(message)

def address():
    return f"https://{HOST}/.well-known/assetlinks.json"

def main():
    require(os.environ.get("GITHUB_ACTIONS") == "true" and
            os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted" and
            os.environ.get("GITHUB_REPOSITORY") == "gernalix/Soldi" and
            os.environ.get("GITHUB_REF") == BRANCH, "Live association is restricted to the isolated hosted QA branch")
    parser = argparse.ArgumentParser()
    parser.add_argument("--wait", action="store_true")
    args = parser.parse_args()
    out = Path(os.environ["RUNNER_TEMP"]) / "soldi-review" / "app-links-certificate.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    if not args.wait:
        apks = list(Path("apps/soldi/build/outputs/apk/personal/debug").glob("*.apk"))
        require(len(apks) == 1, "Expected one review APK")
        signer = Path(os.environ["ANDROID_HOME"]) / "build-tools/36.0.0/apksigner"
        result = subprocess.run([str(signer), "verify", "--print-certs", str(apks[0])], check=True, capture_output=True, text=True)
        digests = re.findall(r"certificate SHA-256 digest: ([0-9a-fA-F]{64})", result.stdout)
        require(len(digests) == 1, "Expected exactly one ephemeral public certificate")
        fingerprint = ":".join(digests[0][i:i+2].upper() for i in range(0, 64, 2))
        statement = [{"relation": [RELATION], "target": {"namespace": "android_app", "package_name": PACKAGE, "sha256_cert_fingerprints": [fingerprint]}}]
        out.write_text(json.dumps(statement, indent=2) + "\n")
        print("PUBLIC_QA_FINGERPRINT=" + fingerprint, flush=True)
        print("PUBLIC_QA_PACKAGE=" + PACKAGE, flush=True)
        return
    expected = json.loads(out.read_text())[0]["target"]["sha256_cert_fingerprints"][0]
    opener = urllib.request.build_opener(NoRedirect())
    deadline = time.monotonic() + 1200
    while time.monotonic() < deadline:
        try:
            request = urllib.request.Request(address(), headers={"Accept": "application/json", "User-Agent": "Soldi-AppLinks-QA/1"})
            with opener.open(request, timeout=10) as response:
                payload = json.load(response)
                valid = response.status == 200 and response.url == address() and response.headers.get_content_type() == "application/json"
            if valid and any(RELATION in x.get("relation", []) and x.get("target", {}).get("namespace") == "android_app" and x.get("target", {}).get("package_name") == PACKAGE and expected in x.get("target", {}).get("sha256_cert_fingerprints", []) for x in payload):
                print("Live Digital Asset Links statement matches the exact QA APK certificate", flush=True)
                return
        except (OSError, ValueError, TypeError, AttributeError):
            pass
        time.sleep(15)
    raise SystemExit("No matching public association before the bounded deadline; no domain state was forced")

if __name__ == "__main__":
    main()

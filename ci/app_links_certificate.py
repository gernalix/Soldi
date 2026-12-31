"""Public-only handoff for a stable, externally held, non-distribution QA signer."""
import argparse
import base64
import hashlib
import json
import os
import re
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

HOST = "soldi.danielegalati.com"
PACKAGE = "com.gernalix.soldi.qa"
RELATION = "delegate_permission/common.handle_all_urls"
BRANCH = "refs/heads/task/soldi-app-links-stable-20261231"
NOTES = "refs/notes/soldi-app-links-qa-20261231"
PIN = "4dcc460e4f0d713742e49df51596870043e463382c8c1f2de335941da474257f"
FINGERPRINT = ":".join(PIN[i:i+2].upper() for i in range(0, 64, 2))
ORIGIN = "https://github.com/gernalix/Soldi.git"


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def public_note(sha, key, timeout):
    """Read only a certificate or a response bound to the exact SDK request."""
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        fetch = subprocess.run(["git", "fetch", "--quiet", "--no-tags", "--no-recurse-submodules",
                                ORIGIN, f"{NOTES}:{NOTES}"], capture_output=True, timeout=40)
        if fetch.returncode == 0:
            note = subprocess.run(["git", "notes", "--ref=" + NOTES, "show", sha],
                                  capture_output=True, text=True)
            if note.returncode == 0:
                matches = {line.split()[1] for line in note.stdout.splitlines()
                           if len(line.split()) == 2 and line.split()[0] == key}
                if matches:
                    require(len(matches) == 1, "Ambiguous public QA response")
                    return base64.b64decode(matches.pop(), validate=True)
        time.sleep(12)
    raise SystemExit("No public QA response for this exact revision and request")


def make_apk(stage, temp, review, sdk, sha):
    apks = list(Path("apps/soldi/build/outputs/apk/personal/debug").glob("*.apk"))
    require(len(apks) == 1, "Expected exactly one review APK")
    package = subprocess.check_output([sdk/"aapt2", "dump", "packagename", apks[0]], text=True)
    require(package.strip() == PACKAGE, "Unexpected input package")
    cert, request, response = (temp/name for name in ("qa.cer", "qa.request", "qa.signature"))
    output = temp/"signed-soldi-qa.apk"
    if stage == "request":
        cert.write_bytes(public_note(sha, "certificate", 300))
    require(hashlib.sha256(cert.read_bytes()).hexdigest() == PIN, "Unrecognized QA certificate")
    library = sdk/"lib/apksigner.jar"
    java = ["java", "-cp", f"{temp}:{library}", "SoldiQaSigning", cert, apks[0], output, request]
    if stage == "request":
        subprocess.run(["javac", "-cp", library, "-d", temp, "ci/SoldiQaSigning.java"], check=True)
        subprocess.run(java, check=True)
        data = request.read_bytes()
        require(0 < len(data) < 4096 and cert.read_bytes() in data, "Unexpected SDK request")
        metadata = dict(sha=sha, run=os.environ["GITHUB_RUN_ID"], attempt=os.environ["GITHUB_RUN_ATTEMPT"],
                        package=PACKAGE, cert=PIN, signedData=base64.b64encode(data).decode())
        (review/"app-links-request.json").write_text(json.dumps(metadata) + "\n")
        print("Public QA request for", sha, hashlib.sha256(data).hexdigest())
        return
    digest = hashlib.sha256(request.read_bytes()).hexdigest()
    response.write_bytes(public_note(sha, digest, 900))
    require(response.stat().st_size == 256, "Unexpected response length")
    subprocess.run(java + [response], check=True)
    result = subprocess.check_output([sdk/"apksigner", "verify", "--verbose", "--print-certs", output],
                                     text=True)
    digests = re.findall(r"^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$",
                         result, re.MULTILINE)
    require([d.lower() for d in digests] == [PIN], "APK signer differs from the QA pin")
    require("Verified using v2 scheme (APK Signature Scheme v2): true" in result,
            "Expected a valid Android APK v2 signature")
    statement = [{"relation": [RELATION], "target": {"namespace": "android_app",
                  "package_name": PACKAGE, "sha256_cert_fingerprints": [FINGERPRINT]}}]
    (review/"app-links-certificate.json").write_text(json.dumps(statement, indent=2) + "\n")
    print("Verified sole Android QA signer:", FINGERPRINT, flush=True)
    print("QA_APK_SHA256=" + hashlib.sha256(output.read_bytes()).hexdigest(), flush=True)


def check_live():
    site = f"https://{HOST}"
    address = f"{site}/.well-known/assetlinks.json"
    query = urllib.parse.urlencode({"source.web.site": site, "relation": RELATION,
                                    "target.androidApp.packageName": PACKAGE,
                                    "target.androidApp.certificate.sha256Fingerprint": FINGERPRINT})
    google = "https://digitalassetlinks.googleapis.com/v1/assetlinks:check?" + query
    opener = urllib.request.build_opener(NoRedirect())
    # Identify the same QA client that the original smoke test used.
    opener.addheaders = [("Accept", "application/json"), ("User-Agent", "Soldi-AppLinks-QA/1")]
    deadline = time.monotonic() + 1200
    direct = False
    while time.monotonic() < deadline:
        stage = "origin"
        try:
            with opener.open(address, timeout=12) as res:
                direct = (res.status == 200 and res.url == address
                          and res.headers.get_content_type() == "application/json"
                          and json.load(res) == [{"relation": [RELATION], "target": {
                              "namespace": "android_app", "package_name": PACKAGE,
                              "sha256_cert_fingerprints": [FINGERPRINT]}}])
            if direct:
                print("DAL HTTPS 200, application/json, no redirect, exact package and sole signer",
                      flush=True)
                stage = "Google"
                with opener.open(google, timeout=15) as check:
                    api = json.load(check)
                    if check.status == 200 and api.get("linked") is True:
                        print("Google Digital Asset Links linked=true, maxAge:", api.get("maxAge"),
                              flush=True)
                        return
                print("Google has not confirmed the exact signer yet", flush=True)
        except urllib.error.HTTPError as error:
            if error.code not in (404, 408, 429, 500, 502, 503, 504):
                raise SystemExit(f"DAL {stage} refused the request: HTTP {error.code}") from None
            print(f"Waiting on DAL {stage}: HTTP {error.code}", flush=True)
        except (OSError, ValueError, TypeError, AttributeError) as error:
            print(f"Waiting on DAL {stage}:", type(error).__name__, flush=True)
        time.sleep(25)
    raise SystemExit(f"DAL deadline exceeded (direct={direct}). No domain state was forced.")


def main():
    require(os.environ.get("GITHUB_ACTIONS") == "true" and
            os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted" and
            os.environ.get("GITHUB_REPOSITORY") == "gernalix/Soldi" and
            os.environ.get("GITHUB_EVENT_NAME") == "push" and
            os.environ.get("GITHUB_REF") == BRANCH and
            json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text())["repository"]["visibility"] == "public",
            "Live association is restricted to the isolated hosted QA branch")
    parser = argparse.ArgumentParser()
    parser.add_argument("stage", choices=("request", "sign", "verify"))
    args = parser.parse_args()
    temp = Path(os.environ["RUNNER_TEMP"])
    review = temp/"soldi-review"
    review.mkdir(parents=True, exist_ok=True)
    if args.stage == "verify":
        check_live()
    else:
        make_apk(args.stage, temp, review, Path(os.environ["ANDROID_HOME"])/"build-tools/36.0.0",
                 os.environ["GITHUB_SHA"])


if __name__ == "__main__":
    main()

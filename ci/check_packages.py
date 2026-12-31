"""Inspect both distributions, merged manifests, actual bytecode, offline index and unit reports."""
import json
import os
import re
import sqlite3
import struct
import subprocess
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path
from zipfile import ZipFile

APP=Path("apps/soldi")
BUILD=APP/"build"
PIN=Path("shared/android-common")
BASE="com.gernalix.soldi"
NS="{http://schemas.android.com/apk/res/android}"
OLD=re.compile("|".join(("personal"+r"[ _-]?hub",r"\bP"+r"H\b","p"+"hbackup","hub"+"context"+r"\b",
                         "hub"+"module",":feature"+":",":contracts"+":")),re.I)


def need(test, message):
    if not test:
        raise SystemExit(message)


def timestamps():
    """Inspect declared types including hidden columns. An index sort order is not a column type."""
    db=sqlite3.connect(":memory:")
    try:
        ddl=APP/"src/main/resources/soldi"
        scripts=[PIN/"storage/src/main/resources/common/profile.sql",ddl/"banking.sql",ddl/"ledger.sql"]
        need(set(ddl.glob("*.sql"))==set(scripts[1:]),"Unreviewed product schema")
        for path in scripts:
            db.executescript(path.read_text())
        columns=list(db.execute("""SELECT m.name,c.name,c.type FROM sqlite_master m,pragma_table_xinfo(m.name) c
                   WHERE m.type='table' AND substr(lower(c.name),-3)='_ms'"""))
        need(len(columns)>=26,"Time contract is incomplete")
        for table,name,kind in columns:
            need(kind=="INTEGER","Invalid epoch column "+table+"."+name)
        print("Verified",len(columns),"integer time columns in the compiled schema")
    finally:
        db.close()


def sources():
    files=subprocess.check_output(["git","ls-files","-z"]).decode().strip("\0").split("\0")
    for name in files:
        p=Path(name)
        if p==PIN:
            continue
        need(p.suffix not in {".apk",".aab",".db",".sqlite",".key",".age",".jks",".log",".pem",".zip"},"Data file in Git")
        text=p.read_text()
        need(not OLD.search(name+"\n"+text),"Unexpected namespace in "+name)
        if name.startswith("apps/") and p.suffix in (".xml",".kt",".sql",".kts"):
            need(not re.search(r"import com\.gernalix\.(?!common\.|personal\.|soldi\.)|android\.webkit\.WebView|"
                               r"MODE_NIGHT_|setDefaultNightMode|:qa\b|:apps:(?!soldi)|file://",text),
                 "Foreign product or unsupported UI surface in "+name)
            need("tools/migration" not in text,"Converter has leaked into the application")
    timestamps()
    need(list(Path("apps").glob("*/product.properties"))==[APP/"product.properties"],"Extra product")
    need(all(OLD.search(item) for item in ("personal"+"Hub","P"+"H","hub"+"Context")),"Invalid namespace tests")
    index=json.loads((APP/"src/main/resources/guide/index.json").read_text())
    need(index["appId"]==BASE and len(index["contexts"])>=100 and len(index["topics"])>=50,"Missing guide")
    print("Verified source boundaries, storage declarations, native UI and application identity")


def manifest(variant, app_id):
    candidates=[]
    for group in ("merged_manifests","merged_manifest","packaged_manifests"):
        candidates+=list((BUILD/"intermediates"/group/variant).glob("**/AndroidManifest.xml"))
    need(candidates,"No merged manifest for "+variant)
    for path in candidates:
        root=ET.parse(path).getroot()
        app=root.find("application")
        need(root.get("package")==app_id and app.get(NS+"name")==BASE+".SoldiApplication","Wrong application")
        need(app.get(NS+"allowBackup")=="false" and app.get(NS+"usesCleartextTraffic")=="false","Storage/network regression")
        launch=[a for a in app.findall("activity") if a.find("intent-filter/category[@"+NS+"name='android.intent.category.LAUNCHER']") is not None]
        need(len(launch)==1 and launch[0].get(NS+"name")==BASE+".SoldiActivity","Wrong main screen")
        need(any(a.get(NS+"name")=="com.gernalix.common.settings.SettingsActivity" for a in app.findall("activity")),
             "Missing settings")
        providers=app.findall("provider")
        need(any(p.get(NS+"authorities")==app_id+".captures" and p.get(NS+"exported")=="false" for p in providers),
             "Insecure photo provider")
        need(not any(p.get(NS+"exported")=="true" for p in providers),"Exported provider")
        permissions={p.get(NS+"name","") for p in root.findall("uses-permission")}
        forbidden={"READ_CONTACTS","WRITE_CONTACTS","READ_SMS","READ_EXTERNAL_STORAGE","MANAGE_EXTERNAL_STORAGE",
                   "READ_MEDIA_IMAGES","QUERY_ALL_PACKAGES","ACCESS_FINE_LOCATION"}
        need(not {p.split(".")[-1] for p in permissions} & forbidden,"Unneeded access")
        need(not OLD.search(path.read_text()),"Foreign manifest identity")


def dex_strings(data):
    """Read the actual DEX string pool, never arbitrary compressed data or instructions."""
    need(data.startswith(b"dex\n"),"Unknown bytecode container")
    count,offset=struct.unpack_from("<II",data,56)
    need(count and offset+4*count<=len(data),"Incomplete DEX strings")
    for pos in range(offset,offset+4*count,4):
        index=struct.unpack_from("<I",data,pos)[0]
        for _ in range(5):
            byte=data[index]
            index+=1
            if byte<128:
                break
        else:
            raise SystemExit("Invalid string length")
        yield data[index:data.index(0,index)].decode("utf-8","replace")


def inspect_pool(part):
    """Use the declaring class to distinguish third-party country codes and short member names."""
    suspects={literal for literal in dex_strings(part) if OLD.search(literal)}
    if not suspects:
        return
    need(all(len(value)==2 for value in suspects),"Obsolete product reference in packaged bytecode")
    # String pools coalesce constants. Require a known external owner and inspect every use,
    # including const-string/jumbo, static field values and field/method names.
    with tempfile.NamedTemporaryFile(suffix=".dex", dir=os.environ["RUNNER_TEMP"]) as f:
        f.write(part)
        f.flush()
        command=Path(os.environ["ANDROID_HOME"])/"build-tools/36.0.0/dexdump"
        owners=set()
        found=set()
        quoted=re.compile(rb"""["']([Pp][Hh])["']""")
        owner=None
        with subprocess.Popen([command,"-d",f.name],stdout=subprocess.PIPE) as process:
            for line in process.stdout:
                if b"Class descriptor" in line:
                    owner=line.strip().partition(b"'")[2].partition(b"'")[0].decode("utf-8","replace")
                elif b'"' in line or b"'" in line:
                    for symbol in quoted.findall(line):
                        need(owner and not owner.startswith("Lcom/gernalix/"),"Forbidden initials in a product class")
                        owners.add(owner)
                        found.add(symbol.decode())
            need(process.wait()==0,"Unable to verify compiled constant owners")
        for owner in sorted(owners):
            parts=owner.removeprefix("L").split("/")
            print("Two-letter constant in external bytecode namespace","/".join(parts[:min(5,len(parts)-1)]))
        need(found==suspects,"Unaccounted two-letter string in bytecode")
        approved=("Lorg/bouncycastle/math/ec/rfc8032/",)
        need(all(owner.startswith(approved) for owner in owners),"Review the external owner of a short identifier")


def package(pattern,personal):
    paths=list((BUILD/"outputs").glob(pattern))
    need(len(paths)==1,"Expected one "+pattern)
    product=BASE+(".qa" if personal else "")
    variant="personalDebug" if personal else "playRelease"
    manifest(variant,product)
    expected=(APP/"src/main/resources/guide/index.json").read_bytes()
    with ZipFile(paths[0]) as z:
        names=z.namelist()
        need(not any("tools/migration" in n or n.endswith((".py",".key",".age",".sqlite",".db")) for n in names),
             "Unexpected data or converter in package")
        guides=[n for n in names if n.endswith("/guide/index.json") or n=="guide/index.json"]
        need(len(guides)==1 and z.read(guides[0])==expected,"Packaged help differs from Git")
        binaries=[z.read(n) for n in names if n.endswith("AndroidManifest.xml")]
        need(binaries and any(product.encode() in p or product.encode("utf-16le") in p for p in binaries),"Wrong packaged identity")
        dex=[z.read(n) for n in names if n.endswith(".dex")]
        need(dex,"Missing bytecode")
        for part in dex:
            inspect_pool(part)
        for clazz in ("soldi/SoldiActivity","soldi/BankWorker","soldi/ReminderWorker","common/settings/HelpGuide",
                      "common/settings/SettingsActivity","common/backup/BackupEngine","common/storage/ProfileStore"):
            need(any(("Lcom/gernalix/"+clazz+";").encode() in part for part in dex),"Missing "+clazz)
        need(not any(b"Lcom/gernalix/qa/" in part or b"Lorg/example/client/" in part for part in dex),"QA embedded")
        need(personal==any(b"Lcom/gernalix/personal/" in part for part in dex),"Wrong distribution dependency")
        if not personal:
            need(not any(n.upper().endswith((".RSA",".DSA",".EC",".SF")) and n.startswith("META-INF/") for n in names),
                 "Play bundle must be unsigned")
            for n in names:
                if n.endswith((".dex",".pb",".xml")):
                    data=z.read(n).lower()
                    need(not any(b in data for b in (b"personal_bridge",b"data bridge",b"databridge")),"Personal service in Play")
        for field in ("GITHUB_SHA","COMMON_SHA"):
            sha=os.environ[field].encode()
            need(any(sha in block for block in dex),"Missing "+field+" in "+variant)
            print(variant,field,sha.decode())
    tested="PersonalDebug" if personal else "PlayDebug"
    reports=list((BUILD/"test-results"/("test"+tested+"UnitTest")).glob("TEST-*.xml"))
    names=set()
    count=0
    field_tests=0
    for report in reports:
        suite=ET.parse(report).getroot()
        need(not any(int(suite.get(metric,"0")) for metric in ("skipped","failures","errors")),"Incomplete tests")
        names.add(suite.get("name","").split(".")[-1])
        count+=int(suite.get("tests","0"))
        if suite.get("name")==BASE+".SoldiFacetIndexTest":
            field_tests+=int(suite.get("tests","0"))
    need({"FinanceTest","BankingTest"}<=names and count>0,"Missing financial or banking tests")
    need(field_tests>=9,"Missing repeated field tests")
    print(tested,field_tests,"repeated field tests passed")
    print(tested,count,"JVM tests passed,",variant,"package, manifest and variant checks passed")


if __name__=="__main__":
    need(os.environ.get("GITHUB_ACTIONS")=="true" and os.environ["RUNNER_ENVIRONMENT"]=="github-hosted","CI only")
    need(os.environ["GITHUB_SHA"]!=os.environ["COMMON_SHA"],"Distinct revisions required")
    sources()
    package("apk/personal/debug/*.apk", True)
    package("bundle/playRelease/*.aab", False)

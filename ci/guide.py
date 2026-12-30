"""Product-specific checks. Only the public runner may open a guide in a browser."""
import json
import os
import sys
import time
from pathlib import Path

sys.path.insert(0,"shared/android-common/tools/workflowy-guide-sync")
from spec import Project, digest, read, require

app=Project(Path.cwd())
guide=app.registry
require(os.environ["GITHUB_ACTIONS"]=="true" and os.environ["RUNNER_ENVIRONMENT"]=="github-hosted","CI only")
require(guide["appId"]=="com.gernalix.soldi","Wrong adapter")
require(app.config["workflows"]==["android-ci.yml","migration-ci.yml","android-emulator.yml"],"All checks required")
require(app.config["anonymousWorkflow"]=="android-ci.yml","Unexpected proof job")
runtime=read(Path(app.config["generated"]))
require(runtime["share"]==guide["share"],"Reader bound to another share")
for entry in guide["contexts"]:
    if entry["state"]!="active":
        continue
    local=runtime["contexts"][entry["key"].removeprefix("soldi.")]
    topic=local["topics"][0]
    require(local["id"]==entry["uiId"] and entry["topics"][0]==topic,"Incorrect UI mapping")
    require(runtime["topics"][topic]["url"]==app.topics[topic]["url"],"Unexpected route")
report={"revision":os.environ["GITHUB_SHA"],"registry":digest(guide),"run":int(os.environ["GITHUB_RUN_ID"]),
        "version":guide["version"],"attempt":int(os.environ["GITHUB_RUN_ATTEMPT"]),
        "startedAtMs":time.time_ns()//1000000,"atMs":time.time_ns()//1000000,"success":False,"verified":0,"contentMatches":False}
stage=Path("guide/pilot.json")
if guide["share"] or stage.exists():
    from anonymous import verify_public
    from spec import Refused
    require(not (guide["share"] and stage.exists() and not app.staged()),"Remove the staging manifest")
    try:
        report.update(verify_public(app,read(stage) if stage.exists() else None))
    except Refused as e:
        sys.exit("Public guide verification stopped. "+str(e))
    except Exception as e:
        sys.exit("Public guide verification incomplete. "+type(e).__name__)
    if app.staged():
        expected=set(app.topics) if stage.exists() else set(app.topics)-app.staged()
        require(guide["channel"]=="preview" and not report["success"] and not report["contentMatches"] and
                report["pending"]==sorted(app.staged()) and report["verified"]==len(expected)
                and set(report["topics"])==expected,"Incomplete preview preflight")
        print("Reservation preflight only. Pending chapters cannot be released.")
    else:
        require(report["success"] and report["verified"]==len(app.topics),"Public reader proof missing")
else:
    require(guide["channel"]=="preview" and all(not x["url"] for x in app.topics.values()),"Missing public destinations")
    print("Pre-publication preview. All routes have on-device text. No anonymous or release claim.")
Path(os.environ["RUNNER_TEMP"],"anonymous.json").write_text(json.dumps(report,indent=2)+"\n")

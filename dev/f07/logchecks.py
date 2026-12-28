"""Check packaged classes against local build output. Retain only test counts and hashes."""
from pathlib import Path
from hashlib import sha256
import json, os, re, subprocess, zipfile
from xml.etree import ElementTree

base=Path(__file__).resolve().parents[2]
jar="target/ai-capability-platform-0.4.0-beta.4.jar"
expected=sha256((base/jar).read_bytes()).hexdigest()
assert __debug__

def check(root):
    with zipfile.ZipFile(root/jar) as z:
        for name in z.namelist():
            if name.startswith("BOOT-INF/classes/") and not name.endswith("/"):
                dst=root/"target/classes"/name.removeprefix("BOOT-INF/classes/")
                assert dst.read_bytes() == z.read(name), name
    h=sha256()
    for path in sorted((root/"target/test-classes").rglob("*")):
        if path.is_file():
            h.update(path.read_bytes())
    proc=subprocess.run([root/"mvnw","-o","-B","-ntp","-Dtest=*LoggingTest,ProviderProtocolTest","surefire:test"],
                        cwd=root,env=dict(PATH=os.environ["PATH"],JAVA_HOME=os.environ["JAVA_HOME"],HOME=str(Path.home())),
                        stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=100)
    reports=root/"target/surefire-reports"
    logs=[proc.stdout]+[f.read_bytes() for f in reports.iterdir() if f.name.endswith(("LoggingTest.xml", "ProviderProtocolTest.xml"))]
    assert not any(re.search(rb'SENSITIVE_|Caused by:|Aggregation Error|^\s+at \w+\.',log,re.M) for log in logs)
    counts={}
    for file in sorted(reports.glob("TEST-*.xml")):
        if not file.name.endswith(("LoggingTest.xml", "ProviderProtocolTest.xml")):
            continue
        report=ElementTree.parse(file).getroot()
        counts[report.attrib["name"].split(".")[-1]]=int(report.attrib["tests"])
        assert all(report.attrib[k]=="0" for k in ("failures","errors","skipped"))
    assert proc.returncode==0 and len(counts)==8 and min(counts.values())>0,counts
    result=dict(jar=expected,pom=sha256((root/"pom.xml").read_bytes()).hexdigest(),testClasses=h.hexdigest(),
                tests=counts,failed=0,errors=0,skipped=0,scanned=len(logs),hits=0)
    print(json.dumps(result,indent=2))

check(base)

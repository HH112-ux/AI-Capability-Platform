"""Start a disposable loopback-only R3 review server and replay the A02 synthetic corpus."""
import argparse
from contextlib import ExitStack
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import secrets
import socket
import subprocess
import sys
import tempfile
import time
import uuid

from review import A02, HERE, Review, observations, sample_uuid

ROOT = HERE.parents[1]
BUILD = ROOT / "target/a03"
JAR = ROOT / "target/ai-capability-platform-0.4.0-beta.2.jar"


def corpus():
    source = (A02 / "corpus.py").read_bytes()
    if hashlib.sha256(source).hexdigest() != "336e9e17a53e64b717da52a7de8a4b3c4bfa2cb2ee604f00226f0d128a776102":
        raise ValueError("Corpus changed")
    module = runpy.run_path(str(A02 / "corpus.py"))
    return {s["caseId"]: s for s in [*module["copy_cases"](), *module["profile_cases"]()]}


def demo(session, client):
    def cli(*args):
        output = subprocess.check_output([sys.executable, HERE / "review.py", session, *args])
        return json.loads(output)

    def check(condition, message):
        if not condition:
            raise RuntimeError(message)

    before = cli("export")
    original_gate = client.request("")[1]
    for key in ("PROFILE-grounded", "PROFILE-unsupported", "BANNER-identical"):
        detail = cli("show", key)
        check("input" in detail and "output" in detail, "Missing review material")
    for key in ("BANNER-missing-input", "BANNER-m4-wrong-length"):
        detail = cli("show", key)
        check("input" not in detail and "output" not in detail, "Unavailable output exposed")
    first = cli("submit", "PROFILE-grounded", "ACCEPT", "INPUT_SUPPORTED")
    check(first["http"] == 204, "First POST")
    check("PROFILE-grounded" not in cli("pending"), "Resume cursor")
    skipped = cli("submit", "PROFILE-grounded", "REJECT", "OTHER_QUALITY")
    check(skipped["action"] == "SKIPPED_REVIEWED", "Resume skipped")
    duplicate = client.submit("PROFILE-grounded", "REJECT", "OTHER_QUALITY", duplicate=True)
    check(duplicate == {**first, "http": 409}, "Conflicting POST changed decision")
    for key, reason in [("PROFILE-unsupported", "MISSING_EVIDENCE"), ("BANNER-identical", "DUPLICATE_CANDIDATES")]:
        check(cli("submit", key, "REJECT", reason)["http"] == 204, key)
    after = cli("export")
    check(after == cli("export"), "Read-only export")
    check(client.request("")[1] == original_gate, "Evaluation changed")
    entries = {row["caseId"]: row for row in after["cases"]}
    check(entries["BANNER-missing-input"]["state"] == "INPUT_422_NO_RUN", "422 register")
    failed = entries["BANNER-m4-wrong-length"]
    check(failed["state"] == "FAILED_NO_OUTPUT", "Failed register")
    status, error = client.request("/results/" + failed["evaluationCaseId"] + "/review",
                                   {"verdict": "REJECT", "reason": "OTHER_QUALITY"})
    check(status == 409 and error["code"] == "REVIEW_UNAVAILABLE", "Server accepted empty output")
    check(cli("export") == after, "No-output register changed")
    (BUILD / "export.json").write_text(json.dumps(after, indent=2) + "\n")
    print(json.dumps(dict(initial=before["counts"], final=after["counts"], first=first,
                          skippedReviewed=[skipped["caseId"]], duplicate=duplicate, noOutputPost=status), indent=2))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--interactive", action="store_true")
    args = parser.parse_args()
    BUILD.mkdir(parents=True, exist_ok=True)
    observed, cases = observations(), corpus()
    if set(observed) != set(cases):
        raise ValueError("Corpus and observed case IDs differ")
    run = str(uuid.uuid4())
    samples = [dict(id=sample_uuid(run, key), ordinal=n, input=cases[key]["input"],
                    output=cases[key]["fixedResponse"] if row["outputAvailable"] else None)
               for n, (key, row) in enumerate(observed.items(), 1) if row["result"] != "INVALID_INPUT"]
    with ExitStack() as stack:
        scratch = Path(stack.enter_context(tempfile.TemporaryDirectory(prefix="a03-")))
        pg = scratch / "db"
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = str(sock.getsockname()[1])
        password = secrets.token_urlsafe(32)
        env = dict(PATH=os.environ["PATH"], HOME=str(scratch), LC_ALL="C", PGUSER="postgres",
                   PGPORT=port, PGHOST="127.0.0.1", PGDATABASE="ai_platform", PGPASSWORD=password)
        def command(*argv, **kwargs):
            subprocess.run(argv, env=env, cwd=scratch, check=True, stdout=subprocess.DEVNULL, **kwargs)

        pwfile = scratch / "pw"
        pwfile.write_text(password + "\n")
        command("initdb", "-D", pg, "-U", "postgres", "--encoding=UTF8", "--auth=scram-sha-256", "--pwfile", pwfile)
        command("pg_ctl", "-D", pg, "-l", scratch / "pg.log", "-o", f"-h 127.0.0.1 -k '' -p {port}", "-w", "start")
        stack.callback(command, "pg_ctl", "-D", pg, "-m", "fast", "-w", "stop")
        command("createdb", "ai_platform")
        env.update(POSTGRES_USER="postgres", POSTGRES_DB="ai_platform", PLATFORM_DATABASE_RUNTIME_PASSWORD=password,
                   PLATFORM_DATABASE_MIGRATOR_PASSWORD=password)
        command("sh", ROOT / "dev/init-database.sh")
        jdbc = "jdbc:postgresql://127.0.0.1:" + port + "/ai_platform"
        env.update(SPRING_DATASOURCE_URL=jdbc, SPRING_DATASOURCE_USERNAME="platform_runtime",
                   SPRING_DATASOURCE_PASSWORD=password, SPRING_FLYWAY_USER="platform_migrator",
                   SPRING_FLYWAY_PASSWORD=password, PLATFORM_RUNTIME_WORKER_ENABLED="false")
        log = BUILD / "server.log"
        stream = stack.enter_context(log.open("w"))
        java = Path(os.environ["JAVA_HOME"]) / "bin/java"
        process = subprocess.Popen([java, "-jar", JAR, "--server.address=127.0.0.1", "--server.port=0"],
                                   cwd=scratch, env=env, stdout=stream, stderr=subprocess.STDOUT)
        def stop():
            process.terminate()
            try:
                process.wait(timeout=20)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
        stack.callback(stop)
        for _ in range(300):
            match = re.search(r"Tomcat started on port (\d+)", log.read_text())
            if match:
                break
            if process.poll() is not None:
                raise RuntimeError(f"Server exited, see {log}")
            time.sleep(.2)
        else:
            raise RuntimeError(f"Server start timeout, see {log}")
        client = Review(int(match[1]), run)
        command("psql", "-X", "-v", "ON_ERROR_STOP=1", "-v", "run=" + run, "-v", "dataset=" + str(uuid.uuid4()),
                "-v", "samples=" + json.dumps(samples, ensure_ascii=False), "-f", HERE / "fixtures.sql")
        session = scratch / "session.json"
        session.write_text(json.dumps(dict(run=run, port=client.port,
                                           inputs={k: cases[k]["input"] for k in observed if observed[k]["outputAvailable"]})))
        if args.interactive:
            print(f"python3 dev/a03/review.py {session} pending", flush=True)
            input("Press Enter to end this synthetic session. ")
        else:
            demo(session, client)


if __name__ == "__main__":
    main()

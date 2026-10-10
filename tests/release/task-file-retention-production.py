"""Exercise current JAR, prod profile/scheduler and recovery SQL in labelled containers.

Uses only cached, pinned images; never touches C:\\RowadData or existing volumes.
Run after task-file-retention.Tests.ps1 and packaging the same tested backend.
"""
import csv
import hashlib
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time
import uuid

sys.stdout.reconfigure(encoding="utf-8")
repo = Path(__file__).resolve().parents[2]
run_id = uuid.uuid4().hex
root = Path("C:/RowadBuildCache/disposable/task-file-retention-production") / run_id
app_base = "sha256:eaf1d3197f60269d1d0dd3c80dab7ffcc364e1e86eb0bae9490e54e78e2239a7"
app_base_tag = "rowad/rehearsal180-app:6c87ae9721344d039d75245294676a01"
# Exact locally verified PostgreSQL digest; no image pull is permitted.
pg_image = "postgres:17.11-bookworm@sha256:639ab7ceb90e13123085b741fb31ef493fba25463002f6da665352e7b534b652"
network, volume = f"retention-{run_id}", f"retention-{run_id}-pg"
db, app = f"retention-{run_id}-db", f"retention-{run_id}-app"
image = f"rowad/retention-fixture:{run_id}"
label = f"rowad.retention.run={run_id}"
cases = []
resources = []
record = {"state": "RUNNING", "runId": run_id, "fixtureRoot": str(root),
          "productionTouched": False, "productionActivation": "NOT_INSTALLED", "cases": cases}

def command(args, *, data=None, timeout=60, check=True):
    result = subprocess.run(args, input=data, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
    if check and result.returncode:
        raise RuntimeError(f"Fixture command failed: {args[0]} {args[1:3]}: " + result.stderr.decode(errors="replace")[-1500:])
    return result

def docker(*args, **kwargs):
    return command(["docker", *map(str, args)], **kwargs)

def sql(query, database="rowad"):
    return docker("exec", "-i", db, "psql", "-X", "-At", "-v", "ON_ERROR_STOP=1", "-U", "postgres", "-d", database,
                  data=query.encode()).stdout.decode().strip()

def check(name, condition):
    if not condition:
        raise AssertionError(name)
    cases.append({"name": name, "state": "PASS"})
    print("PASS " + name, flush=True)

def inspect_owned(kind, name):
    obj = json.loads(docker(kind, "inspect", name).stdout)[0]
    labels = obj.get("Labels", {}) if kind != "container" else obj["Config"]["Labels"]
    if labels.get("rowad.retention.run") != run_id:
        raise RuntimeError("Refuse to modify an unowned Docker resource")
    return obj

try:
    if root.exists() or any(p.is_symlink() or p.is_junction() for p in [root, *root.parents]):
        raise RuntimeError("Fixture path is linked or already exists")
    root.mkdir(parents=True)
    (root / "ROWAD_RETENTION_FIXTURE.marker").write_text(run_id)
    for part in ["uploads/final", "uploads/staging", "uploads/multipart-temp", "reports", "logs", "tls", "build"]:
        (root / part).mkdir(parents=True)
    previous = json.loads((repo.parents[1] / "production-records/TASK_FILE_RETENTION_20261010.json").read_text(encoding="utf-8-sig"))
    check("all 55 backend regressions passed on unchanged production sources", previous["state"] == "PASS" and previous["tests"] == 55 and previous["sourceUnchanged"])
    before = json.loads((Path(previous["fixtureRoot"]) / "source-before.json").read_text(encoding="utf-8-sig"))
    for path, sha in before.items():
        if hashlib.sha256((repo / path).read_bytes()).hexdigest() != sha:
            raise RuntimeError("Production source changed since backend tests: " + path)
    jar = repo / "backend/target/rowad-backend-0.0.1-SNAPSHOT.jar"
    record["backendJarSha256"] = hashlib.sha256(jar.read_bytes()).hexdigest()
    record["backendTestRecordSha256"] = hashlib.sha256((repo.parents[1] / "production-records/TASK_FILE_RETENTION_20261010.json").read_bytes()).hexdigest()
    shutil.copyfile(jar, root / "build/app.jar")
    (root / "build/Dockerfile").write_text(f"FROM {app_base_tag}\nCOPY --chown=10001:10001 app.jar /opt/rowad/rowad-backend.jar\n")
    check("cached container base matches the pinned image identity", json.loads(docker("image", "inspect", app_base_tag).stdout)[0]["Id"] == app_base)
    docker("image", "inspect", pg_image)
    docker("build", "--pull=false", "--network=none", "--label", label, "-t", image, root / "build", timeout=120)
    record["appImage"] = json.loads(docker("image", "inspect", image).stdout)[0]["Id"]
    docker("network", "create", "--internal", "--label", label, network); resources.append(("network", network))
    docker("volume", "create", "--label", label, volume); resources.append(("volume", volume))
    docker("run", "-d", "--pull=never", "--name", db, "--label", label, "--network", network, "--network-alias", "db",
           "--mount", f"type=volume,source={volume},target=/var/lib/postgresql/data", "-e", "POSTGRES_PASSWORD=fixture-only-2026", pg_image)
    resources.append(("container", db))
    for _ in range(30):
        if docker("exec", db, "pg_isready", "-U", "postgres", check=False).returncode == 0: break
        time.sleep(1)
    sql("CREATE ROLE rowad_migrator LOGIN PASSWORD 'fixture-only-2026'; CREATE ROLE rowad_runtime LOGIN PASSWORD 'fixture-only-2026'; CREATE DATABASE rowad OWNER rowad_migrator;", "postgres")
    sql("GRANT USAGE ON SCHEMA public TO rowad_runtime;")
    jdk = Path("C:/RowadBuildTools/temurin-21.0.12.1/jdk-21.0.12.1+1/bin")
    command([str(jdk / "keytool.exe"), "-genkeypair", "-noprompt", "-alias", "retention", "-keyalg", "RSA", "-keysize", "2048", "-validity", "1", "-dname", "CN=127.0.0.1", "-ext", "SAN=IP:127.0.0.1,DNS:localhost", "-storetype", "PKCS12", "-keystore", str(root / "tls/server.p12"), "-storepass", "fixture-only-2026"])
    command([str(jdk / "keytool.exe"), "-exportcert", "-rfc", "-alias", "retention", "-keystore", str(root / "tls/server.p12"), "-storepass", "fixture-only-2026", "-file", str(root / "tls/server.pem")])
    env = {"ROWAD_DB_URL": "jdbc:postgresql://db:5432/rowad", "ROWAD_DB_MIGRATION_USER": "rowad_migrator", "ROWAD_DB_MIGRATION_PASSWORD": "fixture-only-2026", "ROWAD_DB_RUNTIME_USER": "rowad_runtime", "ROWAD_DB_RUNTIME_PASSWORD": "fixture-only-2026", "SERVER_SSL_ENABLED": "true", "SERVER_SSL_KEY_STORE": "file:/etc/retention/server.p12", "SERVER_SSL_KEY_STORE_PASSWORD": "fixture-only-2026", "SERVER_SSL_KEY_STORE_TYPE": "PKCS12", "ROWAD_LOG_DIR": "/var/log/rowad"}
    args = ["run", "-d", "--pull=never", "--name", app, "--label", label, "--network", network,
            "--read-only", "--memory", "1g", "--pids-limit", "256", "--tmpfs", "/tmp:rw,nosuid,nodev,size=256m,uid=10001,gid=10001,mode=0700"]
    for source, target, ro in [("uploads", "/var/lib/rowad/uploads", False), ("reports", "/var/lib/rowad/reports-temp", False), ("logs", "/var/log/rowad", False), ("tls", "/etc/retention", True)]:
        args.extend(["--mount", f"type=bind,source={root / source},target={target}" + (",readonly" if ro else "")])
    for key, value in env.items(): args.extend(["-e", f"{key}={value}"])
    docker(*args, image); resources.append(("container", app))
    for _ in range(45):
        ready = docker("exec", app, "curl", "--cacert", "/etc/retention/server.pem", "-fsS", "https://127.0.0.1:9090/actuator/health/readiness", check=False)
        if ready.returncode == 0: break
        time.sleep(1)
    check("production profile starts healthy with V48", ready.returncode == 0 and sql("SELECT max(installed_rank) FROM flyway_schema_history WHERE success") == "48")
    shape = inspect_owned("container", app)
    check("production user and read-only root with private TLS and no published service ports", shape["Config"]["User"] == "10001:10001" and shape["HostConfig"]["ReadonlyRootfs"] and not shape["HostConfig"]["PortBindings"])
    check("production scheduler uses the unmodified 10-second start and 60-second poll", "SPRING_PROFILES_ACTIVE=prod" in shape["Config"]["Env"] and not any(v.startswith("ROWAD_FILES_") for v in shape["Config"]["Env"]))
    origin = "https://127.0.0.1:8080"
    def http(method, path, body=None, csrf=None):
        args = ["exec", "-i", app, "curl", "--cacert", "/etc/retention/server.pem", "--silent", "--show-error", "--max-time", "15", "--cookie", "/tmp/retention.cookies", "--cookie-jar", "/tmp/retention.cookies", "-H", f"Origin: {origin}", "-X", method, "--write-out", "\n%{http_code}", origin + path]
        if body is not None: args.extend(["-H", "Content-Type: application/json", "--data-binary", "@-"])
        if csrf: args.extend(["-H", f"X-CSRF-TOKEN: {csrf}"])
        result = docker(*args, data=json.dumps(body).encode() if body is not None else None)
        payload, status = result.stdout.rsplit(b"\n", 1)
        return int(status), payload
    helper = root / "HashFixture.java"
    helper.write_text('import org.springframework.security.crypto.bcrypt.BCrypt; class HashFixture { public static void main(String[] args) { System.out.print(BCrypt.hashpw("Retention-Fixture-2026!",BCrypt.gensalt(12))); }}')
    crypto = Path("C:/RowadBuildCache/packages/maven-repository/org/springframework/security/spring-security-crypto/7.1.1/spring-security-crypto-7.1.1.jar")
    password_hash = command([str(jdk / "java.exe"), "-cp", str(crypto), str(helper)]).stdout.decode()
    actor = str(uuid.uuid4())
    sql(f"INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES ('{actor}','retention-fixture','retention-fixture','Retention fixture','{password_hash}',false); INSERT INTO user_role(id,user_id,role_id) SELECT gen_random_uuid(),'{actor}',id FROM app_role WHERE code='SYSTEM_MANAGER';")
    code, body = http("GET", "/api/v1/auth/csrf"); check("TLS CSRF endpoint available", code == 200)
    csrf = json.loads(body)["token"]
    code, _ = http("POST", "/api/v1/auth/login", {"username": "retention-fixture", "password": "Retention-Fixture-2026!"}, csrf)
    check("real authenticated production session established", code == 200)
    pdf = b"%PDF-1.7\nRetention production fixture\n%%EOF\n"
    digest = hashlib.sha256(pdf).hexdigest()
    files = {}
    for name, task, complaint, elapsed in [("expired", True, False, "interval '600 hours'-interval '3 seconds'"), ("retained", True, False, "interval '1 hour'"), ("complaint", False, True, "interval '700 hours'"), ("shared", True, True, "interval '600 hours'-interval '3 seconds'")]:
        fid, key, tid = str(uuid.uuid4()), str(uuid.uuid4()), str(uuid.uuid4())
        directory = root / "uploads/final" / key; directory.mkdir(); (directory / "blob").write_bytes(pdf)
        sql(f"INSERT INTO file_object(id,storage_key,original_name,byte_size,mime_classification,sha256,uploader_id,verified_at,uploaded_at) VALUES ('{fid}','{key}','{name}.pdf',{len(pdf)},'application/pdf','{digest}','{actor}',clock_timestamp(),clock_timestamp()-({elapsed}));")
        if task:
            sql(f"BEGIN;INSERT INTO production_task(id,number_value,created_by,title) VALUES ('{tid}',nextval('task_number_seq'),'{actor}','Retention task');INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position) VALUES ('{tid}','{fid}','{actor}','DESIGN',1);COMMIT;")
        if complaint:
            cid = str(uuid.uuid4())
            sql(f"INSERT INTO complaint(id,submitted_by,anonymous,type_code,title,body) VALUES ('{cid}','{actor}',false,'OTHER','Retention complaint','Preserve evidence');INSERT INTO complaint_attachment(complaint_id,file_id,submitted_by,position) VALUES ('{cid}','{fid}','{actor}',1);")
        files[name] = {"id": fid, "key": key, "task": tid}
    expired = files["expired"]
    check("unexpired real download returns original bytes", http("GET", f"/api/v1/files/{files['retained']['id']}/download") == (200, pdf))
    time.sleep(4)
    check("expired download and thumbnail denied", all(http("GET", f"/api/v1/files/{expired['id']}/{action}")[0] == 404 for action in ["download", "thumbnail"]))
    print("Waiting for the production 60-second cleanup schedule...", flush=True)
    start = time.monotonic()
    while (root / "uploads/final" / expired["key"] / "blob").exists() and time.monotonic() - start < 75:
        time.sleep(2)
    check("production scheduler physically deletes expired task file without manual invocation", not (root / "uploads/final" / expired["key"] / "blob").exists())
    record["automaticCleanupObservedWithinSeconds"] = round(time.monotonic() - start, 2)
    check("expiry preserves original task and metadata tombstone", sql(f"SELECT count(*) FROM task_attachment a JOIN file_object f ON f.id=a.file_id WHERE f.id='{expired['id']}' AND f.purged_at IS NOT NULL") == "1")
    check("complaint-only, shared complaint and unexpired task bytes preserved", all((root / "uploads/final" / files[name]["key"] / "blob").read_bytes() == pdf for name in ["retained", "complaint", "shared"]))
    check("shared complaint does not extend task download lifetime", http("GET", f"/api/v1/files/{files['shared']['id']}/download")[0] == 404)
    docker("stop", "--time", "30", app)
    # Extract and execute the actual production export SQL after stopping fixture writers.
    import re
    shell = (repo / "deployment/maintenance-entrypoint.sh").read_text()
    blocks = re.findall(r"<<'SQL'\n(.*?)\nSQL", shell, flags=re.S)
    export = [b for b in blocks if "WITH business_references" in b]
    check("production backup export SQL identified", len(export) == 2)
    csv_text = sql(export[0]); facts = json.loads(sql(export[1]))
    (root / "references.csv").write_text(csv_text, encoding="utf-8")
    (root / "database-facts.json").write_text(json.dumps(facts, indent=2), encoding="utf-8")
    rows = list(csv.DictReader(io.StringIO(csv_text)))
    check("backup export excludes purged blob but includes all retained parent types", {r["file_id"] for r in rows} == {files[n]["id"] for n in ["retained", "complaint", "shared"]} and facts["referencedFileCount"] == 3 and facts["referenceCounts"] == {"task_attachment": 2, "complaint_attachment": 2})
    dump = docker("exec", db, "pg_dump", "-U", "rowad_migrator", "-Fc", "-d", "rowad").stdout
    (root / "database.dump").write_bytes(dump)
    sql("CREATE DATABASE rowad_retention_restore OWNER rowad_migrator;", "postgres")
    docker("exec", "-i", db, "pg_restore", "-U", "rowad_migrator", "--exit-on-error", "-d", "rowad_retention_restore", data=dump)
    restored_hashes = []
    for row in rows:
        key = str(uuid.UUID(row["storage_key"]))
        destination = root / "restored/uploads/final" / key / "blob"
        destination.parent.mkdir(parents=True)
        shutil.copyfile(root / "uploads/final" / key / "blob", destination)
        sha = hashlib.sha256(destination.read_bytes()).hexdigest()
        if sha != row["sha256"] or destination.stat().st_size != int(row["byte_size"]):
            raise RuntimeError("Restored file bytes do not match the snapshot inventory")
        restored_hashes.append({"fileId": row["file_id"], "sha256": sha})
    check("all three retained blobs restore into a new directory with matching byte counts and SHA-256", len(restored_hashes) == 3)
    config = {"dbContainer": db, "fixtureRoot": str(root), "runId": run_id, "records": [{"fileId": r["file_id"], "storageKey": r["storage_key"], "bytes": int(r["byte_size"]), "sha256": r["sha256"], "referenceCounts": {"task_attachment": int(r["task_attachment_count"]), "complaint_attachment": int(r["complaint_attachment_count"])}} for r in rows], "facts": facts}
    config["restoredFileHashes"] = restored_hashes
    (root / "restore-verification.json").write_text(json.dumps(config, indent=2))
    command(["C:/Program Files/PowerShell/7/pwsh.exe", "-NoProfile", "-File", str(repo / "tests/release/task-file-retention-recovery.ps1"), "-FixtureRecord", str(root / "restore-verification.json")], timeout=60)
    check("actual pg_dump/pg_restore passes production independent file and drill-count checks", True)
    check("restore preserves original expiry and tombstone without recreating purged blobs", sql(f"SELECT count(*) FROM file_object WHERE id='{expired['id']}' AND task_expires_at<=clock_timestamp() AND purged_at IS NOT NULL", "rowad_retention_restore") == "1")
    check("tested production sources remain unchanged throughout container qualification", all(hashlib.sha256((repo / path).read_bytes()).hexdigest() == sha for path, sha in before.items()))
    record["sourceUnchanged"] = True
    record["executedAtUtc"] = __import__("datetime").datetime.now(__import__("datetime").timezone.utc).isoformat()
    record["state"] = "PASS"
except Exception as error:
    record["state"] = "FAIL"
    record["failure"] = str(error)
    print(str(error), file=sys.stderr, flush=True)
finally:
    if root.exists():
        if ("container", app) in resources:
            (root / "app.log").write_bytes(docker("logs", app, check=False).stdout)
        for kind, name in reversed(resources):
            inspect_owned(kind, name)
            if kind == "container": docker("rm", "-f", name)
            else: docker(kind, "rm", name)
        record["ownedResourcesRemoved"] = True
        record["caseCount"] = len(cases)
        (root / "result.json").write_text(json.dumps(record, indent=2), encoding="utf-8")
        (repo.parents[1] / "production-records/TASK_FILE_RETENTION_PRODUCTION_20261010.json").write_text(json.dumps(record, indent=2), encoding="utf-8")
    print(f"{record['state']}: {len(cases)} production-shaped checks; {root}", flush=True)
sys.exit(0 if record["state"] == "PASS" else 1)

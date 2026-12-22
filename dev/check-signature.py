"""Verify a local single-platform OCI image using a disposable loopback registry."""
import argparse
from contextlib import ExitStack
import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import tempfile
import time
import urllib.request
import urllib.error


def sha256(data):
    return "sha256:" + hashlib.sha256(data).hexdigest()


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--image", required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--cosign", default="ghcr.io/sigstore/cosign/cosign:v3.1.7")
    parser.add_argument("--registry", default="registry:3")
    args = parser.parse_args()
    require(not args.output_dir.exists(), "Choose a new evidence directory")
    host = subprocess.check_output(["docker", "context", "inspect", "--format",
                                    "{{.Endpoints.docker.Host}}"], text=True).strip()
    require(host.startswith("unix://"), "Only a local Unix Docker socket is supported")
    name = "rc1-sign-" + secrets.token_hex(6)
    with tempfile.TemporaryDirectory() as config, ExitStack() as cleanup:
        env = {"PATH": os.environ["PATH"], "DOCKER_CONFIG": config, "DOCKER_HOST": host,
               "COSIGN_PASSWORD": secrets.token_urlsafe(32)}

        def docker(*command, negative=False):
            result = subprocess.run(["docker", *command], capture_output=True, env=env, timeout=180)
            if negative:
                require(result.returncode == 1 and b"Found: 0, Expected 1" in result.stderr,
                        "Wrong key did not produce the expected threshold rejection")
            elif result.returncode:
                raise SystemExit(f"Docker {command[0]} failed (exit {result.returncode})")
            return result.stdout.strip()

        def inspect(image, template="{{.Id}}"):
            return docker("image", "inspect", "--format", template, image).decode()

        digest = inspect(args.image)
        revision = inspect(args.image, '{{index .Config.Labels "org.opencontainers.image.revision"}}')
        require(re.fullmatch("[0-9a-f]{40}", revision), "Missing OCI revision")
        registry = inspect(args.registry)
        cosign = inspect(args.cosign)
        docker("run", "--pull=never", "-d", "--name", name, "-p", "127.0.0.1::5000", registry)
        cleanup.callback(docker, "rm", "-fv", name)
        address = docker("port", name, "5000/tcp").decode()
        require(re.fullmatch(r"127\.0\.0\.1:\d+", address), "Expected loopback port")
        client = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        client.addheaders = [("Accept", "application/vnd.oci.image.manifest.v1+json, application/vnd.oci.image.index.v1+json")]
        url = f"http://{address}/v2/"
        for _ in range(30):
            try:
                with client.open(url, timeout=2) as response:
                    if response.status == 200:
                        break
            except OSError:
                time.sleep(0.5)
        else:
            raise SystemExit("Registry unavailable")
        tag = address + "/platform:rc1"
        docker("tag", digest, tag)
        cleanup.callback(docker, "image", "rm", tag)
        docker("push", tag)
        with client.open(url + "platform/manifests/rc1", timeout=10) as response:
            require(sha256(response.read()) == response.headers["Docker-Content-Digest"] == digest,
                    "Registry manifest digest differs from the local OCI image")
        docker("volume", "create", name)
        cleanup.callback(docker, "volume", "rm", name)
        settings = Path(config) / "offline.json"
        settings.write_text(json.dumps({"mediaType": "application/vnd.dev.sigstore.signingconfig.v0.2+json",
                                        "rekorTlogConfig": {}, "tsaConfig": {}}))
        settings.chmod(0o644)
        staging = docker("create", "--network", "none", "-v", name + ":/keys", cosign, "version").decode()
        try:
            docker("cp", str(settings), staging + ":/keys/offline.json")
        finally:
            docker("rm", staging)

        def sign_tool(*command, negative=False):
            return docker("run", "--rm", "--pull=never", "--network", "container:" + name,
                          "--user", "0:0", "--cap-drop=ALL", "--security-opt=no-new-privileges",
                          "-w", "/keys", "-v", name + ":/keys",
                          "-e", "COSIGN_PASSWORD", cosign, *command, negative=negative)

        version = json.loads(sign_tool("version", "--json"))
        require(version["gitVersion"] == "v3.1.7", "Expected Cosign v3.1.7")
        for key in ("one", "other"):
            sign_tool("generate-key-pair", "--output-key-prefix", key)
        public = sign_tool("public-key", "--key", "one.key") + b"\n"
        require(public.startswith(b"-----BEGIN PUBLIC KEY-----") and b"PRIVATE" not in public,
                "Unexpected public key format")
        ref = "127.0.0.1:5000/platform@" + digest
        sign_tool("sign", "--yes", "--allow-http-registry", "--key", "one.key",
                  "--signing-config", "/keys/offline.json", ref)
        verify = ["verify", "--allow-http-registry", "--rekor-threshold=0", "--timestamp-threshold=0", "--key"]
        verified = json.loads(sign_tool(*verify, "one.pub", ref))
        require(verified[0]["critical"]["image"]["docker-manifest-digest"] == digest, "Wrong signed digest")
        sign_tool(*verify, "other.pub", ref, negative=True)
        try:
            index = client.open(url + "platform/referrers/" + digest, timeout=10)
        except urllib.error.HTTPError as error:
            if error.code != 404:
                raise
            error.close()
            index = client.open(url + "platform/manifests/" + digest.replace(":", "-"), timeout=10)
        with index as response:
            manifests = json.load(response)["manifests"]
        require(len(manifests) == 1, "Expected one signature attachment")
        signature = manifests[0]["digest"]
        with client.open(url + "platform/manifests/" + signature, timeout=10) as response:
            manifest = response.read()
            require(sha256(manifest) == signature and json.loads(manifest)["subject"]["digest"] == digest,
                    "Invalid signature attachment")
        layer = json.loads(manifest)["layers"][0]["digest"]
        with client.open(url + "platform/blobs/" + layer, timeout=10) as response:
            bundle = response.read()
        require(sha256(bundle) == layer and "dsseEnvelope" in json.loads(bundle), "Invalid signature bundle")
    report = dict(validationOnly=True, productionReleaseAuthorized=False, revision=revision,
                  verifiedAt=datetime.datetime.now(datetime.timezone.utc).isoformat(),
                  reference=ref, imageDigest=digest, signatureManifestDigest=signature,
                  cosignVersion=version["gitVersion"], cosignImage=cosign, registryImage=registry,
                  publicKeyDigest=sha256(public), bundleDigest=layer, positiveExit=0, wrongKeyExit=1,
                  rekorThreshold=0, timestampThreshold=0, verifiedClaims=verified)
    args.output_dir.mkdir(parents=True)
    (args.output_dir / "validation.pub").write_bytes(public)
    (args.output_dir / "bundle.json").write_bytes(bundle)
    (args.output_dir / "manifest.json").write_bytes(manifest)
    (args.output_dir / "signature.json").write_text(json.dumps(report, indent=2) + "\n")
    print("PASS", digest, signature)


if __name__ == "__main__":
    main()

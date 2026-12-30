"""What the benchmark scripts share: the server handling of scripts/server-test (re-exported as `run`),
the jars of this build and of the baseline, the free-space guard and the removal of the folders a script made.

The baseline is an earlier build: .work/baseline/<loader>/ with its production jar, its test
helper jar and BASELINE.json (see scripts/perf/baseline.py). Nothing here starts a process.
"""
import hashlib
import json
import pathlib
import shutil
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts" / "server-test"))
import run  # noqa: E402  (scripts/server-test/run.py)

BASELINE = ROOT / ".work" / "baseline"
# The whole round must stay under 8 GB; below this much free disk nothing new is started.
MINIMUM_FREE_GIB = 4
VERSIONS = ("baseline", "candidate")


def sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def require_free(gib=MINIMUM_FREE_GIB, where=ROOT):
    free = shutil.disk_usage(where).free
    if free < gib * 2 ** 30:
        raise SystemExit(f"only {free / 2 ** 30:.1f} GiB free; {gib} GiB are needed before another run")


def baseline_info(loader):
    path = BASELINE / loader / "BASELINE.json"
    if not path.is_file():
        raise SystemExit(f"no baseline for {loader}; run scripts/perf/baseline.py first")
    return json.loads(path.read_text())


def jar(version, loader):
    """The production jar of "baseline" or "candidate"."""
    run.set_loader(loader)
    if version == "candidate":
        return run.mod_jar()
    info = baseline_info(loader)
    path = BASELINE / loader / info["jar"]
    if sha256(path) != info["jarSha256"]:
        raise SystemExit(f"the baseline jar of {loader} changed since it was frozen")
    return path


def helper(version, loader):
    run.set_loader(loader)
    if version == "candidate":
        return run.helper_jar()
    return BASELINE / loader / baseline_info(loader)["helper"]


def inside_work(path):
    """A folder this round may delete: below .work/, never .work itself."""
    path = pathlib.Path(path).resolve()
    return (ROOT / ".work").resolve() in path.parents


def remove_own(path, marker=None):
    """Removes a folder a script of this round made: below .work/, and holding its marker file if one is named."""
    path = pathlib.Path(path)
    if not path.exists():
        return
    if not inside_work(path) or (marker and not (path / marker).exists()):
        raise SystemExit(f"refusing to remove {path}: not a folder of this round")
    shutil.rmtree(path)

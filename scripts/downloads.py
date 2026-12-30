"""Where the released mod is downloaded from: the one place for the website and the wiki (released=true)."""
from __future__ import annotations


def jar_name(loader: str, version: str, minecraft: str) -> str:
    """The file name of a release's jar; loader is "fabric" or "neoforge"."""
    return f"trunkline-{loader}-{minecraft}-{version}.jar"


def downloads(props: dict, repo: str | None = None, curseforge: str | None = None) -> dict | None:
    """The addresses of this version's release, or None while released is not true or there is no repository."""
    repo = (props.get("repo_url", "") if repo is None else repo).strip().rstrip("/")
    curseforge = (props.get("curseforge_url", "") if curseforge is None else curseforge).strip().rstrip("/")
    if props.get("released", "").strip() != "true" or not repo:
        return None
    version, minecraft = props["mod_version"].strip(), props["minecraft_version"].strip()
    # CurseForge's project page offers no download for alpha files, so it is the file pages which are linked.
    files = {label: props.get(f"curseforge_{label.lower()}_file", "").strip() for label in ("Fabric", "NeoForge")}
    pages = ({label: f"{curseforge}/files/{file}" for label, file in files.items()}
             if curseforge and all(files.values()) else {})
    return {
        "version": version,
        "minecraft": minecraft,
        "stage": "Alpha" if "alpha" in version else "In development",
        "curseforge": pages,  # one file page per loader, or empty: GitHub only
        "jars": {label: f"{repo}/releases/download/v{version}/{jar_name(label.lower(), version, minecraft)}"
                 for label in ("Fabric", "NeoForge")},
        "releases": f"{repo}/releases",
        "source": repo,
    }

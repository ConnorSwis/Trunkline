"""Where the released mod is downloaded from: the one place for the website and the wiki (released=true)."""
from __future__ import annotations


def jar_name(loader: str, version: str, minecraft: str) -> str:
    """The file name of a release's jar; loader is "fabric" or "neoforge"."""
    return f"trunkline-{loader}-{minecraft}-{version}.jar"


def downloads(props: dict, repo: str | None = None, curseforge: str | None = None) -> dict | None:
    """The addresses of this version's release, or None while released is not true or there is no repository."""
    repo = (props.get("repo_url", "") if repo is None else repo).strip().rstrip("/")
    curseforge = (props.get("curseforge_url", "") if curseforge is None else curseforge).strip()
    if props.get("released", "").strip() != "true" or not repo:
        return None
    version, minecraft = props["mod_version"].strip(), props["minecraft_version"].strip()
    return {
        "version": version,
        "minecraft": minecraft,
        "stage": "Alpha" if "alpha" in version else "In development",
        "curseforge": curseforge,
        "jars": {label: f"{repo}/releases/download/v{version}/{jar_name(label.lower(), version, minecraft)}"
                 for label in ("Fabric", "NeoForge")},
        "releases": f"{repo}/releases",
        "source": repo,
    }

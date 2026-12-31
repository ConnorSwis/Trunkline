#!/usr/bin/env bash
# A worktree for work beside other work, ready to build in seconds: Gradle's remapped Minecraft (.gradle/loom-cache) and
# the installed npm packages are copied from this checkout, on APFS and btrfs without using disk space.
#
#   scripts/worktree.sh add NAME [START]    .work/wt/NAME on the new branch wf/NAME, from START (default: HEAD)
#   scripts/worktree.sh fill                the same copies into this worktree, which something else made
#   scripts/worktree.sh remove NAME         remove it with its build output; refuses while it holds uncommitted work.
#                                           The branch stays.
#
# Ports: scripts/services.py takes free ones; servers of verify.py take turns by a lock. Uncommitted changes do not
# come along: commit first.
set -euo pipefail

main="$(git worktree list --porcelain | sed -n '1s/^worktree //p')"
here="$(git rev-parse --show-toplevel)"

fill() { # FROM TO
    local folder
    for folder in .gradle/loom-cache testing/web/node_modules deploy/mcp/node_modules site/scene/node_modules; do
        [[ -d "$1/$folder" && ! -e "$2/$folder" ]] || continue
        mkdir -p "$(dirname "$2/$folder")"
        # A clone shares its blocks with the original; elsewhere this is an ordinary copy.
        cp -Rc "$1/$folder" "$2/$folder" 2>/dev/null || cp -R --reflink=auto "$1/$folder" "$2/$folder" 2>/dev/null \
            || cp -R "$1/$folder" "$2/$folder"
        echo "copied $folder"
    done
}

case "${1:-}" in
    add)
        name="${2:?a name}"
        [[ "$name" =~ ^[a-z0-9][a-z0-9-]*$ ]] || { echo "name: small letters, digits and -" >&2; exit 2; }
        target="$here/.work/wt/$name"
        git worktree add -b "wf/$name" "$target" "${3:-HEAD}"
        fill "$here" "$target"
        echo "ready: $target"
        ;;
    fill)
        [[ "$here" != "$main" ]] || { echo "this is the main checkout" >&2; exit 2; }
        fill "$main" "$here"
        ;;
    remove)
        name="${2:?a name}"
        target="$(git worktree list --porcelain | sed -n "s|^worktree \(.*/.work/wt/$name\)\$|\1|p")"
        [[ -n "$target" ]] || { echo "no worktree .work/wt/$name" >&2; exit 2; }
        [[ -z "$(git -C "$target" status --porcelain)" ]] || {
            echo "$target holds uncommitted work:" >&2; git -C "$target" status --short >&2; exit 1; }
        # Its own .work/ is ignored by git, so the check above does not see worktrees in there.
        nested="$(git worktree list --porcelain | sed -n "s|^worktree ||p" | grep -F "$target/" || true)"
        [[ -z "$nested" ]] || { echo "$target holds other worktrees, remove these first:" >&2; echo "$nested" >&2; exit 1; }
        git worktree remove "$target"
        echo "removed $target; its branch stays"
        ;;
    *)
        sed -n '2,13s/^# \{0,1\}//p' "$0" >&2
        exit 2
        ;;
esac

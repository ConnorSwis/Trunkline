#!/usr/bin/env bash
# Builds, checks and deploys the website, the wiki and the documentation server for coding assistants to Cloudflare
# (static assets of two Workers, and one small Worker which holds the wiki's text).
#   scripts/deploy_sites.sh site|wiki|both|mcp|all [--dry-run|--build]
# --build stops before Cloudflare: scripts/services.py serves what it leaves in build/.
# 'both' is the website and the wiki; 'all' adds the documentation server.
# Needs: python3, ImageMagick, Node 22.19+, and for a real deployment `npx wrangler@<version> login` once.
# Addresses come from site_url, wiki_url and mcp_url in gradle.properties.
set -euo pipefail
cd "$(dirname "$0")/.."
WRANGLER=4.177.0
export WRANGLER_HIDE_BANNER=true WRANGLER_SEND_METRICS=false

target=${1:-}
dry=${2:-}
case "$target" in site|wiki|both|mcp|all) ;; *) echo "usage: $0 site|wiki|both|mcp|all [--dry-run|--build]" >&2; exit 2 ;; esac
case "$dry" in ""|--dry-run|--build) ;; *) echo "unknown option: $dry" >&2; exit 2 ;; esac

site_host=$(python3 scripts/site.py --print-host site)
wiki_host=$(python3 scripts/site.py --print-host wiki)
mcp_host=$(python3 scripts/mcp_data.py --print-host)

has_site='' has_wiki='' has_mcp=''
case "$target" in site|both|all) has_site=1 ;; esac
case "$target" in wiki|both|all) has_wiki=1 ;; esac
case "$target" in mcp|all) has_mcp=1 ;; esac

# The website links to the wiki: without its address, those links would be dead once online.
if [[ -n "$has_site" && -z "$dry" && -z "$wiki_host" ]]; then
  echo "set wiki_url in gradle.properties before deploying the website" >&2
  exit 1
fi

publish() { # name host
  local args=(deploy --config "deploy/$1/wrangler.jsonc")
  # A workers.dev address needs no custom domain; neither does an empty one.
  if [[ -n "$2" && "$2" != *.workers.dev ]]; then args+=(--domain "$2"); fi
  if [[ -n "$dry" ]]; then args+=(--dry-run); fi
  npx --yes "wrangler@$WRANGLER" "${args[@]}"
}

# The documentation server is made from the built wiki, so it needs that too.
if [[ -n "$has_wiki$has_mcp" ]]; then
  python3 scripts/wiki.py --check
  python3 scripts/wiki.py
fi
if [[ -n "$has_wiki" ]]; then
  cp deploy/wiki/_headers build/wiki/
  echo ".trunkline-wiki" > build/wiki/.assetsignore
  if [[ -n "$wiki_host" ]]; then
    printf 'User-agent: *\nAllow: /\nSitemap: https://%s/sitemap.xml\n' "$wiki_host" > build/wiki/robots.txt
  fi
fi
if [[ -n "$has_site" ]]; then
  python3 scripts/site.py --check
  python3 scripts/site.py
fi
if [[ -n "$has_mcp" ]]; then
  python3 scripts/mcp_data.py
  (cd deploy/mcp && npm ci --ignore-scripts --no-audit --no-fund && npm run build && npm test)
fi

if [[ "$dry" == --build ]]; then exit 0; fi

# The wiki first, so that neither the website nor the server points at a wiki which is not there yet.
if [[ -n "$has_wiki" ]]; then publish wiki "$wiki_host"; fi
if [[ -n "$has_site" ]]; then publish site "$site_host"; fi
if [[ -n "$has_mcp" ]]; then publish mcp "$mcp_host"; fi

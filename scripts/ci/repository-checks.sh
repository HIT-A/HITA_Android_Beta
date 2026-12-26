#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$root"

python3 scripts/test_check_repository.py

args=()
if [[ -n "${LAYER_BASE_SHA:-}" ]]; then
  # The distribution-only parent has no Android allowlist. For this one
  # integration compare against the exact Android history being imported.
  if [[ "$LAYER_BASE_SHA" == "7ce58ce8fda2b97ccfc7e6fe023c97d9aa3f8d52" ]]; then
    source_base=27c4827be8ab503b06c62fa5e39a68a711cae725
    git merge-base --is-ancestor "$source_base" HEAD
    LAYER_BASE_SHA="$source_base"
  fi
  args+=(--base-ref "$LAYER_BASE_SHA")
fi

exec python3 scripts/check_repository.py --root "$root" "${args[@]}"

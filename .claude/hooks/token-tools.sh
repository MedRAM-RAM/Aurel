#!/usr/bin/env bash
# Token-efficiency tooling. Fails open: never blocks a session or a command.
#   setup : SessionStart. Installs RTK (checksum-verified, pinned) and the Caveman plugin if missing.
#   hook  : PreToolUse(Bash). Rewrites the command through RTK. No-op if RTK is absent or a global hook exists.
RTK_VERSION=v1.4.0
export PATH="$HOME/.local/bin:$PATH"
case "$1" in
  setup)
    if ! command -v rtk >/dev/null 2>&1; then
      curl -fsSL "https://raw.githubusercontent.com/rtk-ai/rtk/$RTK_VERSION/install.sh" \
        | RTK_VERSION=$RTK_VERSION RTK_EDITION=oss sh >/dev/null 2>&1 \
        || echo "token-tools: RTK install failed (continuing without it)" >&2
    fi
    if command -v claude >/dev/null 2>&1 && ! claude plugin list 2>/dev/null | grep -q 'caveman@caveman'; then
      { claude plugin marketplace add JuliusBrussee/caveman && claude plugin install caveman@caveman; } >/dev/null 2>&1 \
        || echo "token-tools: Caveman plugin install failed (continuing without it)" >&2
    fi
    ;;
  hook)
    command -v rtk >/dev/null 2>&1 || exit 0
    grep -qs 'rtk hook claude' "$HOME/.claude/settings.json" && exit 0
    exec rtk hook claude
    ;;
esac
exit 0

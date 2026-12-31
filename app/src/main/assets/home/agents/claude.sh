#!/system/bin/sh
# Starts Claude Code: whatever ~/.local/bin/claude points to, which is where
# Claude Code's own installer and its updater keep it.
#
# Do not edit: the app rewrites this file on every install. Which agent a tab
# runs, and with what, is agent.sh's to say.
#
# The binary is musl and asks for a loader at /lib, which Android does not have,
# so the loader runs as a program. HARNESS_LOADER_PROGRAM names what it loads,
# and with it set every argument is Claude Code's and argv[0] passes through:
# Claude Code reads its own executable as the loader and runs that under a
# tool's name (`exec -a ugrep`, `rg`, `bfs`) or with its own flags, and each of
# those reaches Claude Code as it would on a system with the loader at /lib. On
# x86_64 the tracer goes in front: Android's seccomp allowlist covers only the
# *at syscalls bionic uses, and the binary calls the legacy ones where the ABI
# still has them. aarch64 never had them, so HARNESS_SHIM is empty there.

# A shell that starts this carries the wrapper's preload, which is bionic and
# cannot relocate against Claude Code's musl.
unset LD_PRELOAD

# The symlink rather than the file it names, so a session started after an
# update runs the update, and a version the updater removes is never named.
export HARNESS_LOADER_PROGRAM="$HOME/.local/bin/claude"

if [ -n "$HARNESS_SHIM" ]; then
    exec "$HARNESS_SHIM" "$HARNESS_LOADER" "$@"
fi
exec "$HARNESS_LOADER" "$@"

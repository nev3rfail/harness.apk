#!/system/bin/sh
# Starts Claude Code: whatever ~/.local/bin/claude points to, which is where
# Claude Code's own installer and its updater keep it.
#
# Do not edit: the app rewrites this file on every install. Which agent a tab
# runs, and with what, is agent.sh's to say.
#
# The binary is musl and asks for a loader at /lib, which Android does not have,
# so the loader runs as a program, with the binary as its first argument. On
# x86_64 the tracer goes in front: Android's seccomp allowlist covers only the
# *at syscalls bionic uses, and the binary calls the legacy ones where the ABI
# still has them. aarch64 never had them, so HARNESS_SHIM is empty there.
#
# Claude Code reads its own executable as the loader, and runs that under a
# tool's name (`exec -a ugrep`, `rg`, `bfs`) or with its own flags and no
# program in front. HARNESS_LOADER_PROGRAM names the program for those runs:
# the loader loads it and passes every argument and argv[0] through. Run by a
# path with that same program first, as here, the loader takes it as the
# program, so this invocation also suits a loader without that rule.

# A shell that starts this carries the wrapper's preload, which is bionic and
# cannot relocate against Claude Code's musl.
unset LD_PRELOAD

# The symlink rather than the file it names, so a session started after an
# update runs the update, and a version the updater removes is never named.
export HARNESS_LOADER_PROGRAM="$HOME/.local/bin/claude"

# Cross-session messaging binds a socket. Left to choose its own directory,
# Claude Code accepts one only if every directory above it is private or sticky
# and owned by the user or root, which nothing under /data/data is: /data/data
# itself is system's. Given a path, it checks only the socket's own directory.
# One socket per start, named for this script's pid, which no other running
# start shares; a file already at that path is a crashed start's, and goes.
# The directory is made private whoever made it.
sockets="${TMPDIR:-$HOME}/cc-socks"
mkdir -p "$sockets"
chmod 700 "$sockets"
socket="$sockets/$$.sock"
rm -f "$socket"

if [ -n "$HARNESS_SHIM" ]; then
    exec "$HARNESS_SHIM" "$HARNESS_LOADER" "$HARNESS_LOADER_PROGRAM" --messaging-socket-path "$socket" "$@"
fi
exec "$HARNESS_LOADER" "$HARNESS_LOADER_PROGRAM" --messaging-socket-path "$socket" "$@"

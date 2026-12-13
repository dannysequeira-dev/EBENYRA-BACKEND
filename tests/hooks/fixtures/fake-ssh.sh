#!/bin/sh
# Test double for ssh, used as GIT_SSH_COMMAND="sh <this file>". Git calls it as: <host> <remote command>.
#   FAKE_MODE=die   the connection is refused at once.
#   FAKE_IDLE=<s>   the "server" drops the session <s> seconds after it was opened, as an idle timeout does.
shift
if [ "${FAKE_MODE:-}" = die ]; then
  echo "fake-ssh: connection refused" >&2
  exit 255
fi
if [ -n "${FAKE_IDLE:-}" ]; then
  exec timeout "$FAKE_IDLE" sh -c "$*"
fi
exec sh -c "$*"

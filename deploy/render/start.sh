#!/bin/sh
# Render gives the database as DATABASE_URL=postgresql://user:password@host[:port]/db; Spring
# needs a JDBC URL plus separate credentials. Explicit DB_URL / DB_USERNAME / DB_PASSWORD win.
set -eu
if [ -n "${DATABASE_URL:-}" ] && [ -z "${DB_URL:-}" ]; then
  rest="${DATABASE_URL#*://}"          # user:password@host:port/db
  creds="${rest%%@*}"                  # user:password
  location="${rest#*@}"                # host:port/db
  export DB_URL="jdbc:postgresql://${location}"
  export DB_USERNAME="${DB_USERNAME:-${creds%%:*}}"
  export DB_PASSWORD="${DB_PASSWORD:-${creds#*:}}"
fi
exec java $JAVA_OPTS org.springframework.boot.loader.launch.JarLauncher

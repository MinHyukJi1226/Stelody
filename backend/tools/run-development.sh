#!/bin/sh
set -eu

backend_dir=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
repo_dir=$(dirname -- "$backend_dir")

# Load only the explicitly separate development file, never a production env file.
if [ -f "$backend_dir/.env.development.local" ]; then
  set -a
  . "$backend_dir/.env.development.local"
  set +a
fi

# Do not inherit Spring/DB overrides from a terminal used for production operations.
unset SPRING_APPLICATION_JSON SPRING_CONFIG_LOCATION SPRING_CONFIG_ADDITIONAL_LOCATION
unset SPRING_PROFILES_INCLUDE SPRING_PROFILES_ACTIVE
unset SPRING_DATASOURCE_URL SPRING_DATASOURCE_USERNAME SPRING_DATASOURCE_PASSWORD
unset SPRING_FLYWAY_URL SPRING_FLYWAY_USER SPRING_FLYWAY_PASSWORD
unset DB_URL DB_USERNAME DB_PASSWORD DB_MIGRATION_USERNAME DB_MIGRATION_PASSWORD DB_RUNTIME_ROLE
unset JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS

docker compose -f "$repo_dir/infra/development/compose.yml" up -d --wait
profiles=development
if [ -n "${GOOGLE_CLIENT_ID:-}" ] && [ -n "${GOOGLE_CLIENT_SECRET:-}" ]; then
  profiles=development,google
fi
cd "$backend_dir"
exec ./gradlew bootRun --args="--spring.profiles.active=$profiles"

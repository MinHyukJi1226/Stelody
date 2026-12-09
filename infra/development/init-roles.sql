-- Disposable loopback-only development credentials, never used in production.
CREATE ROLE stelody_migrator LOGIN PASSWORD 'development-only-migrator' NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT;
CREATE ROLE stelody_app LOGIN PASSWORD 'development-only-runtime' NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT;
CREATE ROLE stelody_collector LOGIN PASSWORD 'development-only-collector' NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT;
CREATE ROLE stelody_operator LOGIN PASSWORD 'development-only-operator' NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT;
GRANT CONNECT, CREATE ON DATABASE stelody_development TO stelody_migrator;
GRANT CONNECT ON DATABASE stelody_development TO stelody_app, stelody_collector, stelody_operator;

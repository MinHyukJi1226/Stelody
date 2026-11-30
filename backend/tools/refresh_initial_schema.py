#!/usr/bin/env python3
"""Explicit data-preserving update of the pre-release V1 function extension.

Never replays initial tables/seed data. Read-only unless --apply is specified.
"""
import argparse
import json
from pathlib import Path
import zlib
import uuid
import rebaseline as guard

MARKER = '-- Pre-release member-cover extension folded into the initial schema.\n'
SIGNATURE = 'app.publish_member_cover(uuid,timestamptz,jsonb,text,text,boolean,uuid,boolean)'


def checksum(text):
    value = 0
    for line in text.removeprefix('\ufeff').splitlines():
        value = zlib.crc32(line.encode('utf-8'), value)
    return value if value < 2**31 else value - 2**32


def source():
    text = (Path(__file__).resolve().parents[1] / 'src/main/resources/db/migration/V1__initial_schema.sql').read_text()
    if text.count(MARKER) != 1:
        raise guard.RebaselineError('Initial extension marker must be unique')
    original, extension = text.split(MARKER)
    return checksum(original), checksum(text), extension


def validate(rows, old, current):
    entries = [r for r in rows if r['version'] is not None]
    if len(entries) != 1 or any(r['version'] is None and (r['type'] != 'SCHEMA' or not r['success']) for r in rows):
        raise guard.RebaselineError('Requires exactly the known V1 history; later/failed histories are rejected')
    row = entries[0]
    if row['version'] != '1' or not row['success'] or row['script'] != 'V1__initial_schema.sql':
        raise guard.RebaselineError('Requires the known V1 history')
    if row['type'] == 'BASELINE':
        if row['description'] != guard.DESCRIPTION or row['checksum'] is not None:
            raise guard.RebaselineError('Unknown baseline history')
    elif row['type'] != 'SQL' or row['checksum'] not in (old, current):
        raise guard.RebaselineError('Initial checksum does not match either verified revision')
    return row


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--database', required=True)
    parser.add_argument('--runtime-role', required=True)
    parser.add_argument('--apply', action='store_true')
    parser.add_argument('--services-stopped', action='store_true')
    parser.add_argument('--backup-reference')
    parser.add_argument('--history-backup', type=Path)
    args = parser.parse_args()
    old, current, extension = source()
    info = guard.inspect(args.database)
    row = validate(info['history'], old, current)
    existing = json.loads(guard.sql("SELECT COALESCE((SELECT to_jsonb(p) FROM pg_proc p WHERE p.oid=to_regprocedure("+guard.literal(SIGNATURE)+")),'null'::jsonb);"))
    expected_body = extension.split('AS $$', 1)[1].split('$$;', 1)[0]
    if existing is not None and (existing['prosrc'] != expected_body or not existing['prosecdef'] or existing['proconfig'] != ['search_path=pg_catalog']):
        raise guard.RebaselineError('Existing function differs from the verified extension')
    if existing is not None:
        owner_oid = int(guard.sql('SELECT current_user::regrole::oid;'))
        permitted = guard.sql("SELECT NOT has_function_privilege("+guard.literal(args.runtime_role)+","+guard.literal(SIGNATURE)+",'EXECUTE') AND NOT EXISTS(SELECT 1 FROM pg_proc p,LATERAL aclexplode(COALESCE(p.proacl,acldefault('f',p.proowner))) a WHERE p.oid=to_regprocedure("+guard.literal(SIGNATURE)+") AND a.grantee=0 AND a.privilege_type='EXECUTE') AND CASE WHEN EXISTS(SELECT 1 FROM pg_roles WHERE rolname='stelody_collector') THEN has_function_privilege('stelody_collector',"+guard.literal(SIGNATURE)+",'EXECUTE') ELSE true END;")
        if int(existing['proowner']) != owner_oid or int(existing['prorettype']) != 2950 or permitted != 't':
            raise guard.RebaselineError('Existing function owner, return type or execution grants differ')
    applied = existing is not None and (row['type'] == 'BASELINE' or row['checksum'] == current)
    if applied:
        print(json.dumps({'status': 'CURRENT_INITIAL_SCHEMA', 'changed': False}))
        return
    if not args.apply:
        print(json.dumps({'status': 'CURRENT_INITIAL_SCHEMA' if applied else 'READY_TO_REFRESH_INITIAL_SCHEMA', 'changed': False}))
        return
    if not args.services_stopped or not args.backup_reference or args.history_backup is None:
        raise guard.RebaselineError('Apply requires stopped services, verified backup and a new private history backup')
    guard.write_history(args.history_backup, info, args.backup_reference)
    before = guard.literal(json.dumps(info['history']))
    # Both snapshots are checked again under the same locks as the DDL/history update.
    statement = """BEGIN;
    SET LOCAL lock_timeout='5s'; SET LOCAL statement_timeout='30s';
    SET LOCAL standard_conforming_strings=on;
    SELECT pg_advisory_xact_lock(20261125,1);
    DO $refresh$ DECLARE t record; BEGIN
      IF current_database()<>%s OR current_user<>%s THEN RAISE EXCEPTION 'WRONG_DATABASE'; END IF;
      IF EXISTS(SELECT 1 FROM pg_stat_activity WHERE datname=current_database() AND pid<>pg_backend_pid()
        AND usename IN (%s,'stelody_collector')) THEN RAISE EXCEPTION 'SERVICES_MUST_BE_STOPPED'; END IF;
      FOR t IN SELECT n.nspname,c.relname FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
        WHERE n.nspname IN ('app','session') AND c.relkind IN ('r','p') ORDER BY 1,2
      LOOP EXECUTE format('LOCK TABLE %%I.%%I IN SHARE ROW EXCLUSIVE MODE',t.nspname,t.relname); END LOOP;
      LOCK TABLE app.flyway_schema_history IN ACCESS EXCLUSIVE MODE;
      IF (SELECT COALESCE(jsonb_agg(to_jsonb(h) ORDER BY installed_rank),'[]'::jsonb) FROM app.flyway_schema_history h)
          IS DISTINCT FROM %s::jsonb THEN RAISE EXCEPTION 'HISTORY_CHANGED'; END IF;
      IF COALESCE((SELECT to_jsonb(p) FROM pg_proc p WHERE p.oid=to_regprocedure(%s)),'null'::jsonb)
          IS DISTINCT FROM %s::jsonb THEN RAISE EXCEPTION 'FUNCTION_CHANGED'; END IF;
    END $refresh$;
    %s
    UPDATE app.flyway_schema_history SET checksum=%s WHERE version='1' AND type='SQL';
    COMMIT;""" % (guard.literal(info['database']), guard.literal(info['owner']), guard.literal(args.runtime_role), before,
                 guard.literal(SIGNATURE), guard.literal(json.dumps(existing)),
                 extension if existing is None else '', current)
    delimiter = '$initial_' + uuid.uuid4().hex + '$'
    statement = statement.replace('$refresh$', delimiter)
    if statement.count(delimiter) != 2:
        raise guard.RebaselineError('Cannot delimit transaction safely')
    guard.sql(statement)
    print(json.dumps({'status': 'INITIAL_SCHEMA_REFRESHED', 'changed': not applied, 'version': 1}))


if __name__ == '__main__':
    try:
        main()
    except guard.RebaselineError as error:
        raise SystemExit('INITIAL_SCHEMA_REFRESH_FAILED: '+str(error))
    except (OSError, ValueError, KeyError, TypeError):
        raise SystemExit('INITIAL_SCHEMA_REFRESH_FAILED: invalid local inputs; keep services stopped')

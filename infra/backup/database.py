#!/usr/bin/env python3
"""PostgreSQL 17 backup/isolated restore. Connection details use libpq environment only."""
import argparse
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone
import fcntl
import hashlib
import json
import os
import re
from pathlib import Path
import shutil
import stat
import subprocess
import sys
import tempfile
import uuid

MAX_AGE = timedelta(days=7)
SUPPORTED_SCHEMA_VERSIONS = (19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35)
SQUASHED_SCHEMA_GENERATION = 'squashed-v1'
SQUASHED_SCHEMA_VERSION = 2
SQUASHED_SCHEMA_VERSIONS = (1, 2)
REVIEW_CACHE_DUMP = 'sql-review-cache-omitted-v1'
REVIEW_CACHE_COLUMNS = {'source_title', 'source_published_at', 'source_thumbnail_url', 'source_duration_seconds'}
EXCLUDED_DATA = (
    'session.spring_session', 'session.spring_session_attributes',
    'app.youtube_connection', 'app.youtube_authorization',
    'app.youtube_export', 'app.youtube_export_item', 'app.account_reauthentication',
    'app.view_snapshot', 'app.daily_video_view', 'app.published_video_view',
    'app.collection_run', 'app.collection_target', 'app.discovery_run',
    'app.collection_retry_request',
)
BASE = Path(__file__).resolve().parent


class OperationError(Exception):
    pass


def policy_version(version, generation=None):
    if generation == SQUASHED_SCHEMA_GENERATION and type(version) is int and version in SQUASHED_SCHEMA_VERSIONS:
        return 35
    if generation is None and type(version) is int and version in SUPPORTED_SCHEMA_VERSIONS:
        return version
    raise OperationError('Unsupported backup format/schema generation')


def excluded_data(version, generation=None):
    version = policy_version(int(version), generation)
    return (EXCLUDED_DATA + (('app.persistent_login',) if int(version) >= 25 else ())
            + (('app.withdrawal_result',) if int(version) >= 26 else ())
            + (('app.view_milestone_state', 'app.view_milestone_event',
                'app.view_milestone_control') if int(version) >= 29 else ())
            + (('app.youtube_public_schedule',) if int(version) >= 30 else ()))


def now():
    return datetime.now(timezone.utc)


def instant(value):
    result = datetime.fromisoformat(value)
    if result.tzinfo is None:
        raise OperationError('Timestamp must include timezone')
    return result


def run(command, *, input_text=None, log=None, pass_fds=()):
    result = subprocess.run(command, input=input_text, text=True, capture_output=True, check=False,
                            pass_fds=pass_fds)
    if log is not None:
        log.write_text(result.stderr, encoding='utf-8')
        log.chmod(0o600)
    if result.returncode:
        # PostgreSQL errors can contain row data or connection information.
        raise OperationError(f'{command[0]} failed' + (f'; private log: {log}' if log else ''))
    return result.stdout.strip()


def sql(statement, log=None):
    return run(['psql', '-X', '--no-password', '-v', 'ON_ERROR_STOP=1', '-At'],
               input_text=statement, log=log)


def database_info():
    value = json.loads(sql("""SELECT json_build_object(
        'database',current_database(),'user',current_user,
        'serverVersion',current_setting('server_version_num')::int,
        'owners',(SELECT json_agg(DISTINCT pg_get_userbyid(nspowner))
                  FROM pg_namespace WHERE nspname IN ('app','session')));"""))
    if not 170000 <= value['serverVersion'] < 180000:
        raise OperationError('This procedure requires PostgreSQL 17')
    return value


def private_directory(path):
    if path.is_symlink():
        raise OperationError('Directory must not be a symlink')
    path.mkdir(mode=0o700, parents=True, exist_ok=True)
    if path.stat().st_mode & 0o077:
        raise OperationError('Directory permissions must be 700')


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


@contextmanager
def backup_lock(root):
    # Keep this inode permanently: unlinking a lock file can create independent locks.
    descriptor = os.open(root / '.backup.lock', os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600)
    try:
        info = os.fstat(descriptor)
        if not stat.S_ISREG(info.st_mode) or info.st_mode & 0o077:
            raise OperationError('Backup lock must be a private regular file (600)')
        try:
            fcntl.flock(descriptor, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            yield None
        else:
            # Closing (rather than explicitly unlocking) keeps an inherited child lock
            # alive if Python is killed while pg_dump or pg_restore is still running.
            yield descriptor
    finally:
        os.close(descriptor)


def backup(root):
    private_directory(root)
    with backup_lock(root) as descriptor:
        if descriptor is None:
            raise OperationError('Another backup or expiry cleanup is running')
        create_backup(root, descriptor)


def filter_review_cache(lines, output):
    """Filter PostgreSQL COPY text before writing it; never touch production rows."""
    positions = None
    seen = False
    for line in lines:
        if positions is None and line.startswith('COPY app.review_item '):
            match = re.fullmatch(r'COPY app\.review_item \(([^\n]+)\) FROM stdin;\n', line)
            if not match or seen:
                raise OperationError('Unexpected review COPY layout')
            columns = match[1].split(', ')
            if not REVIEW_CACHE_COLUMNS.issubset(columns):
                raise OperationError('Missing review cache columns')
            positions = (len(columns), [columns.index(column) for column in REVIEW_CACHE_COLUMNS])
            seen = True
        elif positions is not None:
            if line == '\\.\n':
                positions = None
            else:
                fields = line.removesuffix('\n').split('\t')
                if len(fields) != positions[0]:
                    raise OperationError('Unexpected review COPY row')
                for index in positions[1]:
                    fields[index] = '\\N'
                line = '\t'.join(fields) + '\n'
        output.write(line)
    if positions is not None or not seen:
        raise OperationError('Incomplete review COPY data')


def write_dump(command, path, descriptor):
    log = path.parent / 'dump.log'
    with log.open('w') as errors, path.open('w', encoding='utf-8', newline='') as output:
        log.chmod(0o600)
        path.chmod(0o600)
        process = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=errors,
                                   text=True, encoding='utf-8', pass_fds=(descriptor,))
        try:
            filter_review_cache(process.stdout, output)
            if process.wait() != 0:
                raise OperationError('pg_dump failed; inspect private dump log')
        finally:
            if process.poll() is None:
                process.kill()
            process.wait()
            process.stdout.close()


def create_backup(root, descriptor):
    info = database_info()
    if info['owners'] != [info['user']]:
        raise OperationError('Connect as the app/session schema owner')
    version = sql("SELECT max(version::int) FROM app.flyway_schema_history WHERE success;")
    generation = None
    if version in tuple(str(value) for value in SQUASHED_SCHEMA_VERSIONS):
        # Reject former pre-squash V1/V2 and any unknown migration lineage.
        extra = "" if version == '1' else """ AND EXISTS (
            SELECT 1 FROM app.flyway_schema_history WHERE version='2' AND success
            AND type='SQL' AND script='V2__automatic_search_visibility.sql')"""
        if sql("""SELECT count(*) FROM app.flyway_schema_history WHERE success AND version='1'
            AND ((type='SQL' AND script='V1__initial_schema.sql') OR
                 (type='BASELINE' AND description='Stelody squashed V1 (legacy V35)'))
            AND (SELECT count(*) FROM app.flyway_schema_history WHERE version IS NOT NULL)=""" + version + extra + ';') != '1':
            raise OperationError('Unsupported database schema generation')
        generation = SQUASHED_SCHEMA_GENERATION
    elif version not in tuple(str(value) for value in SUPPORTED_SCHEMA_VERSIONS):
        raise OperationError('Unsupported database schema; validated versions: ' +
                             ', '.join(f'V{value}' for value in SUPPORTED_SCHEMA_VERSIONS))
    # Review cache is filtered from the dump stream, not changed in production.
    created = now()
    expires = created + MAX_AGE
    source_expiry = sql("""SELECT min(expires_at)::text FROM (
        SELECT source_observed_at+INTERVAL '30 days' AS expires_at FROM app.video
            WHERE source_observed_at IS NOT NULL AND
                (source_title<>'' OR source_published_at IS NOT NULL OR source_thumbnail_url IS NOT NULL OR source_duration_seconds IS NOT NULL)
        UNION ALL SELECT source_expires_at FROM app.special_event_review WHERE evidence<>'[]'::jsonb
    ) sources;""")
    if source_expiry:
        expires = min(expires, instant(source_expiry))
    if expires <= created:
        raise OperationError('Clean up expired source metadata before backup')
    staging = Path(tempfile.mkdtemp(prefix='.partial-', dir=root))
    destination = root / ('stelody-' + created.strftime('%Y%m%dT%H%M%S%fZ'))
    try:
        # Persist retention before any user data can be written, including when
        # source metadata requires a shorter lifetime than seven days.
        retention = staging / 'retention.json'
        retention.write_text(json.dumps({'format': 1, 'createdAt': created.isoformat(),
                                         'expiresAt': expires.isoformat()}) + '\n')
        retention.chmod(0o600)
        with retention.open('rb') as stream:
            os.fsync(stream.fileno())
        directory_descriptor = os.open(staging, os.O_RDONLY | os.O_DIRECTORY)
        try:
            os.fsync(directory_descriptor)
        finally:
            os.close(directory_descriptor)
        dump = staging / 'database.dump'
        command = ['pg_dump', '--no-password', '--format=plain', '--schema=app', '--schema=session',
                   '--extension=pg_trgm', '--no-owner']
        command += ['--exclude-table-data=' + table for table in excluded_data(version, generation)]
        write_dump(command, dump, descriptor)
        dump.chmod(0o600)
        manifest = {'format': 1, 'createdAt': created.isoformat(), 'expiresAt': expires.isoformat(), 'schemaVersion': int(version),
                    'schemaOwner': info['user'], 'sourceDatabase': info['database'],
                    'sha256': digest(dump), 'excludedData': list(excluded_data(version, generation)),
                    'dumpFormat': REVIEW_CACHE_DUMP}
        if generation is not None:
            manifest['schemaGeneration'] = generation
        (staging / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
        (staging / 'manifest.json').chmod(0o600)
        staging.rename(destination)
    except BaseException:
        shutil.rmtree(staging)
        raise
    print(json.dumps({'backup': str(destination), 'expiresAt': expires.isoformat(),
                      'registeredReviewSourcesCleared': 0, 'reviewSourceCacheOmitted': True}))


def validate_archive(directory):
    if directory.is_symlink() or not directory.is_dir():
        raise OperationError('Backup must be a real directory')
    if directory.stat().st_mode & 0o077:
        raise OperationError('Backup directory must be private (700)')
    for name in ('manifest.json', 'database.dump'):
        path = directory / name
        if path.is_symlink() or not path.is_file():
            raise OperationError('Missing or unsafe backup file')
        if path.stat().st_mode & 0o077:
            raise OperationError('Backup files must be private (600)')
    metadata = json.loads((directory / 'manifest.json').read_text())
    if metadata.get('format') != 1:
        raise OperationError('Unsupported backup format/schema')
    if metadata.get('dumpFormat') not in (None, REVIEW_CACHE_DUMP):
        raise OperationError('Unsupported database dump format')
    policy_version(metadata.get('schemaVersion'), metadata.get('schemaGeneration'))
    if metadata.get('excludedData') != list(excluded_data(metadata['schemaVersion'], metadata.get('schemaGeneration'))):
        raise OperationError('Backup exclusion policy does not match')
    age = now() - instant(metadata['createdAt'])
    expiry = instant(metadata['expiresAt'])
    created = instant(metadata['createdAt'])
    if expiry > created + MAX_AGE or expiry <= created:
        raise OperationError('Invalid backup expiry')
    if age < timedelta(0) or age >= MAX_AGE or now() >= expiry:
        raise OperationError('Backup is expired or has a future timestamp')
    if digest(directory / 'database.dump') != metadata['sha256']:
        raise OperationError('Backup checksum mismatch')
    return metadata


def withdrawal_ids(path, restored_at, backup_created_at):
    if path.is_symlink() or path.stat().st_mode & 0o077:
        raise OperationError('Withdrawal reconciliation file must be private (600)')
    data = json.loads(path.read_text())
    stopped = instant(data['servicesStoppedAt'])
    verified = instant(data['verifiedThrough'])
    if (data.get('complete') is not True or not backup_created_at <= stopped <= verified <= restored_at
            or restored_at - stopped > timedelta(minutes=30)):
        raise OperationError('Confirm stopped services and complete withdrawals through that time (within 30 minutes)')
    return sorted({str(uuid.UUID(value)) for value in data['withdrawnUserIds']})


def restore(directory, target, reconciliations):
    started = now()
    metadata = validate_archive(directory)
    withdrawn = withdrawal_ids(reconciliations, started, instant(metadata['createdAt']))
    info = database_info()
    if info['database'] != target or info['database'] == metadata['sourceDatabase']:
        raise OperationError('Restore only to the explicitly named, different database')
    if info['user'] != metadata['schemaOwner']:
        raise OperationError('Target schema owner role must match the backup')
    if sql("""SELECT count(*) FROM pg_namespace WHERE nspname IN ('app','session');""") != '0':
        raise OperationError('Restore target already contains app/session schemas')
    if sql("""SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
               WHERE n.nspname NOT LIKE 'pg_%' AND n.nspname<>'information_schema'
                 AND c.relkind IN ('r','p','v','m','S','f');""") != '0':
        raise OperationError('Restore target must be empty')
    # No --clean, --create, --disable-triggers, or --no-acl: existing data is never overwritten,
    # and PUBLIC revocations plus runtime/collector permissions must survive restoration.
    temporary = Path(tempfile.mkdtemp(prefix='stelody-restore-'))
    try:
        log = temporary / 'restore.log'
        if metadata.get('dumpFormat') == REVIEW_CACHE_DUMP:
            run(['psql', '-X', '--no-password', '-v', 'ON_ERROR_STOP=1', '--single-transaction',
                 '--dbname=' + target, '--file=' + str(directory / 'database.dump')], log=log)
        else:
            run(['pg_restore', '--no-password', '--exit-on-error', '--single-transaction',
                 '--no-owner', '--dbname=' + target, str(directory / 'database.dump')], log=log)
        sanitation = (BASE / 'restore-sanitize.sql').read_text()
        if metadata.get('dumpFormat') == REVIEW_CACHE_DUMP:
            start = sanitation.index('UPDATE app.review_item')
            end = sanitation.index('UPDATE app.special_event_review', start)
            # Missing cache must not erase the restored administrator decision.
            sanitation = sanitation[:start] + sanitation[end:]
        if policy_version(metadata['schemaVersion'], metadata.get('schemaGeneration')) >= 28:
            # These receipts are durable deduplication records, not ephemeral sessions.
            # A snapshot cannot contain an artist without its completed receipt transaction.
            sanitation = sanitation.replace('COMMIT;', """
UPDATE app.artist_registration_request SET status='EXPIRED',artist_id=NULL,error_code=NULL,
    error_status=NULL,finished_at=NULL WHERE expires_at<=clock_timestamp();
UPDATE app.artist_registration_request SET status='FAILED',error_code='ARTIST_REGISTRATION_INTERRUPTED',
    error_status=503,finished_at=clock_timestamp() WHERE status='PROCESSING';
COMMIT;""")
        deletions = '\n'.join(
            "UPDATE app.catalog_audit SET target_id=gen_random_uuid() "
            f"WHERE target_type='ACCOUNT_ROLE' AND target_id='{value}'::uuid;\n"
            f"DELETE FROM app.app_user WHERE id='{value}'::uuid;" for value in withdrawn)
        # One transaction covers sanitation and deletion replay. Keep all services stopped.
        sanitation = sanitation.replace('COMMIT;', deletions + '\nCOMMIT;')
        sql(sanitation, log)
        for table in excluded_data(metadata['schemaVersion'], metadata.get('schemaGeneration')):
            if sql('SELECT count(*) FROM ' + table + ';') != '0':
                raise OperationError('Ephemeral data unexpectedly restored')
        if withdrawn:
            remaining = sql("SELECT count(*) FROM app.app_user WHERE id IN (" +
                            ','.join("'%s'::uuid" % value for value in withdrawn) + ');')
            if remaining != '0':
                raise OperationError('Withdrawn account unexpectedly restored')
    except BaseException:
        # Keep private diagnostics after failed restoration; the target stays offline.
        raise
    else:
        shutil.rmtree(temporary)
    print(json.dumps({'restored': target, 'sanitized': True, 'withdrawalsReconciled': len(withdrawn),
                      'readyForPublicTraffic': False}))


def prune_unlocked(root):
    removed = 0
    for directory in root.glob('stelody-*'):
        if directory.is_symlink() or not directory.is_dir():
            continue
        manifest = directory / 'manifest.json'
        if manifest.is_symlink() or not manifest.is_file():
            continue
        metadata = json.loads(manifest.read_text())
        if metadata.get('format') == 1 and now() >= min(instant(metadata['createdAt']) + MAX_AGE, instant(metadata['expiresAt'])):
            shutil.rmtree(directory)
            removed += 1
    partial_removed = 0
    for directory in root.glob('.partial-*'):
        if directory.is_symlink() or not directory.is_dir():
            continue
        # Legacy staging folders have no retention record. Their directory mtime
        # provides a conservative fallback, also used for interrupted record writes.
        expiry = datetime.fromtimestamp(directory.stat().st_mtime, timezone.utc) + MAX_AGE
        retention = directory / 'retention.json'
        if not retention.is_symlink() and retention.is_file():
            try:
                metadata = json.loads(retention.read_text())
                if metadata.get('format') == 1:
                    expiry = min(expiry, instant(metadata['createdAt']) + MAX_AGE,
                                 instant(metadata['expiresAt']))
            except (ValueError, KeyError, TypeError, OperationError):
                pass
        if now() >= expiry:
            shutil.rmtree(directory)
            partial_removed += 1
    print(json.dumps({'expiredBackupsRemoved': removed, 'expiredPartialBackupsRemoved': partial_removed,
                      'skippedActiveBackup': False}))


def prune(root):
    private_directory(root)
    with backup_lock(root) as descriptor:
        if descriptor is None:
            print(json.dumps({'expiredBackupsRemoved': 0, 'expiredPartialBackupsRemoved': 0,
                              'skippedActiveBackup': True}))
            return
        prune_unlocked(root)


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    save = commands.add_parser('backup')
    save.add_argument('--directory', type=Path, required=True)
    recover = commands.add_parser('restore')
    recover.add_argument('--backup', type=Path, required=True)
    recover.add_argument('--target', required=True)
    recover.add_argument('--withdrawals', type=Path, required=True)
    expire = commands.add_parser('prune')
    expire.add_argument('--directory', type=Path, required=True)
    args = parser.parse_args()
    try:
        if args.command == 'backup':
            backup(args.directory)
        elif args.command == 'restore':
            restore(args.backup, args.target, args.withdrawals)
        else:
            prune(args.directory)
    except OperationError as error:
        print(str(error), file=sys.stderr)
        return 1
    except (ValueError, KeyError, TypeError, OSError, json.JSONDecodeError):
        # Even malformed input/errors may contain credentials. Never emit their raw values.
        print('Operation failed. Check connection, permissions, backup age/integrity, empty target, and reconciliation.', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())

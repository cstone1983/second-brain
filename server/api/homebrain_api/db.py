"""Database access. Every write runs in a transaction that first sets homebrain.actor, so the
history trigger records who made the change."""
import logging
import os
import glob
from contextlib import contextmanager

import psycopg
from psycopg.rows import dict_row
from psycopg_pool import ConnectionPool

from .config import settings

log = logging.getLogger("homebrain.db")
_pool = None


def pool():
    global _pool
    if _pool is None:
        _pool = ConnectionPool(settings.database_url, min_size=1, max_size=10, open=True,
                               kwargs={"row_factory": dict_row, "autocommit": False})
    return _pool


def close_pool():
    global _pool
    try:
        if _pool is not None:
            _pool.close()
    except Exception:
        log.exception("closing pool")
    _pool = None


@contextmanager
def tx(actor="system"):
    """A transaction with homebrain.actor set. Commits on success, rolls back on error."""
    with pool().connection() as conn:
        with conn.transaction():
            with conn.cursor() as cur:
                cur.execute("SELECT set_config('homebrain.actor', %s, true)", (actor or "system",))
                yield cur


@contextmanager
def read():
    with pool().connection() as conn:
        with conn.transaction():
            with conn.cursor() as cur:
                yield cur


def migrate():
    """Apply server/db/migrations/*.sql in name order, once each. Returns names applied."""
    applied = []
    files = sorted(glob.glob(os.path.join(settings.migrations_dir, "*.sql")))
    with psycopg.connect(settings.database_url, autocommit=True) as conn:
        conn.execute("SELECT pg_advisory_lock(424242)")
        try:
            conn.execute("CREATE TABLE IF NOT EXISTS schema_migrations ("
                         "name text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now())")
            done = {r[0] for r in conn.execute("SELECT name FROM schema_migrations").fetchall()}
            for path in files:
                name = os.path.basename(path)
                if name in done:
                    continue
                sql = open(path, encoding="utf-8").read()
                with conn.transaction():
                    conn.execute(sql)
                    conn.execute("INSERT INTO schema_migrations (name) VALUES (%s)", (name,))
                applied.append(name)
                log.info("applied migration %s", name)
        finally:
            conn.execute("SELECT pg_advisory_unlock(424242)")
    return applied

"""Test set-up. Needs a throwaway Postgres 16 database:

    HOMEBRAIN_TEST_DATABASE_URL=postgresql://postgres@localhost:55432/hb_test pytest server/tests

The database is wiped (schema dropped and re-created) at the start of the run. Tokens are signed
with a key made up for the run, standing in for Authentik's.
"""
import os
import sys
import time
import uuid

import jwt
import psycopg
import pytest
from cryptography.hazmat.primitives.asymmetric import rsa

DB = os.environ.get("HOMEBRAIN_TEST_DATABASE_URL", "postgresql://postgres@/hb_test?host=/tmp/hbpg&port=55432")
ISSUER = "https://auth.example.test/application/o/homebrain/"
os.environ.update({
    "HOMEBRAIN_DATABASE_URL": DB,
    "HOMEBRAIN_OIDC_ISSUERS": ISSUER + ",https://auth.example.test/application/o/homebrain-machines/",
    "HOMEBRAIN_OIDC_AUDIENCES": "hb-app,hb-machines",
    "HOMEBRAIN_ACTORS": "chris=chris,hb-claude=claude,hb-review=claude-review,hb-n8n=n8n,hb-autopilot=autopilot",
    "HOMEBRAIN_FILES_DIR": os.environ.get("HOMEBRAIN_TEST_FILES_DIR", "/tmp/hb-test-files"),
})
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "api"))

KEY = rsa.generate_private_key(public_exponent=65537, key_size=2048)


def token(username="chris", aud="hb-app", iss=ISSUER, exp_in=300, key=KEY):
    now = int(time.time())
    return jwt.encode({"iss": iss, "aud": aud, "sub": "x-" + username, "preferred_username": username,
                       "iat": now, "exp": now + exp_in}, key, algorithm="RS256", headers={"kid": "test"})


def wipe():
    with psycopg.connect(DB, autocommit=True) as c:
        c.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public;")


@pytest.fixture(scope="session")
def app():
    wipe()
    from homebrain_api import auth
    from homebrain_api.main import app as fastapi_app
    auth.keys.override = lambda tok: KEY.public_key()
    return fastapi_app


@pytest.fixture(scope="session")
def client(app):
    from fastapi.testclient import TestClient
    with TestClient(app, raise_server_exceptions=False) as c:
        yield c


class As:
    def __init__(self, client, username):
        self.c = client
        self.h = {"authorization": "Bearer " + token(username, aud="hb-app" if username == "chris" else "hb-machines")}

    def get(self, path, **kw):
        return self.c.get(path, headers=self.h, **kw)

    def post(self, path, json=None, **kw):
        return self.c.post(path, headers=self.h, json=json if json is not None else {}, **kw)

    def patch(self, path, json=None):
        return self.c.patch(path, headers=self.h, json=json or {})


@pytest.fixture(scope="session")
def chris(client):
    return As(client, "chris")


@pytest.fixture(scope="session")
def claude(client):
    return As(client, "hb-claude")


@pytest.fixture(scope="session")
def review(client):
    return As(client, "hb-review")


@pytest.fixture(scope="session")
def autopilot(client):
    return As(client, "hb-autopilot")


@pytest.fixture(scope="session")
def n8n(client):
    return As(client, "hb-n8n")


@pytest.fixture
def uid():
    return lambda: str(uuid.uuid4())

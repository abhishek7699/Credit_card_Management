"""Tests for scripts/dev-auth-mock.py: the dev login must require the role's password.

Run: python3 -m unittest scripts/test_dev_auth_mock.py   (needs the `cryptography` package)
"""
import http.server
import importlib.util
import json
import pathlib
import threading
import unittest
import urllib.error
import urllib.request

_spec = importlib.util.spec_from_file_location(
    "dev_auth_mock", pathlib.Path(__file__).with_name("dev-auth-mock.py"))
mock = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(mock)

# Throwaway values for this test only; the real ones live in .env.
PASSWORDS = {var: f"pw-for-{var}" for var in mock.PASSWORD_ENV_VARS.values()}


class LoginTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        mock.Handler.credentials = mock.load_credentials(PASSWORDS)
        cls.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), mock.Handler)
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()
        cls.base = f"http://127.0.0.1:{cls.server.server_address[1]}"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()

    def login(self, body):
        request = urllib.request.Request(
            f"{self.base}/dev/login", data=json.dumps(body).encode(), method="POST")
        try:
            with urllib.request.urlopen(request) as response:
                return response.status, json.load(response)
        except urllib.error.HTTPError as error:
            return error.code, json.load(error)

    def test_correct_password_returns_a_token(self):
        status, body = self.login({"role": "FRONT_DESK", "password": PASSWORDS["DEMO_FRONT_DESK_PASSWORD"]})
        self.assertEqual(status, 200)
        self.assertEqual(body["token"].count("."), 2)

    def test_wrong_password_is_401(self):
        status, body = self.login({"role": "ADMIN", "password": "wrong"})
        self.assertEqual(status, 401)
        self.assertNotIn("token", body)

    def test_missing_or_non_string_password_is_401(self):
        self.assertEqual(self.login({"role": "ADMIN"})[0], 401)
        self.assertEqual(self.login({"role": "ADMIN", "password": 1234})[0], 401)
        self.assertEqual(self.login({"role": "ADMIN", "password": ""})[0], 401)

    def test_another_roles_password_is_401(self):
        status, _ = self.login({"role": "ADMIN", "password": PASSWORDS["DEMO_HOUSEKEEPING_PASSWORD"]})
        self.assertEqual(status, 401)

    def test_unknown_role_is_400(self):
        status, _ = self.login({"role": "ROOT", "password": "x"})
        self.assertEqual(status, 400)


class CredentialsTest(unittest.TestCase):
    def test_refuses_to_start_when_a_password_is_missing(self):
        partial = dict(PASSWORDS)
        del partial["DEMO_ADMIN_PASSWORD"]
        with self.assertRaises(SystemExit) as raised:
            mock.load_credentials(partial)
        self.assertIn("DEMO_ADMIN_PASSWORD", str(raised.exception))

    def test_refuses_an_empty_password(self):
        with self.assertRaises(SystemExit):
            mock.load_credentials({**PASSWORDS, "DEMO_ADMIN_PASSWORD": ""})

    def test_only_a_hash_is_kept(self):
        credentials = mock.load_credentials(PASSWORDS)
        for role, var in mock.PASSWORD_ENV_VARS.items():
            self.assertNotIn(PASSWORDS[var].encode(), b"".join(credentials[role]))


if __name__ == "__main__":
    unittest.main()

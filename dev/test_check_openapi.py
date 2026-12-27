import json
import importlib.util
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("openapi_contract", Path(__file__).with_name("check-openapi.py"))
check_openapi = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check_openapi)


def document(paths, security=None):
    return {
        "openapi": "3.1.0",
        "paths": paths,
        "security": [{"oidc": []}] if security is None else security,
        "components": {
            "schemas": {"View": {"type": "object"}},
            "securitySchemes": {"oidc": {"type": "http", "scheme": "bearer"}},
        },
    }


class OpenApiTest(unittest.TestCase):
    def run_check(self, current, baseline=None):
        with tempfile.TemporaryDirectory() as directory:
            current_path = Path(directory) / "current.json"
            current_path.write_text(json.dumps(current))
            arguments = [str(current_path)]
            if baseline is not None:
                baseline_path = Path(directory) / "baseline.json"
                baseline_path.write_text(json.dumps(baseline))
                arguments.extend(["--baseline", str(baseline_path)])
            with patch("sys.argv", ["check-openapi.py"] + arguments):
                check_openapi.main()

    def test_rejects_removed_operation(self):
        old = {"get": {"responses": {"200": {}}}}
        with self.assertRaises(SystemExit):
            self.run_check(document({"/api/v1/new": old}),
                           document({"/api/v1/old": old}))

    def test_rejects_removed_response(self):
        old = {"get": {"responses": {"200": {}, "409": {}}}}
        with self.assertRaises(SystemExit):
            self.run_check(document({"/api/v1/item": {"get": {"responses": {"200": {}}}}}),
                           document({"/api/v1/item": old}))

    def test_rejects_removed_parameter(self):
        old = {"get": {"parameters": [{"name": "cursor", "in": "query"}], "responses": {"200": {}}}}
        with self.assertRaises(SystemExit):
            self.run_check(document({"/api/v1/item": {"get": {"responses": {"200": {}}}}}),
                           document({"/api/v1/item": old}))

    def test_requires_authentication_on_protected_operations(self):
        with self.assertRaises(SystemExit):
            self.run_check(document({"/api/v1/item": {"get": {"responses": {"200": {}}}}}, security=[]))

    def test_accepts_public_operations_and_protected_operations(self):
        paths = {
            "/api/v1/health": {"get": {"security": [], "responses": {"200": {}}}},
            "/api/v1/item": {"get": {"responses": {"200": {}}}},
        }
        self.run_check(document(paths))


if __name__ == "__main__":
    unittest.main()

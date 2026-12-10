"""Pruebas de la limpieza y validacion de valores de deploy-backend.py. No abre conexiones.

Uso: python3 scripts/test_deploy_backend.py
"""
import importlib.util
from pathlib import Path
import unittest
from unittest import mock

# El nombre del script lleva guion: no se puede usar "import".
spec = importlib.util.spec_from_file_location(
    "deploy_backend", Path(__file__).with_name("deploy-backend.py"))
deploy_backend = importlib.util.module_from_spec(spec)
spec.loader.exec_module(deploy_backend)

NAMES = ["DB_HOST", "DB_USERNAME", "DB_PASSWORD", "JWT_SECRET", "AZURE_TENANT_ID",
         "AZURE_CLIENT_ID", "AZURE_CLIENT_SECRET", "AZURE_ADMIN_GROUP_ID",
         "MAIL_USERNAME", "MAIL_PASSWORD",
         "RABBITMQ_HOST", "RABBITMQ_PORT", "RABBITMQ_USER", "RABBITMQ_PASSWORD",
         "KAFKA_BOOTSTRAP_SERVERS", "KAFKA_TOPIC_REPLICAS", "CORS_ALLOWED_ORIGINS"]


class DeployBackendValuesTest(unittest.TestCase):
    def run_deploy(self, **changes):
        """Ejecuta main() con un entorno de prueba y SSH simulado."""
        env = {name: "valor-" + name.lower() for name in NAMES}
        env.update(EC2_HOST="backend.test.invalid", EC2_USERNAME="ec2-user",
                   EC2_SSH_KEY="linea1\nlinea2", EC2_KNOWN_HOSTS="host1 clave\nhost2 clave",
                   BACKEND_IMAGE="usuario/imagen:etiqueta")
        env.update(changes)
        # Un dict normal permite probar \0, que el entorno real no admite.
        with mock.patch.object(deploy_backend.os, "environ", env), \
                mock.patch.object(deploy_backend.subprocess, "run") as ssh:
            deploy_backend.main()
        return ssh

    def assert_rejected(self, name, value):
        with self.assertRaises(SystemExit) as rejected:
            self.run_deploy(**{name: value})
        message = str(rejected.exception)
        self.assertIn(name, message)
        self.assertNotIn("PRIVADO", message)

    def test_trailing_newlines_and_spaces_are_removed(self):
        ssh = self.run_deploy(DB_PASSWORD="clave con espacios \r\n",
                              EC2_HOST="backend.test.invalid\n",
                              BACKEND_IMAGE="usuario/imagen:etiqueta \n")
        command = ssh.call_args.args[0]
        payload = ssh.call_args.kwargs["input"]
        self.assertIn("ec2-user@backend.test.invalid", command)
        self.assertIn("DB_PASSWORD=clave con espacios\n", payload)
        self.assertIn("set -- usuario/imagen:etiqueta \"$auth_env\"\n", payload)

    def test_internal_newlines_and_nulls_are_rejected(self):
        for name in ["DB_PASSWORD", "EC2_HOST", "BACKEND_IMAGE"]:
            for separator in ["\n", "\r", "\0"]:
                with self.subTest(name=name, separator=repr(separator)):
                    self.assert_rejected(name, f"PRIVADO{separator}PRIVADO\n")

    def test_nulls_are_rejected_in_ssh_files(self):
        for name in ["EC2_SSH_KEY", "EC2_KNOWN_HOSTS"]:
            with self.subTest(name=name):
                self.assert_rejected(name, "PRIVADO\n\0PRIVADO")

    def test_value_with_only_blanks_counts_as_missing(self):
        self.assert_rejected("DB_PASSWORD", " \r\n")


if __name__ == "__main__":
    unittest.main()

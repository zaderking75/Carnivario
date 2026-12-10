"""Entrega los secretos al Docker remoto por SSH/STDIN, sin incluirlos en la imagen."""
import os
from pathlib import Path
import re
import shlex
import subprocess
import tempfile


def main():
    # Variables que acaban en el backend.env remoto.
    keys = ["DB_HOST", "DB_USERNAME", "DB_PASSWORD", "JWT_SECRET", "AZURE_TENANT_ID",
            "AZURE_CLIENT_ID", "AZURE_CLIENT_SECRET", "AZURE_ADMIN_GROUP_ID",
            "MAIL_USERNAME", "MAIL_PASSWORD",
            "RABBITMQ_HOST", "RABBITMQ_PORT", "RABBITMQ_USER", "RABBITMQ_PASSWORD",
            "KAFKA_BOOTSTRAP_SERVERS", "KAFKA_TOPIC_REPLICAS", "CORS_ALLOWED_ORIGINS"]
    # Al pegar un secreto es facil arrastrar un salto de linea o un espacio al final: se quitan.
    values = {name: os.environ.get(name, "").rstrip(" \r\n")
              for name in ["EC2_HOST", "BACKEND_IMAGE"] + keys}
    missing = [name for name in ["EC2_USERNAME", "EC2_SSH_KEY", "EC2_KNOWN_HOSTS"]
               if not os.environ.get(name)]
    missing += [name for name, value in values.items() if not value]
    if missing:
        raise SystemExit("Faltan secretos/configuracion: " + ", ".join(missing))
    # Solo se informa el nombre de la variable, nunca su valor.
    for name, value in values.items():
        if any(char in value for char in ("\n", "\r", "\0")):
            raise SystemExit("Valor con saltos de linea o caracteres nulos: " + name)
    # La llave y known_hosts tienen varias lineas: solo se rechazan los caracteres nulos.
    for name in ["EC2_SSH_KEY", "EC2_KNOWN_HOSTS"]:
        if "\0" in os.environ[name]:
            raise SystemExit("Valor con caracteres nulos: " + name)
    local = [name for name, value in values.items()
             if re.search(r"localhost|127\.0\.0\.1", value, re.IGNORECASE)]
    if local:
        raise SystemExit("Valores que apuntan a una direccion local: " + ", ".join(local))
    host, user = values["EC2_HOST"], os.environ["EC2_USERNAME"]
    if not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9.-]*", host) or not re.fullmatch(r"[a-z_][a-z0-9_-]*", user):
        raise SystemExit("EC2_HOST o EC2_USERNAME no tiene un formato valido")
    if "${" in values["DB_HOST"]:
        raise SystemExit("DB_HOST contiene un marcador sin resolver")

    env_text = "".join(f"{name}={values[name]}\n" for name in keys)
    deploy_script = Path(__file__).with_suffix(".sh").read_text(encoding="utf-8")
    # El contenido va por stdin de SSH; shlex.quote conserva $, comillas y espacios.
    payload = "set -e\numask 077\nauth_env=$(mktemp)\ntrap 'rm -f -- \"$auth_env\"' EXIT\n"
    payload += "printf %s " + shlex.quote(env_text) + ' > "$auth_env"\n'
    payload += "set -- " + shlex.quote(values["BACKEND_IMAGE"]) + ' "$auth_env"\n'
    payload += deploy_script
    with tempfile.TemporaryDirectory(prefix="carnivario-ssh-") as temporary:
        private_key = Path(temporary) / "key"
        known_hosts = Path(temporary) / "known_hosts"
        private_key.write_text(os.environ["EC2_SSH_KEY"] + "\n", encoding="utf-8")
        private_key.chmod(0o600)
        known_hosts.write_text(os.environ["EC2_KNOWN_HOSTS"] + "\n", encoding="utf-8")
        command = ["ssh", "-i", str(private_key), "-o", "BatchMode=yes", "-o", "IdentitiesOnly=yes",
                   "-o", "StrictHostKeyChecking=yes", "-o", f"UserKnownHostsFile={known_hosts}",
                   "-o", "ConnectTimeout=15", f"{user}@{host}", "sudo -n bash -s"]
        subprocess.run(command, input=payload, text=True, check=True)


if __name__ == "__main__":
    main()

"""Aplica k8s/<destino> en el k3s de su EC2 por SSH. Los secretos viajan por STDIN.

Uso: python3 scripts/deploy-k3s.py {rabbit|kafka} [--image-tag ETIQUETA]

Requiere EC2_USERNAME, EC2_SSH_KEY, EC2_KNOWN_HOSTS y el host del destino
(EC2_RABBIT_HOST o EC2_KAFKA_HOST). El destino rabbit requiere además
RABBITMQ_USER, RABBITMQ_PASSWORD y RABBITMQ_ERLANG_COOKIE.
"""
import argparse
import base64
import io
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import tarfile
import tempfile

HOST_VARIABLES = {"rabbit": "EC2_RABBIT_HOST", "kafka": "EC2_KAFKA_HOST"}
RABBIT_SECRET_KEYS = ["RABBITMQ_USER", "RABBITMQ_PASSWORD", "RABBITMQ_ERLANG_COOKIE"]
K8S_DIRECTORY = Path(__file__).resolve().parent.parent / "k8s"


def pack_manifests(target):
    """Empaqueta k8s/<destino>/ en base64 para enviarlo dentro del propio script remoto."""
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer, mode="w:gz") as archive:
        for path in sorted((K8S_DIRECTORY / target).iterdir()):
            archive.add(path, arcname=path.name)
    return base64.encodebytes(buffer.getvalue()).decode("ascii")


def main():
    parser = argparse.ArgumentParser(description="Despliega los manifiestos en la EC2 con k3s.")
    parser.add_argument("target", choices=sorted(HOST_VARIABLES), help="destino")
    parser.add_argument("--image-tag", default="latest",
                        help="etiqueta publicada de la imagen del admin (por defecto: latest)")
    args = parser.parse_args()

    host_variable = HOST_VARIABLES[args.target]
    secret_keys = RABBIT_SECRET_KEYS if args.target == "rabbit" else []
    required = [host_variable, "EC2_USERNAME", "EC2_SSH_KEY", "EC2_KNOWN_HOSTS"] + secret_keys
    missing = [name for name in required if not os.environ.get(name)]
    if missing:
        raise SystemExit("Faltan secretos/configuracion: " + ", ".join(missing))
    # Solo se informa el nombre de la variable, nunca su valor.
    local = [name for name in [host_variable] + secret_keys
             if re.search(r"localhost|127\.0\.0\.1", os.environ[name], re.IGNORECASE)]
    if local:
        raise SystemExit("Valores que apuntan a una direccion local: " + ", ".join(local))
    host, user = os.environ[host_variable], os.environ["EC2_USERNAME"]
    if not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9.-]*", host) or not re.fullmatch(r"[a-z_][a-z0-9_-]*", user):
        raise SystemExit(f"{host_variable} o EC2_USERNAME no tiene un formato valido")
    if not re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}", args.image_tag):
        raise SystemExit("La etiqueta de imagen no tiene un formato valido")

    # El directorio temporal remoto se borra al terminar, tambien si algo falla.
    payload = "set -e\numask 077\nworkdir=$(mktemp -d)\ntrap 'rm -rf -- \"$workdir\"' EXIT\n"
    payload += 'mkdir "$workdir/manifests"\n'
    payload += "base64 -d <<'MANIFIESTOS' | tar -xzf - -C \"$workdir/manifests\"\n"
    payload += pack_manifests(args.target) + "MANIFIESTOS\n"
    arguments = f'{shlex.quote(args.target)} "$workdir/manifests" {shlex.quote(args.image_tag)}'
    if secret_keys:
        secret = {
            "apiVersion": "v1",
            "kind": "Secret",
            "metadata": {"name": "rabbitmq-credentials", "namespace": "carnivario"},
            "type": "Opaque",
            "stringData": {name: os.environ[name] for name in secret_keys},
        }
        # printf es interno de bash: el contenido no aparece en la lista de procesos.
        payload += "printf %s " + shlex.quote(json.dumps(secret)) + ' > "$workdir/secret.json"\n'
        arguments += ' "$workdir/secret.json"'
    payload += f"set -- {arguments}\n"
    payload += Path(__file__).with_suffix(".sh").read_text(encoding="utf-8")

    with tempfile.TemporaryDirectory(prefix="carnivario-ssh-") as temporary:
        private_key = Path(temporary) / "key"
        known_hosts = Path(temporary) / "known_hosts"
        private_key.write_text(os.environ["EC2_SSH_KEY"] + "\n", encoding="utf-8")
        private_key.chmod(0o600)
        known_hosts.write_text(os.environ["EC2_KNOWN_HOSTS"] + "\n", encoding="utf-8")
        command = ["ssh", "-i", str(private_key), "-o", "BatchMode=yes", "-o", "IdentitiesOnly=yes",
                   "-o", "StrictHostKeyChecking=yes", "-o", f"UserKnownHostsFile={known_hosts}",
                   "-o", "ConnectTimeout=15", "-o", "ServerAliveInterval=30",
                   f"{user}@{host}", "sudo -n bash -s"]
        # En bytes, para que no se conviertan los saltos de linea si se ejecuta desde Windows.
        subprocess.run(command, input=payload.encode("utf-8"), check=True)


if __name__ == "__main__":
    main()

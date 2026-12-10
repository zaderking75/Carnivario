"""Despliega el frontend en su EC2 ejecutando deploy-frontend.sh por SSH/STDIN.

Requiere EC2_FRONT_HOST, EC2_USERNAME, EC2_SSH_KEY, EC2_KNOWN_HOSTS, FRONTEND_IMAGE
y VITE_AZURE_REDIRECT_URI (de ella sale el dominio).
"""
import os
from pathlib import Path
import re
import shlex
import subprocess
import tempfile


def main():
    required = ["EC2_FRONT_HOST", "EC2_USERNAME", "EC2_SSH_KEY", "EC2_KNOWN_HOSTS",
                "FRONTEND_IMAGE", "VITE_AZURE_REDIRECT_URI"]
    missing = [name for name in required if not os.environ.get(name)]
    if missing:
        raise SystemExit("Faltan secretos/configuracion: " + ", ".join(missing))
    local = [name for name in ["EC2_FRONT_HOST", "FRONTEND_IMAGE", "VITE_AZURE_REDIRECT_URI"]
             if re.search(r"localhost|127\.0\.0\.1", os.environ[name], re.IGNORECASE)]
    if local:
        raise SystemExit("Valores que apuntan a una direccion local: " + ", ".join(local))
    host, user = os.environ["EC2_FRONT_HOST"], os.environ["EC2_USERNAME"]
    if not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9.-]*", host) or not re.fullmatch(r"[a-z_][a-z0-9_-]*", user):
        raise SystemExit("EC2_FRONT_HOST o EC2_USERNAME no tiene un formato valido")

    arguments = [os.environ["FRONTEND_IMAGE"], os.environ["VITE_AZURE_REDIRECT_URI"]]
    payload = "set -- " + " ".join(shlex.quote(argument) for argument in arguments) + "\n"
    payload += Path(__file__).with_suffix(".sh").read_text(encoding="utf-8")

    with tempfile.TemporaryDirectory(prefix="carnivario-ssh-") as temporary:
        private_key = Path(temporary) / "key"
        known_hosts = Path(temporary) / "known_hosts"
        private_key.write_text(os.environ["EC2_SSH_KEY"] + "\n", encoding="utf-8")
        private_key.chmod(0o600)
        known_hosts.write_text(os.environ["EC2_KNOWN_HOSTS"] + "\n", encoding="utf-8")
        command = ["ssh", "-i", str(private_key), "-o", "BatchMode=yes", "-o", "IdentitiesOnly=yes",
                   "-o", "StrictHostKeyChecking=yes", "-o", f"UserKnownHostsFile={known_hosts}",
                   "-o", "ConnectTimeout=15", f"{user}@{host}", "sudo -n bash -s"]
        # En bytes, para que no se conviertan los saltos de linea si se ejecuta desde Windows.
        subprocess.run(command, input=payload.encode("utf-8"), check=True)


if __name__ == "__main__":
    main()

#!/usr/bin/env bash
# Comprueba la conexión SSH con un destino antes de desplegar (lo usa .github/workflows/check-ssh.yml).
# Uso: bash scripts/check-ssh.sh NOMBRE_DEL_SECRET_DEL_HOST
# Entorno: SSH_HOST, EC2_USERNAME, EC2_SSH_KEY, EC2_KNOWN_HOSTS y GITHUB_OUTPUT.
#
# El despliegue solo se omite (disponible=false) si falta el secret del host. Cualquier otro
# problema falla: host key distinta, llave rechazada o EC2 sin respuesta.
set -euo pipefail
umask 077

secret_name=${1:?Indica el nombre del secret del host}
output=${GITHUB_OUTPUT:?}

if [[ -z "${SSH_HOST:-}" ]]; then
    echo "::warning title=Despliegue omitido::Falta el secret $secret_name: no se despliega este destino."
    echo "disponible=false" >> "$output"
    exit 0
fi
for name in EC2_SSH_KEY EC2_KNOWN_HOSTS; do
    if [[ -z "${!name:-}" ]]; then
        echo "::error::Falta el secret $name."
        exit 1
    fi
done
user=${EC2_USERNAME:-ec2-user}
if [[ "${SSH_HOST,,}" == *localhost* || "$SSH_HOST" == *127.0.0.1* ]]; then
    echo "::error::$secret_name apunta a una direccion local."
    exit 1
fi
if [[ ! "$SSH_HOST" =~ ^[A-Za-z0-9][A-Za-z0-9.-]*$ || ! "$user" =~ ^[a-z_][a-z0-9_-]*$ ]]; then
    echo "::error::$secret_name o EC2_USERNAME no tiene un formato valido."
    exit 1
fi

work=$(mktemp -d)
trap 'rm -rf -- "${work:?}"' EXIT
printf '%s\n' "$EC2_SSH_KEY" > "$work/key"
printf '%s\n' "$EC2_KNOWN_HOSTS" > "$work/known_hosts"

# Solo se confía en EC2_KNOWN_HOSTS: una host key desconocida o distinta detiene el despliegue.
if ! ssh -i "$work/key" -o BatchMode=yes -o IdentitiesOnly=yes \
        -o StrictHostKeyChecking=yes -o UserKnownHostsFile="$work/known_hosts" \
        -o GlobalKnownHostsFile=/dev/null -o ConnectTimeout=10 \
        "$user@$SSH_HOST" true; then
    echo "::error::Fallo la conexion SSH con $secret_name. Revisa que la EC2 este encendida y que EC2_KNOWN_HOSTS tenga su host key actual."
    exit 1
fi
echo "disponible=true" >> "$output"
echo "Conexion SSH correcta con $secret_name."

#!/usr/bin/env bash
# Aplica los manifiestos en el k3s de la EC2. Normalmente lo invoca scripts/deploy-k3s.py:
#   sudo bash scripts/deploy-k3s.sh DESTINO COPIA_DE_MANIFIESTOS [ETIQUETA] [SECRET_JSON]
# Edita kustomization.yaml dentro de COPIA_DE_MANIFIESTOS: pasa una copia, no el repositorio.
#
# ROTAR EL SECRET rabbitmq-credentials (a mano; este script solo lo crea si no existe).
# En la EC2 rabbit-mq, tras "sudo -i" y "export KUBECONFIG=/etc/rancher/k3s/k3s.yaml":
#
# Contraseña (RabbitMQ solo lee la del secret en el primer arranque del volumen):
#   1. kubectl exec -it -n carnivario rabbitmq-0 -- rabbitmqctl change_password USUARIO
#      (pide la contraseña nueva sin dejarla en el historial)
#   2. kubectl edit secret rabbitmq-credentials -n carnivario    (el valor va en base64)
#   3. kubectl rollout restart deployment/rabbitadmin -n carnivario
#   4. Actualizar RABBITMQ_PASSWORD en GitHub y volver a desplegar el backend.
#
# Cookie de Erlang (todos los nodos deben compartirla, así que hay corte de servicio):
#   1. kubectl scale statefulset rabbitmq -n carnivario --replicas=0
#   2. kubectl delete secret rabbitmq-credentials -n carnivario
#   3. Actualizar RABBITMQ_ERLANG_COOKIE en GitHub y volver a desplegar el destino rabbit.
set -Eeuo pipefail
umask 077

target=${1:?Indica el destino: rabbit o kafka}
manifests=${2:?Indica el directorio con la copia de los manifiestos}
tag=${3:-latest}
secret_file=${4:-}
namespace=carnivario
rollout_timeout=600s

case "$target" in
    rabbit) statefulset=rabbitmq; admin=rabbitadmin ;;
    kafka)  statefulset=kafka;    admin=kafkaadmin ;;
    *) echo "Destino no valido: usa rabbit o kafka." >&2; exit 1 ;;
esac
if [[ ! "$tag" =~ ^[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}$ ]]; then
    echo "La etiqueta de imagen no tiene un formato valido." >&2
    exit 1
fi
test -r "$manifests/kustomization.yaml"

# k3s instala kubectl en /usr/local/bin, que sudo no incluye en el PATH de Amazon Linux.
export PATH="$PATH:/usr/local/bin"
export KUBECONFIG=/etc/rancher/k3s/k3s.yaml
if [[ ! -r "$KUBECONFIG" ]]; then
    echo "No se puede leer $KUBECONFIG: comprueba que k3s esta instalado y usa sudo." >&2
    exit 1
fi

diagnostics() {
    result=$?
    trap - ERR
    echo "El despliegue de $target fallo. Estado de los pods:" >&2
    kubectl get pods -n "$namespace" -o wide >&2 || true
    exit "$result"
}
trap diagnostics ERR

# Solo se modifica la copia temporal. Sin una etiqueta concreta se mantiene latest.
if [[ "$tag" != latest ]]; then
    sed -i -E "s|^([[:space:]]*newTag:).*|\1 \"$tag\"|" "$manifests/kustomization.yaml"
    grep -qF "newTag: \"$tag\"" "$manifests/kustomization.yaml"
fi

kubectl apply -f "$manifests/namespace.yaml"

if [[ "$target" == rabbit ]]; then
    # Si ya existe no se toca: cambiar la cookie romperia el cluster.
    # Un fallo de la API detiene el script en vez de interpretarse como "no existe".
    existing=$(kubectl get secret rabbitmq-credentials -n "$namespace" --ignore-not-found -o name)
    if [[ -n "$existing" ]]; then
        echo "El secret rabbitmq-credentials ya existe: no se modifica."
    elif [[ -r "$secret_file" ]]; then
        kubectl create -f "$secret_file"
    else
        echo "El secret rabbitmq-credentials no existe y no se recibieron las credenciales." >&2
        exit 1
    fi
fi

kubectl apply -k "$manifests"
# Con latest el manifiesto no cambia: se reinicia el admin para que descargue la imagen vigente.
if [[ "$tag" == latest ]]; then
    kubectl rollout restart "deployment/$admin" -n "$namespace"
fi
kubectl rollout status "statefulset/$statefulset" -n "$namespace" --timeout="$rollout_timeout"
kubectl rollout status "deployment/$admin" -n "$namespace" --timeout="$rollout_timeout"
kubectl get pods -n "$namespace"
echo "Despliegue de $target completado (etiqueta de $admin: $tag)."

#!/usr/bin/env bash
# Decide si esta ejecución debe construir la imagen de un admin (salida construir=true|false).
# Uso: bash scripts/ci-plan.sh DIRECTORIO_DEL_CODIGO
# Entorno: GITHUB_EVENT_NAME, GITHUB_SHA, GITHUB_OUTPUT, ANTES (commit anterior al push)
# y PUBLICAR (entrada manual "publicar").
set -euo pipefail

directory=${1:?Indica el directorio del codigo}

case "${GITHUB_EVENT_NAME:?}" in
    pull_request) build=true ;;
    workflow_dispatch) build=${PUBLICAR:-false} ;;
    push)
        # Si solo cambiaron manifiestos no se construye: el despliegue usará latest.
        # Sin commit anterior comparable (primer push o historial reescrito) se construye.
        if git cat-file -e "${ANTES:-}^{commit}" 2>/dev/null &&
                git diff --quiet "$ANTES" "${GITHUB_SHA:?}" -- "$directory"; then
            build=false
        else
            build=true
        fi ;;
    *) echo "Evento no previsto: $GITHUB_EVENT_NAME" >&2; exit 1 ;;
esac

echo "construir=$build" >> "${GITHUB_OUTPUT:?}"
echo "Construir la imagen de $directory: $build"

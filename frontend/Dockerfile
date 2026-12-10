FROM node:22-alpine AS build
WORKDIR /app

COPY package.json package-lock.json ./
RUN npm ci

COPY index.html vite.config.js ./
COPY src ./src
COPY public ./public

ARG VITE_API_GATEWAY_URL
ARG VITE_AZURE_CLIENT_ID
ARG VITE_AZURE_TENANT_ID
ARG VITE_AZURE_REDIRECT_URI
ARG VITE_AZURE_SCOPE_READ
ARG VITE_AZURE_SCOPE_WRITE

ENV VITE_API_GATEWAY_URL=$VITE_API_GATEWAY_URL
ENV VITE_AZURE_CLIENT_ID=$VITE_AZURE_CLIENT_ID
ENV VITE_AZURE_TENANT_ID=$VITE_AZURE_TENANT_ID
ENV VITE_AZURE_REDIRECT_URI=$VITE_AZURE_REDIRECT_URI
ENV VITE_AZURE_SCOPE_READ=$VITE_AZURE_SCOPE_READ
ENV VITE_AZURE_SCOPE_WRITE=$VITE_AZURE_SCOPE_WRITE

# El build falla si falta un argumento o si una URL no sirve para desplegar.
# Gateway y redirect deben ser https://host: sin puerto, sin ruta de stage y nunca locales.
RUN set -eu; \
    for name in VITE_API_GATEWAY_URL VITE_AZURE_CLIENT_ID VITE_AZURE_TENANT_ID \
                VITE_AZURE_REDIRECT_URI VITE_AZURE_SCOPE_READ VITE_AZURE_SCOPE_WRITE; do \
        eval "value=\${$name:-}"; \
        if [ -z "$value" ]; then echo "ERROR: falta el argumento de build $name" >&2; exit 1; fi; \
    done; \
    for name in VITE_API_GATEWAY_URL VITE_AZURE_REDIRECT_URI; do \
        eval "value=\${$name}"; \
        if ! printf '%s' "$value" | grep -Eq '^https://[A-Za-z0-9.-]+/?$'; then \
            echo "ERROR: $name debe tener la forma https://host, sin puerto ni ruta (sin stage)" >&2; exit 1; \
        fi; \
        if printf '%s' "$value" | grep -Eqi 'localhost|127\.0\.0\.1'; then \
            echo "ERROR: $name no puede apuntar a una direccion local" >&2; exit 1; \
        fi; \
    done

RUN VITE_API_GATEWAY_URL="${VITE_API_GATEWAY_URL%/}" npm run build

FROM nginx:stable-alpine

ARG VITE_API_GATEWAY_URL
ARG VITE_AZURE_REDIRECT_URI

COPY nginx.conf /etc/nginx/conf.d/default.conf
# nginx solo necesita el host: se quitan https:// y la barra final.
RUN set -eu; \
    conf=/etc/nginx/conf.d/default.conf; \
    api_host="${VITE_API_GATEWAY_URL#https://}"; api_host="${api_host%/}"; \
    domain="${VITE_AZURE_REDIRECT_URI#https://}"; domain="${domain%/}"; \
    if [ -z "$api_host" ] || [ -z "$domain" ]; then \
        echo "ERROR: faltan VITE_API_GATEWAY_URL o VITE_AZURE_REDIRECT_URI" >&2; exit 1; \
    fi; \
    sed -i -e "s|__API_GATEWAY_HOST__|$api_host|g" -e "s|__DOMAIN__|$domain|g" "$conf"; \
    if grep -Eq '__[A-Z_]+__' "$conf"; then echo "ERROR: quedan marcadores en nginx.conf" >&2; exit 1; fi
COPY --from=build /app/dist /usr/share/nginx/html

EXPOSE 80 443

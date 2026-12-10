# Despliegue de Carnivario en AWS

Guía para montar Carnivario en cuatro EC2 y desplegarlo con GitHub Actions.

> Los scripts, imágenes y manifiestos se probaron en local con Docker. **Todavía no se han ejecutado en AWS.**

1. [Arquitectura](#1-arquitectura)
2. [Reconstruir en un lab nuevo](#2-reconstruir-en-un-lab-nuevo)
3. [Security groups](#3-security-groups)
4. [Prerrequisitos manuales](#4-prerrequisitos-manuales)
5. [Secrets y variables de GitHub](#5-secrets-y-variables-de-github)
6. [Despliegue](#6-despliegue)
7. [Verificación](#7-verificación)
8. [Pruebas de resiliencia](#8-pruebas-de-resiliencia)
9. [Rollback](#9-rollback)
10. [Renovación del certificado](#10-renovación-del-certificado)
11. [Deuda conocida](#11-deuda-conocida)

## 1. Arquitectura

```text
Navegador ──HTTPS──▶ EC2 front (nginx + React)
    │                    │ /images/
    │                    ▼
    └──HTTPS──────▶ API Gateway ──HTTP 8081──▶ EC2 backend (Spring Boot + MySQL)
                                                  │
                                 AMQP 30672 ──────┼────── Kafka 30092-30094
                                      ▼                          ▼
                            EC2 rabbit-mq (k3s)           EC2 kafka (k3s)
                            3 RabbitMQ + RabbitAdmin      3 brokers KRaft + KafkaAdmin
```

| EC2 | Qué ejecuta | Contenedores o pods | Workflow que la despliega |
| --- | --- | --- | --- |
| front | Docker | `carnivero` | Frontend - publicar y desplegar |
| backend | Docker, red `carnivario-net` | `CarniveroCrud`, MySQL | Backend - publicar y desplegar |
| rabbit-mq | k3s de un nodo | `rabbitmq-0..2`, `rabbitadmin` | RabbitMQ - publicar RabbitAdmin y desplegar |
| kafka | k3s de un nodo | `kafka-0..2`, `kafkaadmin` | Kafka - publicar KafkaAdmin y desplegar |

Las cuatro usan Amazon Linux 2023, la VPC por defecto, el par de claves `EFT` y una IP elástica cada una. rabbit-mq y kafka necesitan **al menos 4 GiB de RAM**.

- Las colas de RabbitMQ son de tipo `quorum`. Los tópicos de Kafka tienen 3 réplicas y `min.insync.replicas=2`.
- RabbitAdmin declara las colas y KafkaAdmin crea los tópicos. El backend no los crea.
- Las réplicas de cada servicio están en una sola EC2: se tolera la caída de un pod, no la de la máquina.

## 2. Reconstruir en un lab nuevo

1. Crear las cuatro EC2 y asignar una IP elástica a cada una.
2. Configurar los [security groups](#3-security-groups).
3. Preparar cada EC2: [backend](#ec2-backend), [front](#ec2-front), [rabbit-mq y kafka](#ec2-rabbit-mq-y-ec2-kafka).
4. Crear el [API Gateway](#api-gateway) y registrar la URI en [Azure](#azure-entra-id).
5. Actualizar los [secrets y variables](#5-secrets-y-variables-de-github). En un lab nuevo cambian las IP, la URL del Gateway, el dominio y `EC2_KNOWN_HOSTS`.
6. En GitHub, pestaña **Actions** → **Run workflow** sobre `main`, en este orden:
   1. RabbitMQ y Kafka, sin marcar `publicar` (usa las imágenes ya publicadas).
   2. Backend, sin marcar `publicar`, cuando los dos anteriores estén en verde.
   3. Frontend, **marcando `publicar`**: la URL del Gateway y el dominio quedan grabados en la imagen, así que hay que reconstruirla.

Si las imágenes todavía no existen en Docker Hub, sigue el [primer despliegue](#primer-despliegue).

## 3. Security groups

| EC2 | Puerto | Origen permitido | Motivo |
| --- | --- | --- | --- |
| Las cuatro | 22 | Cualquiera | Los runners de GitHub Actions no tienen IP fija |
| front | 80, 443 | Cualquiera | Web pública y emisión del certificado |
| backend | 8081 | Cualquiera | API Gateway no tiene IP fija; la protección es el JWT |
| rabbit-mq | 30672 | **Solo el security group del backend** | AMQP |
| kafka | 30092-30094 | **Solo el security group del backend** | Un puerto por broker |

No hay que abrir nada más. RabbitAdmin y KafkaAdmin son `ClusterIP`: solo se alcanzan desde dentro de su clúster. Tampoco se publican MySQL (3306) ni la consola de RabbitMQ (15672).

## 4. Prerrequisitos manuales

El pipeline no hace nada de esta sección.

### EC2 backend

Instalar Docker y crear la red:

```bash
sudo dnf install -y docker && sudo systemctl enable --now docker
sudo docker network create carnivario-net
```

Crear MySQL con un volumen persistente. Ejecuta primero **solo esta línea** y responde con los mismos valores que tendrán los secrets `DB_USERNAME` (distinto de `root`) y `DB_PASSWORD`:

```bash
read -rp 'DB_USERNAME: ' U; read -rsp 'DB_PASSWORD: ' P; echo
```

Después:

```bash
(umask 077; printf 'MYSQL_DATABASE=carnivario\nMYSQL_USER=%s\nMYSQL_PASSWORD=%s\nMYSQL_RANDOM_ROOT_PASSWORD=yes\n' "$U" "$P" > mysql.env)
sudo docker run -d --name carnivario-mysql --restart always --network carnivario-net \
  -v carnivario-mysql-data:/var/lib/mysql --env-file mysql.env mysql:8
rm mysql.env; unset U P
```

El secret `DB_HOST` debe ser el nombre del contenedor (`carnivario-mysql`). No hay que cargar ningún script SQL: la aplicación usa la base `carnivario`, crea las tablas y carga 6 plantas si no hay ninguna.

### EC2 front

El dominio es `<IP elástica de front>.sslip.io`. Instalar Docker y emitir el certificado **antes del primer despliegue** (el puerto 80 debe estar abierto y libre):

```bash
sudo dnf install -y docker && sudo systemctl enable --now docker
sudo docker run --rm -it -p 80:80 -v /etc/letsencrypt:/etc/letsencrypt certbot/certbot \
  certonly --standalone --agree-tos -m TU_CORREO -d TU_DOMINIO
```

El despliegue espera estos archivos y monta `/etc/letsencrypt` como solo lectura:

```text
/etc/letsencrypt/live/TU_DOMINIO/fullchain.pem
/etc/letsencrypt/live/TU_DOMINIO/privkey.pem
```

### EC2 rabbit-mq y EC2 kafka

Solo necesitan k3s. No hace falta Docker, Python ni git.

```bash
curl -sfL https://get.k3s.io | sh -
sudo /usr/local/bin/k3s kubectl get nodes    # debe aparecer Ready
```

Los manifiestos no se copian a mano: el workflow los envía por SSH, los aplica y borra la copia temporal.

### Docker Hub

Los cuatro repositorios (`carnivario-backend`, `carnivario-frontend`, `carnivario-rabbitadmin` y `carnivario-kafkaadmin`) deben ser **públicos**, porque k3s no tiene credenciales para descargar. El usuario de `DOCKERHUB_USERNAME` debe coincidir con el de `images` en [k8s/rabbit/kustomization.yaml](../k8s/rabbit/kustomization.yaml) y [k8s/kafka/kustomization.yaml](../k8s/kafka/kustomization.yaml).

### API Gateway

Crear una **HTTP API** con el stage `$default` y auto-deploy. Su URL de invocación, sin ninguna ruta, es el valor de `VITE_API_GATEWAY_URL`. Debe existir antes de desplegar el frontend: nginx no arranca si no puede resolver ese dominio.

Cada ruta usa una integración HTTP hacia `http://<IP elástica del backend>:8081` con la misma ruta:

| Ruta | Autorización en el Gateway |
| --- | --- |
| `ANY /user/api` y `ANY /user/api/{proxy+}` | NONE (la aplica Spring) |
| `ANY /planta/api` y `ANY /planta/api/{proxy+}` | NONE |
| `ANY /purchase/api` y `ANY /purchase/api/{proxy+}` | NONE |
| `ANY /uploads/api` y `ANY /uploads/api/{proxy+}` | NONE |
| `ANY /checkout/api` y `ANY /checkout/api/{proxy+}` | NONE |
| `GET /images/{proxy+}` | NONE |
| `GET /auth/azure-check` | `AzureJWT`, scope `Carnivario.Read` |
| `POST /auth/azure-admin-check` | `AzureJWT`, scope `Carnivario.Write` |

Authorizer JWT `AzureJWT`:

- Identity source: `$request.header.Authorization`
- Issuer: `https://login.microsoftonline.com/<AZURE_TENANT_ID>/v2.0`
- Audience: `<AZURE_CLIENT_ID>`

CORS:

- Origins: `https://TU_DOMINIO`
- Methods: `GET, POST, PUT, DELETE, OPTIONS`
- Headers: `Authorization, Content-Type, X-Local-Token`
- Credentials: desactivado

### Azure (Entra ID)

En el registro de la aplicación:

1. En la plataforma **SPA**, agregar el URI de redirección `https://TU_DOMINIO`, sin barra final. Debe ser idéntico a `VITE_AZURE_REDIRECT_URI`.
2. Comprobar que la API expone los scopes `Carnivario.Read` y `Carnivario.Write` y emite access tokens v2.
3. Comprobar que existen los App Roles `ADMIN` y `CLIENTE` y asignarlos a los usuarios. La aplicación no crea ningún administrador inicial.

## 5. Secrets y variables de GitHub

Se cargan en **Settings → Secrets and variables → Actions**, a nivel de repositorio (no de *environment*). Los secrets y las variables van en pestañas distintas.

### Secrets (22)

| Nombre | Para qué sirve | De dónde sale el valor |
| --- | --- | --- |
| `DOCKERHUB_USERNAME` | Publicar y nombrar las imágenes | Usuario de Docker Hub |
| `DOCKERHUB_TOKEN` | Iniciar sesión en Docker Hub | Docker Hub → Account settings → Personal access tokens, con permiso de escritura |
| `EC2_FRONT_HOST` | Destino SSH del frontend | IP elástica de front |
| `EC2_HOST` | Destino SSH del backend | IP elástica de backend |
| `EC2_RABBIT_HOST` | Destino SSH de RabbitMQ | IP elástica de rabbit-mq |
| `EC2_KAFKA_HOST` | Destino SSH de Kafka | IP elástica de kafka |
| `EC2_USERNAME` | Usuario SSH (opcional) | `ec2-user` |
| `EC2_SSH_KEY` | Llave para entrar a las cuatro EC2 | Contenido completo del `.pem` del par `EFT` |
| `EC2_KNOWN_HOSTS` | Identificar cada servidor | Salida de `ssh-keyscan` ([ver abajo](#generar-ec2_known_hosts)) |
| `DB_HOST` | Servidor MySQL | Nombre del contenedor: `carnivario-mysql` |
| `DB_USERNAME` | Usuario de MySQL | El elegido al crear MySQL |
| `DB_PASSWORD` | Contraseña de MySQL | La elegida al crear MySQL |
| `JWT_SECRET` | Firmar el login local | `openssl rand -base64 64 \| tr -d '\n'` |
| `AZURE_TENANT_ID` | Emisor de los tokens Microsoft | Entra ID → Directory (tenant) ID |
| `AZURE_CLIENT_ID` | Audiencia de los tokens Microsoft | Entra ID → Application (client) ID |
| `AZURE_CLIENT_SECRET` | El backend ya no lo usa, pero el script exige que no esté vacío | Entra ID → Certificates & secrets |
| `AZURE_ADMIN_GROUP_ID` | El backend ya no lo usa, pero el script exige que no esté vacío | Entra ID → Groups → Object ID |
| `MAIL_USERNAME` | Cuenta que envía los correos | Dirección de Gmail |
| `MAIL_PASSWORD` | Contraseña SMTP | Contraseña de aplicación de esa cuenta de Google |
| `RABBITMQ_USER` | Usuario de RabbitMQ | A elección; **no usar `guest`**, que no admite conexiones remotas |
| `RABBITMQ_PASSWORD` | Contraseña de RabbitMQ | A elección |
| `RABBITMQ_ERLANG_COOKIE` | Clave compartida entre los nodos del clúster | `openssl rand -hex 32` |

RabbitMQ toma `RABBITMQ_USER`, `RABBITMQ_PASSWORD` y la cookie solo la primera vez. Cambiar el secret en GitHub no cambia el clúster: los pasos para rotarlos están al inicio de [scripts/deploy-k3s.sh](../scripts/deploy-k3s.sh).

### Variables (11)

| Nombre | Para qué sirve | Valor |
| --- | --- | --- |
| `RABBITMQ_HOST` | El backend llega a RabbitMQ | IP **privada** de rabbit-mq |
| `RABBITMQ_PORT` | Puerto AMQP | `30672` |
| `KAFKA_BOOTSTRAP_SERVERS` | El backend llega a Kafka | `IP:30092,IP:30093,IP:30094`, con la IP **privada** de kafka |
| `KAFKA_TOPIC_REPLICAS` | Réplicas de los tópicos internos de Kafka Streams | `3` |
| `CORS_ALLOWED_ORIGINS` | Orígenes que acepta el backend | `https://TU_DOMINIO`, sin barra final (varios, separados por coma) |
| `VITE_API_GATEWAY_URL` | API que usa el frontend | URL de invocación del API Gateway, `https://` y sin ruta |
| `VITE_AZURE_REDIRECT_URI` | Regreso del login y dominio de nginx | `https://TU_DOMINIO`, sin barra final |
| `VITE_AZURE_CLIENT_ID` | Login Microsoft | Ver [frontend/.env.production](../frontend/.env.production) |
| `VITE_AZURE_TENANT_ID` | Login Microsoft | Ver `frontend/.env.production` |
| `VITE_AZURE_SCOPE_READ` | Scope de lectura | Ver `frontend/.env.production` |
| `VITE_AZURE_SCOPE_WRITE` | Scope de escritura | Ver `frontend/.env.production` |

Las variables `VITE_*` quedan grabadas en la imagen. Después de cambiar una, hay que lanzar el workflow del frontend marcando `publicar`.

### Generar EC2_KNOWN_HOSTS

Desde cualquier equipo con SSH, con las cuatro IP elásticas:

```bash
ssh-keyscan -t ed25519 IP_FRONT IP_BACKEND IP_RABBIT IP_KAFKA
```

El valor del secret son las cuatro líneas resultantes, una por host. Cada host debe estar escrito igual que en su secret `EC2_*_HOST`.

Antes de guardarlo, conviene comprobar las huellas: compara la salida de `ssh-keyscan -t ed25519 IP | ssh-keygen -lf -` con la de `ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub` ejecutado dentro de esa EC2 (por EC2 Instance Connect).

## 6. Despliegue

### Primer despliegue

Antes de empezar, completa las secciones 3, 4 y 5.

1. **Hacer merge a `main`.** Se disparan los cuatro workflows en paralelo. El frontend se despliega solo.
2. **RabbitMQ se despliega solo**, porque la imagen `carnivario-rabbitadmin:latest` ya existe en Docker Hub (el repositorio debe ser público). Si RabbitAdmin no llega a arrancar, lanza su workflow a mano marcando `publicar`.

   > **Comprobar antes del paso 3:** el repositorio `carnivario-kafkaadmin` de Docker Hub debe ser **público**. Como la imagen no existe, créalo antes como público; si se crea solo al publicar, puede quedar privado según la configuración de la cuenta y k3s no podrá descargarla.

3. **Kafka: cancelar el run automático y lanzarlo a mano marcando `publicar`.** El run automático no construye la imagen (el código de KafkaAdmin no cambió) y `carnivario-kafkaadmin` no existe. Si no se cancela, el run manual queda en cola detrás de él unos 10 minutos.

   > **Comprobar antes del paso 4:** en el run automático del backend, el job `publicar` debe haber terminado **en verde**. Si falló, `latest` sigue siendo la imagen anterior, sin los cambios de CORS ni de réplicas.

4. **Cuando RabbitMQ y Kafka estén en verde, relanzar el backend a mano sin marcar `publicar`** (`image_tag`: `latest`). El primer despliegue del backend pudo arrancar antes de que existieran las colas y los tópicos.

Para lanzar a mano: pestaña **Actions** → elegir el workflow → **Run workflow** → rama `main`.

### Cómo funcionan los workflows

| Situación | Qué ocurre |
| --- | --- |
| Pull request | Solo pruebas. Nunca publica ni despliega |
| Push a `main` en `backend/` o `frontend/` | Pruebas → publicar → desplegar ese commit |
| Push a `main` en `CarnivarioRabbitAdmin/` o `CarnivarioKafkaAdmin/` | Pruebas → publicar → desplegar ese commit |
| Push a `main` solo en `k8s/rabbit/` o `k8s/kafka/` | Aplica los manifiestos con la imagen `latest` |
| Run workflow con `publicar` | Construye desde `main` y despliega |
| Run workflow sin `publicar` | Despliega la imagen ya publicada que indique `image_tag` |

- Si falta el secret del host de un destino, su despliegue se omite con un aviso y el run queda en verde.
- Si la EC2 no responde o su host key no coincide con `EC2_KNOWN_HOSTS`, el run falla.
- GitHub solo mantiene un run en espera por destino. Con varios push seguidos puede cancelar uno intermedio.

## 7. Verificación

**Backend y API Gateway** (desde tu equipo):

```bash
curl -i http://IP_BACKEND:8081/planta/api     # 200 con el catálogo
curl -i URL_GATEWAY/planta/api                # 200
curl -i URL_GATEWAY/auth/azure-check          # 401: no se envió token
```

En la EC2 backend, `sudo docker logs --tail 100 CarniveroCrud` no debe mostrar errores de conexión con MySQL, RabbitMQ ni Kafka.

**Frontend:** abrir `https://TU_DOMINIO`. Deben verse el catálogo y las imágenes, y funcionar el login local y el de Microsoft.

**RabbitMQ** (en la EC2 rabbit-mq):

```bash
alias k='sudo /usr/local/bin/k3s kubectl -n carnivario'
k get pods                                        # rabbitmq-0..2 y rabbitadmin en 1/1
k exec rabbitmq-0 -- rabbitmqctl cluster_status   # 3 nodos en ejecución
k exec rabbitmq-0 -- rabbitmqctl list_queues name type members online
```

Las colas deben ser `quorum`, con 3 miembros y los 3 en línea. Si alguna tiene menos miembros (se declaró antes de que entraran todos los nodos), agrega el que falte cambiando el número del pod:

```bash
k exec rabbitmq-0 -- rabbitmq-queues grow rabbit@rabbitmq-2.rabbitmq-headless.carnivario.svc.cluster.local all
```

**Kafka** (en la EC2 kafka):

```bash
alias k='sudo /usr/local/bin/k3s kubectl -n carnivario'
k get pods    # kafka-0..2 y kafkaadmin en 1/1
k exec kafka-0 -- /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka-0.kafka:19092 --describe
```

Cada tópico debe mostrar `ReplicationFactor: 3` y tres réplicas en `Isr`.

## 8. Pruebas de resiliencia

Usan el alias `k` de la sección anterior. Kubernetes recrea un pod borrado en poco tiempo, así que ejecuta la comprobación enseguida.

### RabbitMQ: borrar un pod

```bash
k delete pod rabbitmq-1 --wait=false
k exec rabbitmq-0 -- rabbitmqctl list_queues name type members online
```

Mientras el pod está caído, `online` muestra 2 de los 3 miembros y una compra en la web sigue funcionando. Cuando `k get pods` lo muestre en `1/1`, vuelven a ser 3.

### Kafka: detener un broker

```bash
k delete pod kafka-1 --wait=false
k exec kafka-0 -- /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka-0.kafka:19092 --describe
```

La columna `Isr` debe mostrar 2 réplicas y el backend debe seguir funcionando. Al volver el pod, `Isr` regresa a 3.

### Mantener un nodo caído más tiempo

Si el pod vuelve antes de que alcances a probar, baja a 2 réplicas (detiene el pod número 2) y restaura al terminar:

```bash
k scale statefulset kafka --replicas=2     # o: statefulset rabbitmq
# ... probar ...
k scale statefulset kafka --replicas=3
```

No detengas dos a la vez: sin mayoría, ninguno de los dos servicios acepta escrituras.

## 9. Rollback

El rollback no deshace cambios en la base de datos ni en los datos de RabbitMQ o Kafka.

**Backend y frontend:** es automático. Si el contenedor nuevo no responde, el script restaura el anterior y guarda el log del fallo en `/var/tmp`.

**Volver a una versión anterior (los cuatro destinos):** **Run workflow**, con el SHA completo del último commit bueno en `image_tag` y sin marcar `publicar`. En RabbitAdmin y KafkaAdmin solo existen etiquetas de los commits que construyeron imagen.

**RabbitMQ y Kafka:** no hay rollback automático. Si la nueva versión del admin no arranca, la anterior sigue funcionando. Si el problema está en un manifiesto, haz `git revert` y push a `main`.

**Sin GitHub**, en la EC2 backend (en front el contenedor es `carnivero`):

```bash
sudo docker ps -a    # buscar CarniveroCrud-old-FECHA
sudo docker stop CarniveroCrud && sudo docker rename CarniveroCrud CarniveroCrud-malo
sudo docker rename CarniveroCrud-old-FECHA CarniveroCrud && sudo docker start CarniveroCrud
```

Las imágenes subidas después de ese despliegue se quedan en `CarniveroCrud-malo`.

## 10. Renovación del certificado

**Es manual.** El certificado de Let's Encrypt vence a los 90 días y nada en el proyecto lo renueva. Para ver la fecha, en la EC2 front:

```bash
sudo docker run --rm -v /etc/letsencrypt:/etc/letsencrypt certbot/certbot certificates
```

Para renovarlo (la web queda fuera de servicio mientras tanto, porque certbot necesita el puerto 80):

```bash
sudo docker stop carnivero
sudo docker run --rm -p 80:80 -v /etc/letsencrypt:/etc/letsencrypt certbot/certbot renew
sudo docker start carnivero
```

## 11. Deuda conocida

### Phase7MessagingIntegrationTest falla al activarse

- **Síntoma:** todos sus casos fallan cuando se define `CARNIVARIO_PHASE7_VHOST` y hay un RabbitMQ real.
- **Causa:** la prueba arma un contexto sin `KafkaEventPublisher`, que `EventPublisher` exige desde el commit `8493823`.
- **Impacto:** no bloquea el pipeline, porque sin esa variable la prueba se omite. El fallo es anterior a este trabajo de despliegue.
- **Arreglo probable (sin probar):** registrar un mock de `KafkaEventPublisher` en el contexto de la prueba.

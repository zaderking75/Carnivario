# Separación de responsabilidades de Kafka en Carnivario

`CarnivarioKafkaAdmin` administra los tópicos del broker. El backend conserva
la publicación de pedidos, la auditoría y el flujo de reposición, igual que
conserva la lógica de mensajería RabbitMQ mientras `CarnivarioRabbitAdmin`
declara exchanges, colas y bindings. El nuevo servicio se ejecuta en el puerto
8083 con Java 17 y Spring Boot 3.5.7, la misma versión del backend.

## Inventario del backend

Las rutas Java de esta tabla son relativas a
`backend/src/main/java/duocuc/cl/rodrigo/carniverocrud/`.

| Archivo | Responsabilidad |
| --- | --- |
| `messaging/KafkaConfig.java` | Conserva nombres de pedidos y grupo de auditoría, y la política de dos reintentos de un segundo antes del DLT. Sus seis declaraciones de tópicos pasan a KafkaAdmin. |
| `messaging/KafkaEventPublisher.java` | Publica pedidos después del commit con `compraId` como clave. |
| `messaging/AuditoriaPedidosListener.java` | Consume pedidos, valida el identificador y registra la auditoría en logs. |
| `messaging/EventPublisher.java` | Construye el pedido y lo entrega a RabbitMQ y al productor Kafka. |
| `messaging/PedidoConfirmadoEvent.java` | Contrato JSON del pedido y sus ítems, compartido por ambos transportes. |
| `restock/RestockController.java` | Expone alta y cancelación de alertas en `/planta/api/{id}/alerta`. |
| `restock/RestockService.java` | Valida planta y usuario y solicita publicar altas o cancelaciones. |
| `restock/events/RestockEvent.java` | Contrato de solicitud, cancelación y reposición, con fecha del evento. |
| `restock/events/RestockNotification.java` | Contrato de la notificación que resulta del procesamiento. |
| `restock/producer/RestockEventPublisher.java` | Publica los eventos de reposición después del commit con `plantId` como clave. |
| `restock/config/RestockKafkaConfig.java` | Une los tres flujos de entrada y genera notificaciones con Kafka Streams. |
| `restock/streams/RestockTransformer.java` | Mantiene la espera por planta, elimina solicitudes caducadas después de 90 días, aplica cancelaciones y selecciona destinatarios según disponibilidad. |
| `restock/streams/RestockJsonSerde.java` | Serializa y deserializa los contratos JSON de Streams. |
| `restock/config/RestockListenerConfig.java` | Configura el consumidor de notificaciones como texto JSON. |
| `restock/notification/RestockNotificationListener.java` | Consume las notificaciones y llama al servicio de correo. |
| `service/CompraService.java` | Publica cambios de estado de la compra mediante `EventPublisher`. |
| `service/CheckoutService.java` | Publica el pedido al completar el checkout. |
| `service/PlantaService.java` | Publica reposiciones al crear o actualizar plantas con disponibilidad. |
| `service/EmailService.java` | Envía los avisos de reposición a partir de `RestockNotification`. |

Fuera de Java también participan `backend/pom.xml` (`spring-kafka`,
`kafka-streams` y `spring-kafka-test`), `application.yml` (clientes y
serialización), `src/test/resources/application-test.properties` (arranque de
listeners en pruebas) y `messaging/EventPublisherTest.java` (simula el productor
Kafka). `KafkaResponsibilityTest` verifica la nueva separación y que un pedido
inválido se envía al DLT conservando clave y partición.

## Responsabilidades de cada servicio

| Responsabilidad | Propietario |
| --- | --- |
| Crear los seis tópicos de aplicación al arrancar | `CarnivarioKafkaAdmin/config/KafkaTopologyConfig` |
| Consultar metadatos y administrar tópicos `demo.*` | `CarnivarioKafkaAdmin/controller` y `service` |
| Publicar pedidos y eventos de reposición tras el commit | Backend |
| Consumir pedidos y registrar auditoría | Backend |
| Reintentos y envío de pedidos fallidos al DLT | Backend |
| Resolver la lista de espera con Streams y enviar correos | Backend |
| Almacenar eventos y mantener particiones y réplicas | Broker Kafka |

```mermaid
flowchart LR
    Admin[CarnivarioKafkaAdmin] -->|Provisiona tópicos| Kafka[Broker Kafka]
    Backend[Backend de Carnivario] -->|Publica después del commit| Kafka
    Kafka -->|Pedidos y reposición| Backend
    Backend -->|Notificaciones de reposición| Correo[SMTP]
```

KafkaAdmin opera sobre el mismo broker al que se conecta el backend. No está
en el recorrido de publicación de cada evento y no necesita acceso a MySQL,
SMTP ni RabbitMQ. Se conservan los contratos JSON, las claves de partición,
los grupos de consumidores y el identificador `carnivario-restock-matcher`.

El backend desactiva la declaración automática de tópicos de Spring y la
autocreación por sus consumidores. El broker de Compose y Kubernetes también
desactiva `auto.create.topics.enable` para que un productor no cree un tópico
con valores por defecto. Kafka Streams sigue creando sus tópicos técnicos
internos, como el changelog de `restock-waitlist-store`, mediante su propio
cliente administrativo; su ciclo de vida pertenece al procesamiento de Streams.

## Tópicos administrados

| Tópico | Particiones por defecto | Réplicas por defecto |
| --- | --- | --- |
| `carnivario.pedidos` | 3 | 1 |
| `carnivario.pedidos.dlt` | 3 | 1 |
| `restock.requested` | 3 | 1 |
| `restock.cancelled` | 3 | 1 |
| `plant.listed` | 3 | 1 |
| `restock.notification.due` | 3 | 1 |

`KAFKA_TOPIC_PARTITIONS` y `KAFKA_TOPIC_REPLICAS` permiten configurar la
provisión inicial. Todos los tópicos de entrada de Streams usan el mismo
número de particiones. La réplica por defecto corresponde al broker local de
un nodo. Aumentar réplicas exige disponer de suficientes brokers.

La inicialización de Spring Kafka comprueba los tópicos existentes sin borrar
mensajes y puede aumentar particiones si son inferiores a lo configurado.
No reduce particiones ni cambia automáticamente la asignación de réplicas de
un tópico existente. Cambiar el número de particiones puede alterar la
distribución de claves, por lo que debe planificarse en un entorno con datos.
Este comportamiento corresponde a la
[configuración de tópicos de Spring Kafka](https://docs.spring.io/spring-kafka/reference/kafka/configuring-topics.html).

## API administrativa

La API sigue el criterio de RabbitAdmin: las mutaciones se limitan a nombres
`demo.*`. Los seis tópicos de negocio se pueden consultar, pero sus altas y
bajas por HTTP devuelven 403. Los tópicos internos y otros nombres no se
exponen en el listado. La API local escucha en `127.0.0.1`; Docker publica el
puerto solamente en loopback y Kubernetes usa un Service interno.

| Método | Ruta | Respuesta |
| --- | --- | --- |
| GET | `/api/kafka/topics` | 200 con nombres de tópicos de aplicación y `demo.*` existentes. |
| GET | `/api/kafka/topics/{name}` | 200 con particiones, líder, réplicas y réplicas sincronizadas. |
| POST | `/api/kafka/topics` | 201 al crear un tópico `demo.*`. |
| DELETE | `/api/kafka/topics/{name}` | 204 al aceptar la eliminación de un tópico `demo.*`. |

Ejemplo de creación:

```json
{"name":"demo.prueba","partitions":3,"replicas":1}
```

Se validan nombres de hasta 249 caracteres, entre 1 y 100 particiones y entre
1 y 10 réplicas. La API devuelve 400 para solicitudes inválidas, 403 para
recursos protegidos o falta de permisos, 404 para tópicos inexistentes,
409 para duplicados y 503 si no puede completar la operación con Kafka.
Las respuestas de error no incluyen direcciones del broker ni excepciones
internas. Kafka elimina tópicos de forma asíncrona: un 204 confirma que el
broker aceptó la petición, y la desaparición del tópico puede tardar.

## Ejecución local

Con Docker Desktop abierto, ejecutar desde la raíz:

```powershell
docker compose --env-file .env.example up -d --build --wait kafkaadmin
./scripts/test-kafkaadmin.ps1
docker compose --env-file .env.example up -d kafka-ui
```

El primer comando levanta Kafka y su administrador. El backend puede arrancar
cuando `kafkaadmin` esté saludable. Kafka UI continúa en
`http://localhost:8090`; la API está en
`http://localhost:8083/api/kafka/topics`.
Para usar valores propios de `.env`, omitir `--env-file .env.example`.

Para ejecutar el administrador en el equipo, levantar solamente `kafka` en
Compose y ejecutar `./mvnw.cmd spring-boot:run` dentro de
`CarnivarioKafkaAdmin`. El bootstrap por defecto es `localhost:9092`;
`KAFKA_BOOTSTRAP_SERVERS` permite apuntarlo a otro broker. En Docker se utiliza
`kafka:29092`. La configuración SSL/SASL se puede suministrar mediante las
propiedades estándar `spring.kafka.*` de Spring Boot.

Si Kafka no está disponible durante la provisión, KafkaAdmin falla al arrancar
en lugar de presentar la topología como preparada. Compose reintenta el
proceso mediante su política de reinicio.

Compose guarda los datos Kafka en el volumen `kafka_data`, con
`KAFKA_LOG_DIRS=/var/lib/kafka/data/logs`. Para migrar un contenedor anterior
que usa `/tmp/kafka-logs`, construir primero la nueva imagen del administrador
y ejecutar `./scripts/migrate-kafka-storage.ps1` antes de recrear el broker.
El script conserva un respaldo en `backend/target/kafka-backup-*`, rechaza
sobreescribir datos del volumen y compara los offsets antes y después.

Compose y Kubernetes usan `/api/kafka/health/readiness`: devuelve 200 solo
si existen los seis tópicos con particiones, réplicas y líderes disponibles;
de lo contrario devuelve 503. También comprueba la compatibilidad de las
particiones de restock y del DLT de pedidos. Una tarea cada 30 segundos
reintenta provisionar tópicos faltantes sin reiniciar el servicio. Se pueden
configurar `app.kafka.reconcile.initial-delay-ms` y `app.kafka.reconcile.delay-ms`.
La recuperación crea tópicos vacíos si fueron eliminados; los mensajes solo
se conservan mediante el volumen o un respaldo.

## Kubernetes y publicación de imagen

`k8s/kafka/kafka.yaml` declara un broker KRaft de desarrollo con almacenamiento
persistente; `k8s/kafka/kafkaadmin.yaml` declara el administrador y su Service
interno en 8083. Ambos forman parte de `k8s/kafka/kustomization.yaml` (se aplica con `kubectl apply -k k8s/kafka`).
El administrador usa `kafka:9092`, y el backend desplegado en ese namespace
debe usar el mismo bootstrap. Iniciar el backend después de la disponibilidad
del administrador.

El namespace `carnivario`, el secreto `rabbitmq-credentials` requerido por los
manifiestos existentes de RabbitMQ y una clase de almacenamiento para los PVC
deben estar disponibles. El broker de un nodo y una réplica está pensado para
desarrollo. Para usar un cluster Kafka existente, omitir `kafka.yaml` y cambiar
el bootstrap en el Deployment de KafkaAdmin y en el backend.

La publicación automática por push está temporalmente desactivada en todos
los workflows de imágenes del proyecto. El workflow
`.github/workflows/docker-publish-kafkaadmin.yml` conserva tests en pull requests
y permite publicar `<usuario>/carnivario-kafkaadmin:<sha>` mediante ejecución
manual (`workflow_dispatch`); `latest` corresponde a `main`. Usa los mismos secretos
`DOCKERHUB_USERNAME` y `DOCKERHUB_TOKEN` que RabbitAdmin. En pull requests solo
ejecuta pruebas. Ajustar `newName` en Kustomize al usuario que publica la imagen.

## Pruebas

```powershell
./CarnivarioKafkaAdmin/mvnw.cmd -f CarnivarioKafkaAdmin/pom.xml verify
./backend/mvnw.cmd -f backend/pom.xml test
./scripts/test-kafkaadmin.ps1
```

La suite del administrador cubre provisión de tópicos, reinicialización,
metadatos reales, ciclo `demo.*`, validación, restricciones y traducción de
errores del broker. Usa Kafka KRaft embebido sin requerir Docker. En Windows
se omite el caso que elimina un tópico embebido por el bloqueo de archivos
abiertos; el script HTTP lo prueba contra Kafka en Docker. En Linux/CI se
ejecuta también ese caso embebido.

El script HTTP comprueba los seis tópicos y sus metadatos, las restricciones
sobre tópicos de negocio, creación, lectura y eliminación de un tópico demo
temporal, duplicados, nombres inexistentes y solicitudes inválidas. Elimina
el tópico temporal al terminar y acepta `-BaseUrl`, `-ExpectedPartitions` y
`-ExpectedReplicas` para otros entornos.

Los reintentos y el DLT conservados en `KafkaConfig` corresponden al contenedor
por defecto que usa auditoría. El consumidor de reposición tiene su propia
factoría y no hereda ese handler. Separar la administración no cambia esa
política existente de notificaciones.

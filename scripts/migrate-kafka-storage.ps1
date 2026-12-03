param([string]$EnvFile = '.env.example')

$ErrorActionPreference = 'Stop'
function Invoke-DockerChecked {
    # Windows PowerShell trata el progreso de Docker en stderr como ErrorRecord.
    # El resultado real se determina por el codigo de salida del proceso.
    $ErrorActionPreference = 'Continue'
    & docker @args 2>&1 | ForEach-Object {
        if ($_ -is [System.Management.Automation.ErrorRecord]) { Write-Host $_.ToString() }
        else { $_ }
    }
    if ($LASTEXITCODE -ne 0) { throw "Docker fallo: $($args -join ' ')" }
}

$projectRoot = Split-Path -Parent $PSScriptRoot
Push-Location $projectRoot
try {
    $config = (Invoke-DockerChecked compose --env-file $EnvFile config --format json) | ConvertFrom-Json
    $volumeName = $config.volumes.kafka_data.name
    if (-not $volumeName) { throw 'Falta el volumen kafka_data en compose.yaml' }
    $containerId = Invoke-DockerChecked compose --env-file $EnvFile ps -a -q kafka
    if (-not $containerId) { throw 'No hay un contenedor Kafka existente que migrar' }
    $container = (Invoke-DockerChecked inspect $containerId | ConvertFrom-Json)[0]
    if ($container.Config.Env -contains 'KAFKA_LOG_DIRS=/var/lib/kafka/data/logs' -and
            ($container.Mounts | Where-Object { $_.Name -eq $volumeName })) {
        Write-Host 'Kafka ya usa el volumen persistente.'
        return
    }

    $backupPath = Join-Path $projectRoot ('backend/target/kafka-backup-' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
    New-Item -ItemType Directory -Path $backupPath | Out-Null
    if ($container.State.Running) {
        Invoke-DockerChecked exec $containerId /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --describe |
            Set-Content (Join-Path $backupPath 'topics-before.txt')
        Invoke-DockerChecked exec $containerId /opt/kafka/bin/kafka-get-offsets.sh --bootstrap-server localhost:9092 |
            Set-Content (Join-Path $backupPath 'offsets-before.txt')
    }
    Invoke-DockerChecked compose --env-file $EnvFile stop kafkaadmin kafka
    # Copia coherente con el broker detenido. Conserva la copia local para recuperación.
    Invoke-DockerChecked cp "${containerId}:/tmp/kafka-logs" (Join-Path $backupPath 'logs')
    Invoke-DockerChecked volume create --label "com.docker.compose.project=$($config.name)" `
        --label 'com.docker.compose.volume=kafka_data' $volumeName | Out-Null
    $backupMount = 'type=bind,source=' + (Join-Path $backupPath 'logs') + ',target=/backup,readonly'
    $dataMount = "type=volume,source=$volumeName,target=/data"
    # Rechaza un destino con datos: nunca sobreescribe un volumen existente.
    Invoke-DockerChecked run --rm --user 0 --entrypoint bash --mount $backupMount --mount $dataMount apache/kafka:4.1.0 `
        -c 'set -e; test ! -e /data/logs; cp -a /backup /data/logs; chown -R 1000:1000 /data/logs'
    Write-Host "Respaldo conservado en $backupPath"
    Invoke-DockerChecked compose --env-file $EnvFile up -d --wait kafkaadmin
    Invoke-DockerChecked compose --env-file $EnvFile exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --describe |
        Set-Content (Join-Path $backupPath 'topics-after.txt')
    Invoke-DockerChecked compose --env-file $EnvFile exec -T kafka /opt/kafka/bin/kafka-get-offsets.sh --bootstrap-server localhost:9092 |
        Set-Content (Join-Path $backupPath 'offsets-after.txt')
    $before = Join-Path $backupPath 'offsets-before.txt'
    if ((Test-Path $before) -and (Compare-Object (Get-Content $before | Sort-Object) `
            (Get-Content (Join-Path $backupPath 'offsets-after.txt') | Sort-Object))) {
        throw "Los offsets cambiaron; revisar los archivos de evidencia en $backupPath"
    }
    Write-Host 'Migracion completada; offsets conservados.'
} finally {
    Pop-Location
}

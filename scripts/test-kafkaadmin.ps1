param(
    [string]$BaseUrl = 'http://localhost:8083',
    [int]$ExpectedPartitions = 3,
    [int]$ExpectedReplicas = 1
)

$ErrorActionPreference = 'Stop'
$readiness = Invoke-RestMethod -Uri "$BaseUrl/api/kafka/health/readiness" -TimeoutSec 15
if ($readiness.status -ne 'UP') { throw 'La topologia Kafka no esta lista' }
$applicationTopics = @(
    'carnivario.pedidos', 'carnivario.pedidos.dlt', 'restock.requested',
    'restock.cancelled', 'plant.listed', 'restock.notification.due'
)

function Assert-Http {
    param([string]$Method, [string]$Path, [int]$ExpectedStatus, [string]$Body = '')
    $request = @{
        Uri = "$BaseUrl/api/kafka/topics$Path"
        Method = $Method
        UseBasicParsing = $true
        TimeoutSec = 20
    }
    if ($Body) {
        $request.ContentType = 'application/json'
        $request.Body = $Body
    }
    try {
        $response = Invoke-WebRequest @request
        $status = [int]$response.StatusCode
        $content = $response.Content
    } catch {
        if ($null -eq $_.Exception.Response) { throw }
        $status = [int]$_.Exception.Response.StatusCode
        $content = ''
    }
    if ($status -ne $ExpectedStatus) {
        throw "$Method $Path : esperado $ExpectedStatus, recibido $status"
    }
    if ($content) { return ($content | ConvertFrom-Json) }
}

$topics = Assert-Http GET '' 200
foreach ($name in $applicationTopics) {
    if ($topics -notcontains $name) { throw "Falta el topico $name" }
    $state = Assert-Http GET "/$name" 200
    if ($state.partitions -ne $ExpectedPartitions) { throw "Particiones incorrectas: $name" }
    foreach ($partition in $state.partitionDetails) {
        if ($partition.replicas.Count -ne $ExpectedReplicas) { throw "Replicas incorrectas: $name" }
    }
    $null = Assert-Http DELETE "/$name" 403
    $null = Assert-Http POST '' 403 (@{name=$name; partitions=1; replicas=1} | ConvertTo-Json)
}

$demoName = "demo.smoke-$([guid]::NewGuid().ToString('N'))"
$demoBody = @{name=$demoName; partitions=2; replicas=1} | ConvertTo-Json
$null = Assert-Http POST '' 201 $demoBody
try {
    $demo = Assert-Http GET "/$demoName" 200
    if ($demo.partitions -ne 2) { throw 'El topico demo debe tener dos particiones' }
    $null = Assert-Http POST '' 409 $demoBody
} finally {
    $null = Assert-Http DELETE "/$demoName" 204
}
$null = Assert-Http GET "/demo.missing-$([guid]::NewGuid().ToString('N'))" 404
$null = Assert-Http DELETE '/__consumer_offsets' 403
$null = Assert-Http POST '' 400 '{"name":"demo.invalid","partitions":0,"replicas":1}'
Write-Host 'OK: seis topicos, particiones y replicas, proteccion, ciclo demo y errores HTTP.'

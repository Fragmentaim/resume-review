param([ValidateSet('up', 'down', 'build')][string]$Action = 'up')

$ErrorActionPreference = 'Stop'
Push-Location -LiteralPath $PSScriptRoot
try {
    if (-not (Test-Path deploy/.env -PathType Leaf)) {
        throw 'Configure deploy/.env first. See README.md.'
    }

    $compose = @('compose', '-p', 'jianping-local', '--env-file', 'deploy/.env',
                 '-f', 'deploy/compose.yaml', '-f', 'deploy/compose.local.yaml')
    if ($Action -eq 'down') {
        docker @compose down
        if ($LASTEXITCODE) { throw 'Compose shutdown failed.' }
        return
    }

    $platform = docker info --format '{{.OSType}}'
    if ($LASTEXITCODE -or $platform -ne 'linux') {
        throw 'Start Docker Desktop in Linux container mode.'
    }

    $images = docker image ls --format '{{.Repository}}:{{.Tag}}'
    if ($LASTEXITCODE) { throw 'Cannot list Docker images.' }
    if ($Action -eq 'build' -or $images -notcontains 'jp-local-team:latest') {
        docker build -f deploy/local/team.Dockerfile -t jp-local-team sandbox
        if ($LASTEXITCODE) { throw 'Sandbox build failed.' }
    }

    $options = @('up', '-d', '--wait')
    $missing = 'jp-local-app', 'jp-local-web', 'jp-local-launcher' | Where-Object { $images -notcontains "${_}:latest" }
    if ($missing -or $Action -eq 'build') { $options += '--build' }
    docker @compose @options
    if ($LASTEXITCODE) { throw 'Compose startup failed.' }
    $address = docker @compose port web 80
    if ($LASTEXITCODE) { throw 'Cannot find the web port.' }
    Write-Output "http://$address"
} finally {
    Pop-Location
}

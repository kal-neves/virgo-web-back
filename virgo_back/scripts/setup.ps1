[CmdletBinding()]
param(
    [string]$JavaHome,
    [string]$PsqlPath,
    [ValidateRange(1, 65535)][int]$DatabasePort = 5432,
    [ValidatePattern('^[a-z][a-z0-9_]{0,62}$')][string]$DatabaseName = 'virgo',
    [ValidatePattern('^[a-z][a-z0-9_]{0,62}$')][string]$DatabaseUser = 'virgo_dev',
    [string]$AdminUser = 'postgres',
    [ValidateRange(1, 65535)][int]$HttpsPort = 8443,
    [switch]$TestsOnly,
    [switch]$SkipTests
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
if ($env:OS -ne 'Windows_NT') { throw 'Este script usa a protecao de credenciais do Windows' }
$moduleRoot = Split-Path $PSScriptRoot -Parent
$configDir = Join-Path $env:USERPROFILE '.virgo-dev'
$configFile = Join-Path $configDir 'environment.clixml'
$wrapper = Join-Path $moduleRoot 'mvnw.cmd'

function Invoke-Maven([string[]]$Arguments) {
    Push-Location $moduleRoot
    try {
        & $wrapper @Arguments
        if ($LASTEXITCODE -ne 0) { throw "Maven terminou com codigo $LASTEXITCODE" }
    } finally { Pop-Location }
}

function New-LocalSecret {
    $bytes = New-Object byte[] 24
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return ([BitConverter]::ToString($bytes)).Replace('-', '').ToLowerInvariant()
}

function Invoke-Sql([string]$Sql, [string]$UserName, [string]$Database, [string]$Password) {
    $previousPassword = $env:PGPASSWORD
    $previousTimeout = $env:PGCONNECT_TIMEOUT
    try {
        $env:PGPASSWORD = $Password
        $env:PGCONNECT_TIMEOUT = '10'
        $result = $Sql | & $PsqlPath -X -w -h localhost -p $DatabasePort -U $UserName -d $Database -v ON_ERROR_STOP=1 -At
        if ($LASTEXITCODE -ne 0) { throw 'Falha no PostgreSQL. Confira servico, porta e credenciais' }
        return $result
    } finally {
        $env:PGPASSWORD = $previousPassword
        $env:PGCONNECT_TIMEOUT = $previousTimeout
    }
}

if (!$JavaHome) { $JavaHome = $env:JAVA_HOME }
if (!$JavaHome) {
    $javaCommand = Get-Command java.exe -ErrorAction SilentlyContinue
    if ($javaCommand) {
        $settings = & $javaCommand.Source -XshowSettings:properties -version 2>&1 | Out-String
        if ($settings -match 'java.home\s*=\s*([^\r\n]+)') { $JavaHome = $Matches[1].Trim() }
    }
}
if (!$JavaHome -or !(Test-Path (Join-Path $JavaHome 'bin/javac.exe'))) {
    throw 'Instale o JDK 25 e informe -JavaHome ou JAVA_HOME. Consulte o README'
}
$javacVersion = & (Join-Path $JavaHome 'bin/javac.exe') -version 2>&1 | Out-String
if ($LASTEXITCODE -ne 0 -or $javacVersion -notmatch 'javac 25(?:\.|\s)') { throw 'O projeto exige JDK 25' }
$env:JAVA_HOME = (Resolve-Path $JavaHome).Path
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
Invoke-Maven @('-version')

if ($TestsOnly) {
    if ($SkipTests) { throw 'Nao combine -TestsOnly com -SkipTests' }
    Invoke-Maven @('-DexcludedGroups=pje-live', 'clean', 'test')
    return
}

if (!$PsqlPath) {
    $psqlCommand = Get-Command psql.exe -ErrorAction SilentlyContinue
    if ($psqlCommand) { $PsqlPath = $psqlCommand.Source }
    elseif (Test-Path "$env:ProgramFiles\PostgreSQL") {
        $PsqlPath = Get-ChildItem "$env:ProgramFiles\PostgreSQL\*\bin\psql.exe" |
            Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
    }
}
if (!$PsqlPath -or !(Test-Path -LiteralPath $PsqlPath)) {
    throw 'Instale e inicie o PostgreSQL. Informe -PsqlPath se psql.exe nao estiver no PATH'
}

New-Item -ItemType Directory -Force -Path $configDir | Out-Null
if (Test-Path -LiteralPath $configFile) {
    $config = Import-Clixml -LiteralPath $configFile
    if ($config.DatabasePort -ne $DatabasePort -or $config.DatabaseName -ne $DatabaseName -or $config.DatabaseUser -ne $DatabaseUser) {
        throw 'Os parametros diferem da configuracao salva em .virgo-dev. Use os mesmos parametros para reutiliza-la'
    }
} else {
    $config = [pscustomobject]@{
        JavaHome = $env:JAVA_HOME
        DatabasePort = $DatabasePort
        DatabaseName = $DatabaseName
        DatabaseUser = $DatabaseUser
        DatabaseCredential = [pscredential]::new($DatabaseUser, (ConvertTo-SecureString (New-LocalSecret) -AsPlainText -Force))
        HttpsPort = $HttpsPort
        KeyStore = Join-Path $configDir 'localhost.p12'
        KeyStoreCredential = [pscredential]::new('keystore', (ConvertTo-SecureString (New-LocalSecret) -AsPlainText -Force))
    }
    if (Test-Path -LiteralPath $config.KeyStore) {
        throw 'localhost.p12 ja existe sem configuracao salva. Preserve o arquivo e use a configuracao manual do README'
    }
}
$admin = Get-Credential -UserName $AdminUser -Message 'Administrador do PostgreSQL local para criar usuario e banco'
if (!$admin) { throw 'Configuracao cancelada' }
$adminPassword = $admin.GetNetworkCredential().Password
try {
    $roleExists = Invoke-Sql "SELECT 1 FROM pg_roles WHERE rolname = '$DatabaseUser';" $admin.UserName 'postgres' $adminPassword
    $databaseExists = Invoke-Sql "SELECT 1 FROM pg_database WHERE datname = '$DatabaseName';" $admin.UserName 'postgres' $adminPassword
    if ($roleExists -and !(Test-Path -LiteralPath $configFile)) {
        $existing = Get-Credential -UserName $DatabaseUser -Message 'Senha do usuario de desenvolvimento existente, que nao sera alterada'
        if (!$existing -or $existing.UserName -ne $DatabaseUser) { throw 'Informe o usuario de desenvolvimento solicitado' }
        $config.DatabaseCredential = $existing
    }
    $config | Export-Clixml -LiteralPath $configFile
    if (!$roleExists) {
        $password = $config.DatabaseCredential.GetNetworkCredential().Password.Replace("'", "''")
        Invoke-Sql "SET standard_conforming_strings = on; CREATE ROLE $DatabaseUser LOGIN PASSWORD '$password';" $admin.UserName 'postgres' $adminPassword | Out-Null
    }
    if (!$databaseExists) {
        Invoke-Sql "CREATE DATABASE $DatabaseName OWNER $DatabaseUser;" $admin.UserName 'postgres' $adminPassword | Out-Null
    }
} finally { $adminPassword = $null; $admin = $null; $password = $null }

Invoke-Sql 'SELECT 1;' $DatabaseUser $DatabaseName $config.DatabaseCredential.GetNetworkCredential().Password | Out-Null
$config.JavaHome = $env:JAVA_HOME
$config.HttpsPort = $HttpsPort
$config | Export-Clixml -LiteralPath $configFile
if (!(Test-Path -LiteralPath $config.KeyStore)) {
    $previousKeyPassword = $env:VIRGO_SETUP_KEY_PASSWORD
    try {
        $env:VIRGO_SETUP_KEY_PASSWORD = $config.KeyStoreCredential.GetNetworkCredential().Password
        & (Join-Path $env:JAVA_HOME 'bin/keytool.exe') -genkeypair -alias virgo-local -keyalg RSA -keysize 2048 -storetype PKCS12 -keystore $config.KeyStore -storepass:env VIRGO_SETUP_KEY_PASSWORD -validity 365 -dname 'CN=localhost' -ext 'SAN=dns:localhost,ip:127.0.0.1'
        if ($LASTEXITCODE -ne 0) { throw 'Falha ao gerar certificado local' }
    } finally { $env:VIRGO_SETUP_KEY_PASSWORD = $previousKeyPassword }
}

if (!$SkipTests) { Invoke-Maven @('-DexcludedGroups=pje-live', 'clean', 'test') }
else { Invoke-Maven @('-DskipTests', 'package') }
Write-Host "Configuracao salva em $configFile"
Write-Host 'As senhas sao protegidas pelo Windows e so podem ser lidas pelo mesmo usuario nesta maquina'
Write-Host 'Para iniciar: .\scripts\dev.ps1'
Write-Host "Endereco: https://localhost:$HttpsPort/api/sessao/csrf"
Write-Host 'Aceite o certificado de desenvolvimento no cliente. As migracoes serao aplicadas ao iniciar a aplicacao'

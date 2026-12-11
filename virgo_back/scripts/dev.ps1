[CmdletBinding()]
param([switch]$LoadOnly)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$configFile = Join-Path $env:USERPROFILE '.virgo-dev/environment.clixml'
if (!(Test-Path -LiteralPath $configFile)) { throw 'Execute .\scripts\setup.ps1 primeiro' }
$config = Import-Clixml -LiteralPath $configFile
$env:JAVA_HOME = $config.JavaHome
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
$env:SPRING_DATASOURCE_URL = "jdbc:postgresql://localhost:$($config.DatabasePort)/$($config.DatabaseName)"
$env:SPRING_DATASOURCE_USERNAME = $config.DatabaseUser
$env:SPRING_DATASOURCE_PASSWORD = $config.DatabaseCredential.GetNetworkCredential().Password
$env:SERVER_PORT = [string]$config.HttpsPort
$env:SERVER_SSL_ENABLED = 'true'
$env:SERVER_SSL_KEY_STORE = ([Uri]$config.KeyStore).AbsoluteUri
$env:SERVER_SSL_KEY_STORE_TYPE = 'PKCS12'
$env:SERVER_SSL_KEY_ALIAS = 'virgo-local'
$env:SERVER_SSL_KEY_STORE_PASSWORD = $config.KeyStoreCredential.GetNetworkCredential().Password
if ($LoadOnly) {
    Write-Host 'Variaveis carregadas neste processo. Inicie a IDE ou a aplicacao a partir deste terminal'
    return
}
Push-Location (Split-Path $PSScriptRoot -Parent)
try {
    & .\mvnw.cmd spring-boot:run
    if ($LASTEXITCODE -ne 0) { throw "Maven terminou com codigo $LASTEXITCODE" }
} finally { Pop-Location }

param(
    [ValidateSet('run','test','package','verify')][string]$Action = 'run',
    [string]$Profile = 'sandbox',
    [string]$TestDatabaseUrl = ''
)
$ErrorActionPreference = 'Stop'
$workspaceRoot = Split-Path -Parent $PSScriptRoot
$localJdk = Join-Path $workspaceRoot '.runtime\tools\jdk-21.0.13.1+2'
if (Test-Path -LiteralPath (Join-Path $localJdk 'bin\java.exe')) {
    $env:JAVA_HOME = $localJdk
    $env:PATH = (Join-Path $localJdk 'bin') + ';' + $env:PATH
}
if (-not (Get-Command java -ErrorAction SilentlyContinue)) { throw '需要安装 Java 21，并设置 JAVA_HOME' }
$javaVersion = (& java -version 2>&1 | Out-String)
if ($javaVersion -notmatch 'version "(21|2[2-9]|[3-9][0-9])\.') { throw '请使用 Java 21 或以上版本' }
$maven = Get-Command mvn.cmd -ErrorAction SilentlyContinue
if (-not $maven) { throw '需要 Maven 3.8.8 或以上版本，并加入 PATH' }
Push-Location (Join-Path $workspaceRoot 'backend')
try {
    if ($TestDatabaseUrl) { $env:TEST_DATABASE_URL = $TestDatabaseUrl }
    switch ($Action) {
        'run' { & $maven.Source -B -ntp "-Dspring-boot.run.profiles=$Profile" spring-boot:run }
        'test' { & $maven.Source -B -ntp test }
        'package' { & $maven.Source -B -ntp package }
        'verify' { & $maven.Source -B -ntp verify }
    }
    if ($LASTEXITCODE -ne 0) { throw "后端 $Action 失败，退出码 $LASTEXITCODE" }
} finally { Pop-Location }

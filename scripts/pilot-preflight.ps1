param([Parameter(Mandatory=$true)][string]$BaseUrl)
$ErrorActionPreference='Stop'
$pilotUri=[Uri]$BaseUrl
if ($pilotUri.Scheme -ne 'https' -and $pilotUri.Host -notin @('127.0.0.1','localhost','::1')) { throw '远程试点必须使用 HTTPS' }
if ($pilotUri.UserInfo) { throw 'URL 不允许包含凭据' }
$pilotBase=$BaseUrl.TrimEnd('/')
$health=Invoke-RestMethod -Uri "$pilotBase/api/v1/health" -TimeoutSec 10
$readiness=Invoke-RestMethod -Uri "$pilotBase/actuator/health" -TimeoutSec 10
$pilotChecks=[ordered]@{
    applicationUp=($health.status -eq 'UP')
    dependenciesUp=($readiness.status -eq 'UP')
    externalCommerceConfigured=($health.commerceMode -eq 'HTTP')
    modelConfigured=($health.modelEnabled -eq $true)
    milvusConfigured=($health.knowledgeMode -eq 'milvus')
    https=($pilotUri.Scheme -eq 'https')
}
[ordered]@{checkedAt=[DateTime]::UtcNow.ToString('o');baseUrl=$pilotUri.GetLeftPart([UriPartial]::Authority);checks=$pilotChecks;productionAccepted=$false;note='仅只读配置与健康探测；商户授权、渠道账单、回调、故障恢复和业务验收需另行执行。'} | ConvertTo-Json -Depth 5
if($pilotChecks.Values -contains $false){exit 2}

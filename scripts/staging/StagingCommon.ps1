# 스테이징 기동·종료 스크립트가 함께 쓰는 설정과 함수.
# 운영 서버·운영 DNS를 건드리지 못하도록 대상 값을 여기서 고정하고, 실행할 때마다 다시 확인한다.
$ErrorActionPreference = 'Stop'

# AWS 자격 증명: aws login 임시 자격 증명 → 변경용 역할(1시간). 장기 액세스 키는 쓰지 않는다.
# 필요 권한: 스테이징 시작·중지, 스테이징 네트워크 인터페이스 공인 IP, 사전 정의 SSM 문서.
$PrevAwsProfile = $env:AWS_PROFILE   # 스크립트가 끝나면 Start/Stop 스크립트가 되돌린다
if (-not $env:CHAEKDOJANG_STAGING_PROFILE) { $env:CHAEKDOJANG_STAGING_PROFILE = 'chaekdojang-ai-ops' }
$env:AWS_PROFILE = $env:CHAEKDOJANG_STAGING_PROFILE

$Staging = [ordered]@{
  Region       = 'ap-northeast-2'
  InstanceId   = 'i-0b22c9c04390abada'
  InstanceName = 'chaekdojang-api-staging'   # EC2 Name 태그가 이 값이 아니면 중단
  Zone         = 'chaekdojang.com'
  RecordName   = 'staging-api.chaekdojang.com'
  HealthUrl    = 'https://staging-api.chaekdojang.com/actuator/health/readiness'
  Workflow     = 'deploy-staging.yml'         # chaekdojang-api 저장소의 스테이징 배포 워크플로
  Repo         = 'hyesug/chaekdojang-api'
}
# 절대 바꾸면 안 되는 이름(운영). 실수로 대상이 바뀌면 바로 멈춘다.
$ProtectedRecords = @('chaekdojang.com', 'www.chaekdojang.com', 'api.chaekdojang.com')

$TokenPath = Join-Path $env:LOCALAPPDATA 'chaekdojang\cloudflare-dns-token.dpapi'

function Write-Step($msg) { Write-Host "==> $msg" -ForegroundColor Cyan }

function Assert-StagingTarget {
  if ($ProtectedRecords -contains $Staging.RecordName) { throw "운영 DNS 이름은 다룰 수 없습니다: $($Staging.RecordName)" }
  if ($Staging.RecordName -notlike 'staging-*') { throw "스테이징 레코드가 아닙니다: $($Staging.RecordName)" }
  $name = aws ec2 describe-instances --region $Staging.Region --instance-ids $Staging.InstanceId `
    --query 'Reservations[0].Instances[0].Tags[?Key==`Name`].Value|[0]' --output text
  if ($LASTEXITCODE -ne 0) { throw 'EC2 조회 실패(AWS 자격 증명을 확인하세요)' }
  if ($name -ne $Staging.InstanceName) { throw "대상 인스턴스 이름이 다릅니다: $name" }
}

# Cloudflare API 토큰: 'Zone.DNS 편집' 권한을 chaekdojang.com 한 곳에만 준 토큰을 쓴다.
# Windows DPAPI로 현재 사용자만 풀 수 있게 저장하고, 화면·로그에는 출력하지 않는다.
function Get-CloudflareToken {
  if (-not (Test-Path $TokenPath)) { throw "Cloudflare 토큰이 없습니다. 먼저 Set-StagingCloudflareToken.ps1 을 실행하세요." }
  $secure = Get-Content $TokenPath | ConvertTo-SecureString
  return [System.Net.NetworkCredential]::new('', $secure).Password
}

function Invoke-Cloudflare($Method, $Path, $Body) {
  $headers = @{ Authorization = "Bearer $(Get-CloudflareToken)" }
  $params = @{ Method = $Method; Uri = "https://api.cloudflare.com/client/v4$Path"; Headers = $headers; ContentType = 'application/json' }
  if ($Body) { $params.Body = ($Body | ConvertTo-Json -Compress) }
  $res = Invoke-RestMethod @params
  if (-not $res.success) { throw "Cloudflare API 실패: $($res.errors | ConvertTo-Json -Compress)" }
  return $res.result
}

function Get-ZoneId {
  $zones = Invoke-Cloudflare GET "/zones?name=$($Staging.Zone)"
  if (@($zones).Count -ne 1) { throw "Cloudflare 영역을 찾지 못했습니다: $($Staging.Zone)" }
  return $zones[0].id
}

function Get-StagingRecords($ZoneId) {
  return @(Invoke-Cloudflare GET "/zones/$ZoneId/dns_records?type=A&name=$($Staging.RecordName)")
}

# 레코드를 지운 뒤, Cloudflare 권한 서버와 공용 DNS에서 이 이름이 더 이상 조회되지 않는지 확인한다.
function Wait-DnsGone([int]$TimeoutSec = 600) {
  $ns = (Resolve-DnsName $Staging.Zone -Type NS -DnsOnly | Where-Object Type -eq 'NS').NameHost
  $servers = @($ns) + @('1.1.1.1', '8.8.8.8')
  $deadline = (Get-Date).AddSeconds($TimeoutSec)
  do {
    $still = @()
    foreach ($s in $servers) {
      try {
        $a = Resolve-DnsName $Staging.RecordName -Type A -Server $s -DnsOnly -QuickTimeout -ErrorAction Stop | Where-Object Type -eq 'A'
        if ($a) { $still += $s }
      } catch { }
    }
    if ($still.Count -eq 0) { return $true }
    Write-Host "   아직 조회됨: $($still -join ', ') (30초 뒤 다시 확인)"
    Start-Sleep 30
  } while ((Get-Date) -lt $deadline)
  return $false
}

function Wait-DnsPointsTo($Ip, [int]$TimeoutSec = 600) {
  $deadline = (Get-Date).AddSeconds($TimeoutSec)
  do {
    $ok = $true
    foreach ($s in '1.1.1.1', '8.8.8.8') {
      try {
        $a = (Resolve-DnsName $Staging.RecordName -Type A -Server $s -DnsOnly -QuickTimeout -ErrorAction Stop | Where-Object Type -eq 'A').IPAddress
        if ($a -notcontains $Ip) { $ok = $false }
      } catch { $ok = $false }
    }
    if ($ok) { return $true }
    Start-Sleep 20
  } while ((Get-Date) -lt $deadline)
  return $false
}

# SSM으로 스테이징 서버에서 "사전 정의 문서"만 실행하고 결과를 돌려준다(임의 셸 명령은 쓰지 않는다).
# 변경용 역할(chaekdojang-ai-operator)은 AWS-RunShellScript 를 쓸 수 없다.
function Invoke-StagingDocument([string]$Document, [hashtable]$Parameters, [int]$TimeoutSec = 600) {
  $json = @{}; foreach ($k in $Parameters.Keys) { $json[$k] = @($Parameters[$k]) }
  $file = New-TemporaryFile
  try {
    Set-Content -Path $file -Value ($json | ConvertTo-Json -Compress) -Encoding ascii
    $id = aws ssm send-command --region $Staging.Region --instance-ids $Staging.InstanceId `
      --document-name $Document --comment 'staging-up' --parameters "file://$file" `
      --query Command.CommandId --output text
    if ($LASTEXITCODE -ne 0) { throw "SSM 문서 실행 요청 실패: $Document" }
  } finally { Remove-Item $file -ErrorAction SilentlyContinue }
  $deadline = (Get-Date).AddSeconds($TimeoutSec)
  do {
    Start-Sleep 5
    $st = aws ssm get-command-invocation --region $Staging.Region --command-id $id --instance-id $Staging.InstanceId --query Status --output text 2>$null
  } while (($st -in @('Pending', 'InProgress', 'Delayed', '')) -and ((Get-Date) -lt $deadline))
  $out = aws ssm get-command-invocation --region $Staging.Region --command-id $id --instance-id $Staging.InstanceId --query StandardOutputContent --output text
  return [pscustomobject]@{ Status = $st; Output = $out }
}

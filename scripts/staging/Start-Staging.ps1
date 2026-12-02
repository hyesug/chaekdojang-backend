# 스테이징을 켜고, 새 공인 IP로 Cloudflare DNS를 맞추고, 인증서 확인 후 스테이징 배포까지 한다.
# 사용법: .\scripts\staging\Start-Staging.ps1 [-Ref staging] [-SkipDeploy]
#   -Ref        배포할 브랜치(기본 staging)
#   -SkipDeploy 서버·DNS·인증서까지만 하고 배포는 건너뜀
# 운영 서버·운영 DNS는 건드리지 않는다(StagingCommon.ps1 의 고정 대상 + 실행 시 재확인).
param(
  [string]$Ref = 'staging',
  [switch]$SkipDeploy
)
. "$PSScriptRoot\StagingCommon.ps1"

Write-Step '대상 확인'
Assert-StagingTarget
$zoneId = Get-ZoneId   # 토큰이 없으면 서버를 켜기 전에 여기서 멈춘다

Write-Step '스테이징 EC2 시작'
aws ec2 start-instances --region $Staging.Region --instance-ids $Staging.InstanceId --output text | Out-Null
aws ec2 wait instance-running --region $Staging.Region --instance-ids $Staging.InstanceId
if ($LASTEXITCODE -ne 0) { throw 'EC2 시작 대기 실패' }

$ip = aws ec2 describe-instances --region $Staging.Region --instance-ids $Staging.InstanceId `
  --query 'Reservations[0].Instances[0].PublicIpAddress' --output text
if ($ip -eq 'None' -or -not $ip) {
  # 고정 IP를 뗀 뒤 처음 켤 때 자동 공인 IP가 꺼져 있으면, 스테이징 네트워크 인터페이스에만 켠다.
  Write-Step '공인 IP 없음 → 스테이징 네트워크 인터페이스의 자동 공인 IP 켜기'
  $eni = aws ec2 describe-instances --region $Staging.Region --instance-ids $Staging.InstanceId `
    --query 'Reservations[0].Instances[0].NetworkInterfaces[?Attachment.DeviceIndex==`0`].NetworkInterfaceId|[0]' --output text
  aws ec2 modify-network-interface-attribute --region $Staging.Region --network-interface-id $eni --associate-public-ip-address
  for ($i = 0; $i -lt 12 -and ($ip -eq 'None' -or -not $ip); $i++) {
    Start-Sleep 5
    $ip = aws ec2 describe-instances --region $Staging.Region --instance-ids $Staging.InstanceId `
      --query 'Reservations[0].Instances[0].PublicIpAddress' --output text
  }
  if ($ip -eq 'None' -or -not $ip) { throw '공인 IP를 받지 못했습니다. 콘솔에서 네트워크 설정을 확인하세요(서버는 켜진 상태).' }
}
Write-Host '   공인 IP 할당 확인'   # IP 값은 출력하지 않는다

Write-Step 'Cloudflare DNS 갱신(DNS only, TTL 60)'
$body = @{ type = 'A'; name = $Staging.RecordName; content = $ip; ttl = 60; proxied = $false; comment = 'Start-Staging.ps1 자동 관리' }
$records = Get-StagingRecords $zoneId
if ($records.Count -gt 1) { throw "같은 이름의 A 레코드가 $($records.Count)개입니다. 대시보드에서 정리 후 다시 실행하세요." }
if ($records.Count -eq 1) { $null = Invoke-Cloudflare PUT "/zones/$zoneId/dns_records/$($records[0].id)" $body }
else { $null = Invoke-Cloudflare POST "/zones/$zoneId/dns_records" $body }

Write-Step 'DNS 전파 대기'
if (-not (Wait-DnsPointsTo $ip 600)) { throw 'DNS가 10분 안에 새 IP로 바뀌지 않았습니다. 다시 실행하면 이어서 진행합니다.' }

Write-Step '인증서 확인(만료 30일 이내면 갱신)'
$cert = Invoke-StagingCommand @(
  'set -e',
  "exp=`$(sudo openssl x509 -enddate -noout -in /etc/letsencrypt/live/$($Staging.RecordName)/fullchain.pem | cut -d= -f2)",
  'left=$(( ($(date -d "$exp" +%s) - $(date +%s)) / 86400 ))',
  'echo "days_left=$left"',
  'if [ "$left" -lt 30 ]; then sudo certbot renew --cert-name ' + $Staging.RecordName + ' --quiet && sudo systemctl reload nginx && echo renewed; fi'
)
Write-Host "   $($cert.Status) $($cert.Output.Trim())"
if ($cert.Status -ne 'Success') { throw '인증서 확인·갱신 실패. 서버에서 sudo certbot certificates 로 확인하세요.' }

if ($SkipDeploy) { Write-Host '배포는 건너뜀(-SkipDeploy).' -ForegroundColor Yellow; exit 0 }

Write-Step "스테이징 배포 실행($Ref)"
gh workflow run $Staging.Workflow --repo $Staging.Repo --ref $Ref
Start-Sleep 5
$runId = gh run list --repo $Staging.Repo --workflow $Staging.Workflow --limit 1 --json databaseId --jq '.[0].databaseId'
gh run watch $runId --repo $Staging.Repo --exit-status | Out-Null
if ($LASTEXITCODE -ne 0) { Write-Host "배포 실패: gh run view $runId --repo $($Staging.Repo) --log-failed" -ForegroundColor Red; exit 1 }

Write-Step '상태 확인'
for ($i = 0; $i -lt 12; $i++) {
  try { $h = Invoke-RestMethod $Staging.HealthUrl -TimeoutSec 10; if ($h.status -eq 'UP') { break } } catch { }
  Start-Sleep 10
}
if ($h.status -ne 'UP') { throw "health 확인 실패: $($Staging.HealthUrl)" }
Write-Host "스테이징 준비 완료: $($Staging.HealthUrl)" -ForegroundColor Green
Write-Host '다 쓰면 .\scripts\staging\Stop-Staging.ps1 로 끄세요(DNS 먼저 삭제 후 중지).'

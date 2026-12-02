# 스테이징을 끈다. 순서: Cloudflare A 레코드 삭제 → 전파 확인 → EC2 중지.
# 공인 IP는 중지하면 AWS로 돌아가 남에게 갈 수 있으므로, DNS가 그 IP를 가리키지 않게 한 뒤에 끈다.
# 사용법: .\scripts\staging\Stop-Staging.ps1 [-Force]
#   -Force  DNS 전파 확인이 10분 안에 끝나지 않아도 중지(레코드 삭제 자체는 성공한 경우만)
param([switch]$Force)
. "$PSScriptRoot\StagingCommon.ps1"
try {

  Write-Step '대상 확인'
  Assert-StagingTarget
  $zoneId = Get-ZoneId

  Write-Step 'Cloudflare A 레코드 삭제'
  $records = Get-StagingRecords $zoneId
  foreach ($r in $records) {
    if ($r.name -ne $Staging.RecordName) { throw "예상 밖 레코드: $($r.name)" }
    $null = Invoke-Cloudflare DELETE "/zones/$zoneId/dns_records/$($r.id)"
  }
  Write-Host "   삭제 $($records.Count)건"

  Write-Step 'DNS 전파 확인'
  if (-not (Wait-DnsGone 600)) {
    if (-not $Force) { throw 'DNS에서 아직 조회됩니다. 잠시 뒤 다시 실행하거나 -Force 를 쓰세요. 서버는 아직 켜져 있습니다.' }
    Write-Host '   -Force: 전파 미확인 상태로 진행' -ForegroundColor Yellow
  }

  Write-Step '스테이징 EC2 중지'
  aws ec2 stop-instances --region $Staging.Region --instance-ids $Staging.InstanceId --output text | Out-Null
  aws ec2 wait instance-stopped --region $Staging.Region --instance-ids $Staging.InstanceId
  if ($LASTEXITCODE -ne 0) { throw 'EC2 중지 대기 실패' }
  Write-Host '스테이징 중지 완료. 중지 중 비용: EBS 20GB 약 $1.82/월' -ForegroundColor Green
} finally {
  $env:AWS_PROFILE = $PrevAwsProfile   # 이 창의 원래 AWS 프로필로 되돌림
}

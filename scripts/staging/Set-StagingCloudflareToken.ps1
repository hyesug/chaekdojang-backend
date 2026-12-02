# Cloudflare API 토큰을 이 PC의 현재 Windows 사용자만 풀 수 있게(DPAPI) 저장한다. 처음 한 번만 실행한다.
# 토큰 만드는 법: Cloudflare → My Profile → API Tokens → Create Token → "Edit zone DNS" 템플릿
#   → Zone Resources: Include / Specific zone / chaekdojang.com 만 선택 → 만료일 지정 권장.
# 이 스크립트는 토큰을 화면이나 파일에 평문으로 남기지 않는다.
. "$PSScriptRoot\StagingCommon.ps1"

$secure = Read-Host 'Cloudflare API 토큰(입력 내용은 보이지 않습니다)' -AsSecureString
New-Item -ItemType Directory -Force (Split-Path $TokenPath) | Out-Null
$secure | ConvertFrom-SecureString | Set-Content -Path $TokenPath -Encoding ascii
icacls $TokenPath /inheritance:r /grant:r "$($env:USERNAME):(R,W)" | Out-Null

# 권한 확인: 이 영역만 보이는지, DNS 레코드를 읽을 수 있는지
$zoneId = Get-ZoneId
$null = Get-StagingRecords $zoneId
Write-Host "저장 완료. $($Staging.Zone) 영역 DNS 조회 성공." -ForegroundColor Green

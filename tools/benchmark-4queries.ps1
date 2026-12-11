[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$ErrorActionPreference = "Stop"

$repoRoot = Split-Path -Parent $PSScriptRoot
$appDir = Join-Path $repoRoot "app"
$jarPath = Join-Path $appDir "target\search-0.0.1-SNAPSHOT.jar"

if (-not (Test-Path $jarPath)) {
    throw "Jar not found at $jarPath. Run .\mvnw.cmd clean package in app/ first."
}

$proc = Start-Process -FilePath "java" -ArgumentList "-jar", $jarPath, "--server.port=18080" -PassThru -WindowStyle Hidden
try {
    $ready = $false
    for ($i = 0; $i -lt 30; $i++) {
        Start-Sleep -Milliseconds 500
        try {
            $null = Invoke-RestMethod -Uri "http://localhost:18080/" -TimeoutSec 2
            $ready = $true
            break
        } catch {}
    }
    if (-not $ready) { throw "Server failed to start on port 18080" }

    $queries = @("馬里亞納海溝", "清明上河圖", "電競筆電推薦", "三角初華")
    $totalSum = 0
    foreach ($q in $queries) {
        $enc = [Uri]::EscapeDataString($q)
        $resp = Invoke-RestMethod -Uri "http://localhost:18080/api/search?q=$enc" -TimeoutSec 60
        $dt = $resp.debugTrace
        $ai = $resp.aiPreprocess
        $totalSum += $dt.totalElapsedMs
        Write-Output ("=== " + $q + " === total=" + $dt.totalElapsedMs + "ms (ai=" + $dt.aiElapsedMs + ", search=" + $dt.searchElapsedMs + ", score=" + $dt.scoringElapsedMs + ", rank=" + $dt.rankingElapsedMs + ") model=" + $ai.model + " status=" + $ai.status + " effective='" + $ai.effectiveQuery + "' candidates=" + $dt.candidateCount)
        $resp.results | Select-Object -First 3 | ForEach-Object {
            Write-Output ("  #" + $_.rank + " score=" + [Math]::Round($_.score, 1) + " [" + $_.scoreBreakdown.sourceTier + "] fetched=" + $_.fetched + " " + $_.title)
        }
    }
    Write-Output ("AVG_MS=" + [Math]::Round($totalSum / $queries.Count, 1))
} finally {
    if ($proc -and !$proc.HasExited) {
        Stop-Process -Id $proc.Id -Force
    }
}

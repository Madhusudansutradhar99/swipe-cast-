@echo off
setlocal
title SwipeCast Pro — Zero-Install Auto Connect
color 0B
echo.
echo  =======================================================
echo   SwipeCast Pro : Zero-Install Universal Auto-Connector
echo  =======================================================
echo   Works on Mobile Hotspot and Shared Wi-Fi automatically.
echo   Keep SwipeCast Pro app open on your phone.
echo.
set "SWIPECAST_CMD=%~f0"
powershell -NoProfile -ExecutionPolicy Bypass -Command "$s = [IO.File]::ReadAllText($env:SWIPECAST_CMD); $m = '#__SWIPECAST_PS__#'; $p = $s.LastIndexOf($m); if ($p -gt 0) { iex $s.Substring($p + $m.Length) }"
if %errorlevel% neq 0 pause
exit /b
#__SWIPECAST_PS__#
$ErrorActionPreference = 'SilentlyContinue'
$HttpPort = 8787

function Test-PhoneHost([string]$ip, [int]$timeoutMs = 350) {
    try {
        $wc = New-Object System.Net.WebClient
        # Quick TCP probe before HTTP fetch
        $tcp = New-Object System.Net.Sockets.TcpClient
        $ar = $tcp.BeginConnect($ip, $HttpPort, $null, $null)
        if (-not $ar.AsyncWaitHandle.WaitOne($timeoutMs, $false)) {
            $tcp.Close()
            return $null
        }
        $tcp.EndConnect($ar)
        $tcp.Close()
        $body = $wc.DownloadString("http://${ip}:${HttpPort}/ps")
        if ($body -and $body.Contains('SwipeNative')) {
            return $body
        }
    } catch {}
    return $null
}

function Find-PhoneSwipeCast {
    $gateways = New-Object System.Collections.Generic.List[string]
    $prefixes = New-Object System.Collections.Generic.List[string]

    foreach ($ni in [System.Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()) {
        if ($ni.OperationalStatus -ne [System.Net.NetworkInformation.OperationalStatus]::Up) { continue }
        if ($ni.NetworkInterfaceType -eq [System.Net.NetworkInformation.NetworkInterfaceType]::Loopback) { continue }
        $props = $ni.GetIPProperties()
        foreach ($gw in $props.GatewayAddresses) {
            if ($gw.Address.AddressFamily -eq [System.Net.Sockets.AddressFamily]::InterNetwork) {
                $ipStr = $gw.Address.ToString()
                if (-not $gateways.Contains($ipStr)) { $gateways.Add($ipStr) }
            }
        }
        foreach ($ua in $props.UnicastAddresses) {
            if ($ua.Address.AddressFamily -eq [System.Net.Sockets.AddressFamily]::InterNetwork) {
                $ipStr = $ua.Address.ToString()
                if ($ipStr.StartsWith('192.168.') -or $ipStr.StartsWith('10.') -or $ipStr.StartsWith('172.')) {
                    $dot = $ipStr.LastIndexOf('.')
                    if ($dot -gt 0) {
                        $pref = $ipStr.Substring(0, $dot + 1)
                        if (-not $prefixes.Contains($pref)) { $prefixes.Add($pref) }
                    }
                }
            }
        }
    }
    if (-not $gateways.Contains('192.168.43.1')) { $gateways.Add('192.168.43.1') }

    # 1) Fast check: Mobile Hotspot gateway(s)
    foreach ($g in $gateways) {
        $script = Test-PhoneHost $g 300
        if ($script) { return @{ Ip = $g; Script = $script } }
    }

    # 2) Parallel Wi-Fi / LAN /24 scan (async TCP connect across 254 hosts in <0.5s)
    foreach ($pref in $prefixes) {
        $probes = @()
        for ($i = 1; $i -le 254; $i++) {
            $cand = "$pref$i"
            $tcp = New-Object System.Net.Sockets.TcpClient
            $ar = $tcp.BeginConnect($cand, $HttpPort, $null, $null)
            $probes += [pscustomobject]@{ Ip = $cand; Tcp = $tcp; Ar = $ar }
        }
        Start-Sleep -Milliseconds 350
        $openIps = @()
        foreach ($p in $probes) {
            try {
                if ($p.Ar.IsCompleted -and $p.Tcp.Connected) {
                    $openIps += $p.Ip
                }
            } catch {}
            try { $p.Tcp.Close() } catch {}
        }
        foreach ($hit in $openIps) {
            $script = Test-PhoneHost $hit 600
            if ($script) { return @{ Ip = $hit; Script = $script } }
        }
    }
    return $null
}

while ($true) {
    Write-Host "[Scanning Hotspot & Wi-Fi for Phone on port $HttpPort...]" -ForegroundColor Cyan
    $found = Find-PhoneSwipeCast
    if ($found) {
        Write-Host ("Phone found at " + $found.Ip + "! Launching Zero-Install link...") -ForegroundColor Green
        iex $found.Script
        Write-Host "Connection closed. Re-scanning in 2 seconds..." -ForegroundColor Yellow
    } else {
        Write-Host "Phone not found yet. Open SwipeCast Pro on your phone (retrying in 2s)..." -ForegroundColor Yellow
    }
    Start-Sleep -Seconds 2
}

#Requires -Version 5.1
# Перезапуск Bluetooth HID-устройства и Bluetooth-адаптера Windows без удаления пайрингов.
$ErrorActionPreference = 'Continue'

$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = New-Object Security.Principal.WindowsPrincipal($identity)
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    Write-Host 'Run this script as Administrator (right-click the .cmd -> Run as administrator).' -ForegroundColor Red
    exit 1
}

Write-Host 'No pairing records will be removed.' -ForegroundColor Cyan

# 1. Перезапустить HID-узел телефона (Bluetooth HID over Bluetooth).
$hidNodes = @(Get-PnpDevice -PresentOnly -ErrorAction SilentlyContinue | Where-Object {
    $_.InstanceId -like 'BTHENUM\{00001124*4CBB6FD766D5*'
})
if ($hidNodes.Count -gt 0) {
    foreach ($d in $hidNodes) {
        Write-Host ('Restarting HID device: ' + $d.InstanceId)
        & pnputil.exe /restart-device "$($d.InstanceId)"
    }
} else {
    Write-Host 'Phone Bluetooth HID node not found (is the phone paired?).' -ForegroundColor Yellow
}
Start-Sleep -Seconds 2

# 2. Перезапустить Bluetooth-радио (адаптер Realtek / любой USB-адаптер Bluetooth).
$radio = Get-PnpDevice -PresentOnly -Class Bluetooth -ErrorAction SilentlyContinue |
    Where-Object { $_.InstanceId -like 'USB\VID_0BDA&PID_B85B*' } | Select-Object -First 1
if (-not $radio) {
    $radio = Get-PnpDevice -PresentOnly -Class Bluetooth -ErrorAction SilentlyContinue |
        Where-Object { $_.InstanceId -like 'USB\*' -and $_.FriendlyName -notmatch 'Enumerator|Транспорт' } |
        Select-Object -First 1
}
if ($radio) {
    Write-Host ('Restarting Bluetooth adapter: ' + $radio.FriendlyName)
    & pnputil.exe /restart-device "$($radio.InstanceId)"
} else {
    Write-Host 'Bluetooth USB adapter not found; restarting bthserv...' -ForegroundColor Yellow
    Restart-Service bthserv -Force -ErrorAction SilentlyContinue
}
Start-Sleep -Seconds 3

# 3. Убедиться, что Bluetooth включён (WinRT Radio).
try {
    Add-Type -AssemblyName System.Runtime.WindowsRuntime
    $null = [Windows.Devices.Radios.Radio, Windows.Devices.Radios, ContentType=WindowsRuntime]
    $listType = [System.Collections.Generic.IReadOnlyList`1].MakeGenericType([Windows.Devices.Radios.Radio])
    $asTaskOp = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
        $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and
        $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
    })[0]
    function Await-RadioList($op) {
        $task = $asTaskOp.MakeGenericMethod($listType).Invoke($null, @($op))
        $task.Wait(-1) | Out-Null
        return $task.Result
    }
    $radios = Await-RadioList ([Windows.Devices.Radios.Radio]::GetRadiosAsync())
    foreach ($r in $radios) {
        if ($r.Kind.ToString() -eq 'Bluetooth' -and $r.State.ToString() -ne 'On') {
            $task = $asTaskOp.MakeGenericMethod([Windows.Devices.Radios.RadioAccessStatus]).Invoke(
                $null, @($r.SetStateAsync([Windows.Devices.Radios.RadioState]::On)))
            $task.Wait(-1) | Out-Null
            Write-Host 'Bluetooth radio turned On.'
        }
    }
} catch {
    Write-Host ('Radio check skipped: ' + $_.Exception.Message) -ForegroundColor Yellow
}

Write-Host ''
Write-Host 'HID nodes after restart:' -ForegroundColor Cyan
Get-PnpDevice -PresentOnly -ErrorAction SilentlyContinue |
    Where-Object { $_.InstanceId -match '000100E0|4CBB6FD766D5' -and $_.Class -eq 'HIDClass' } |
    Select-Object Status, Class, FriendlyName, InstanceId | Format-Table -AutoSize
Write-Host 'Done. Return to the phone remote screen - it should reconnect automatically.' -ForegroundColor Green

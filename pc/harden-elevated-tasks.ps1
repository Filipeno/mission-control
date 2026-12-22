<#
Stops two logon tasks from running elevated programs that any program of yours can overwrite (security audit, batch 2).
Run it yourself, once. Win+R, type the line below, press Ctrl+Shift+Enter (runs it as administrator with no
profile; do not open an administrator PowerShell first, that would load your own profile elevated):

    powershell.exe -NoExit -NoProfile -ExecutionPolicy Bypass -File <this file>

LibreHardwareMonitor: downloads the official release, checks its SHA-256, installs it into an admin-only folder
under Program Files with a fresh config (nothing is copied from your user folder) and repoints the task to it,
running as SYSTEM at startup. -AsUser keeps it as your account at logon instead (try it only if the CPU temperature
is missing: as your account it still reads your user environment variables).

PowerToys: its autorun task goes from "Highest" to "Limited". Turn off "Always run as administrator" in PowerToys >
General first. PowerToys can then no longer act on windows that run as administrator.

-BlockRemoteWeb  also adds a firewall rule so LibreHardwareMonitor's web page (port 8085, no password) answers only
                 on this PC. mc-pc reads it on 127.0.0.1, which the rule does not touch.
-SkipLhm / -SkipPowerToys  leave that one alone.

The old task definitions are saved next to the install folder (rollback: Register-ScheduledTask -Xml).
Updating LibreHardwareMonitor later: change the version and SHA-256 below and run this again (winget does not
update the Program Files copy).
#>
param(
    [switch]$AsUser,
    [switch]$BlockRemoteWeb,
    [switch]$SkipLhm,
    [switch]$SkipPowerToys
)

$ErrorActionPreference = 'Stop'
if ($PSVersionTable.PSEdition -ne 'Desktop') { throw 'Run this with Windows PowerShell (powershell.exe), not pwsh.' }
# Elevated: take modules from Windows only, never from a user folder.
# No cmdlet before this line: it would be looked up in the module folders not yet reset.
$System32 = [Environment]::GetFolderPath('System')
$env:PSModulePath = [IO.Path]::Combine($System32, 'WindowsPowerShell\v1.0\Modules')

$LhmUrl = 'https://github.com/LibreHardwareMonitor/LibreHardwareMonitor/releases/download/v0.9.6/LibreHardwareMonitor.zip'
$LhmSha256 = '086D9F1B5A99E643EDC2CFAAAC16051685B551E4C5AC0B32A57C58C0E529C001'
$LhmTask = 'LibreHardwareMonitor (Mission Control)'
$LhmConfig = @'
<?xml version="1.0" encoding="utf-8"?>
<configuration>
  <appSettings>
    <add key="startMinMenuItem" value="true" />
    <add key="minTrayMenuItem" value="true" />
    <add key="minCloseMenuItem" value="true" />
    <add key="runWebServerMenuItem" value="true" />
    <add key="listenerPort" value="8085" />
  </appSettings>
</configuration>
'@

# Files made by an elevated user can be owned by that user, who could then rewrite them: hand them to Administrators
# and keep only the permissions Program Files gives.
function Set-AdminOnly([string]$Dir) {
    $icacls = Join-Path $System32 'icacls.exe'
    & $icacls $Dir /setowner '*S-1-5-32-544' /T /C /Q | Out-Null
    if ($LASTEXITCODE) { throw "icacls /setowner failed on $Dir" }
    & $icacls $Dir /reset /T /C /Q | Out-Null
    if ($LASTEXITCODE) { throw "icacls /reset failed on $Dir" }
}

function Install-Lhm([string]$Target, [switch]$AsUser) {
    $old = Get-ScheduledTask -TaskName $LhmTask -ErrorAction SilentlyContinue
    if (-not $old) { Write-Host "No task '$LhmTask': LibreHardwareMonitor left alone."; return }

    $stage = "$Target.new"
    if (Test-Path -LiteralPath $stage) { Remove-Item -LiteralPath $stage -Recurse -Force }
    New-Item -ItemType Directory -Path $stage | Out-Null
    # Downloaded straight into the admin-only folder, so nothing can swap it between the check and the unpack.
    $zip = Join-Path $stage 'lhm.zip'
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
    Invoke-WebRequest -Uri $LhmUrl -OutFile $zip -UseBasicParsing
    $got = (Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash
    if ($got -ne $LhmSha256) {
        Remove-Item -LiteralPath $stage -Recurse -Force
        throw "The download's SHA-256 is $got, not the pinned one. Nothing was changed."
    }
    Expand-Archive -LiteralPath $zip -DestinationPath $stage
    Remove-Item -LiteralPath $zip
    if (-not (Test-Path -LiteralPath (Join-Path $stage 'LibreHardwareMonitor.exe'))) {
        throw 'The archive has no LibreHardwareMonitor.exe. Nothing was changed.'
    }
    [IO.File]::WriteAllText((Join-Path $stage 'LibreHardwareMonitor.config'), $LhmConfig, (New-Object Text.UTF8Encoding $false))

    $saved = "$Target-previous-task.xml"
    if (-not (Test-Path -LiteralPath $saved)) { Export-ScheduledTask -TaskName $LhmTask | Set-Content -LiteralPath $saved }
    Stop-ScheduledTask -TaskName $LhmTask -ErrorAction SilentlyContinue
    Get-Process LibreHardwareMonitor -ErrorAction SilentlyContinue | Stop-Process -Force
    Start-Sleep -Seconds 2
    if (Test-Path -LiteralPath $Target) { Remove-Item -LiteralPath $Target -Recurse -Force }
    Rename-Item -LiteralPath $stage -NewName (Split-Path $Target -Leaf)
    Set-AdminOnly $Target

    $exe = Join-Path $Target 'LibreHardwareMonitor.exe'
    $action = New-ScheduledTaskAction -Execute $exe -WorkingDirectory $Target
    $settings = New-ScheduledTaskSettingsSet -ExecutionTimeLimit ([TimeSpan]::Zero) -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1)
    if ($AsUser) {
        $user = $old.Principal.UserId
        $trigger = New-ScheduledTaskTrigger -AtLogOn -User $user
        $principal = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Highest
    } else {
        $trigger = New-ScheduledTaskTrigger -AtStartup
        $principal = New-ScheduledTaskPrincipal -UserId 'S-1-5-18' -LogonType ServiceAccount -RunLevel Highest
    }
    Register-ScheduledTask -TaskName $LhmTask -Action $action -Trigger $trigger -Principal $principal -Settings $settings -Force | Out-Null
    Start-ScheduledTask -TaskName $LhmTask
    Write-Host "LibreHardwareMonitor now runs from $Target. Old task saved in $saved."
}

function Test-LhmReading {
    for ($i = 0; $i -lt 10; $i++) {
        Start-Sleep -Seconds 2
        try {
            $j = (Invoke-WebRequest 'http://127.0.0.1:8085/data.json' -UseBasicParsing -TimeoutSec 3).Content
            if ($j -match 'CPU Package|Core \(Tctl') { Write-Host 'Checked: port 8085 reports the CPU temperature.'; return }
        } catch { }
    }
    Write-Warning 'No CPU temperature on http://127.0.0.1:8085/data.json. Look at Mission Control; if it is missing, run again with -AsUser.'
}

function Limit-PowerToys {
    $tasks = @(Get-ScheduledTask -TaskPath '\PowerToys\' -ErrorAction SilentlyContinue |
        Where-Object { $_.TaskName -like 'Autorun for *' -and "$($_.Principal.RunLevel)" -eq 'Highest' })
    if (-not $tasks) { Write-Host 'No elevated PowerToys autorun task.'; return }
    foreach ($t in $tasks) {
        $principal = New-ScheduledTaskPrincipal -UserId $t.Principal.UserId -LogonType Interactive -RunLevel Limited
        Set-ScheduledTask -TaskName $t.TaskName -TaskPath $t.TaskPath -Principal $principal | Out-Null
        Write-Host "$($t.TaskName): now Limited. Sign out and in (or restart) so the elevated PowerToys ends."
    }
}

# Dot-sourced (the test): define only.
if ($MyInvocation.InvocationName -eq '.') { return }

$me = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $me.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw 'Run this from an elevated (administrator) PowerShell.' }

if (-not $SkipPowerToys) { Limit-PowerToys }
if (-not $SkipLhm) {
    $target = Join-Path ([Environment]::GetFolderPath('ProgramFiles')) 'LibreHardwareMonitor'
    Install-Lhm -Target $target -AsUser:$AsUser
    if ($BlockRemoteWeb -and -not (Get-NetFirewallRule -DisplayName 'LibreHardwareMonitor web: this PC only' -ErrorAction SilentlyContinue)) {
        New-NetFirewallRule -DisplayName 'LibreHardwareMonitor web: this PC only' -Direction Inbound -Protocol TCP -LocalPort 8085 -Action Block | Out-Null
        Write-Host 'Firewall: port 8085 is closed to other machines.'
    }
    Test-LhmReading
}

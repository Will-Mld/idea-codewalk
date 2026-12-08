<#
  Codewalk setup wizard for Windows (the Codewalk plugin for IntelliJ IDEA).

  What it does
    - finds Python 3.10 or newer, the Codex CLI and Claude Code;
    - checks whether the two CLIs are signed in (codex login status, claude auth status; no model is called);
    - asks which one answers quick questions, whether walks are narrated, and which session "Go deeper" asks;
    - writes one file:  %USERPROFILE%\.config\codewalk\codewalk-setup.json
  Then, in IDEA: Codewalk panel > "Import the Result..." (or Settings > Tools > Codewalk > Import...).
  Import lists every change and asks before applying it. Settings the file leaves out stay as they are.

  What it never does
    - install, update or remove anything (it prints the install command for anything missing);
    - change any other setting or file;
    - ask for, read or store keys or tokens. Paste your Azure Speech key yourself in
      Settings > Tools > Codewalk > Voice; IDEA keeps it in its password store.

  Run it
    powershell -NoProfile -ExecutionPolicy Bypass -File "%USERPROFILE%\.config\codewalk\setup-codewalk.ps1"
  Unattended (used by the plugin's build checks):
    ... -NonInteractive -Answers none -Voice no -T2 none -Out <file> -SkipSignInCheck
#>
[CmdletBinding()]
param(
    [switch]$NonInteractive,
    [ValidateSet('', 'codex', 'claude', 'none')][string]$Answers = '',
    [ValidateSet('', 'yes', 'no')][string]$Voice = '',
    [string]$Region = '',
    [ValidateSet('', 'none', 'claude', 'codex')][string]$T2 = '',
    [string]$T2Session = '',
    [string]$T2Wsl = '',
    [string]$Out = '',
    [switch]$SkipSignInCheck
)
$ErrorActionPreference = 'Continue'
$Format = 'arahet-codewalk-settings-v1'
if (-not $Out) { $Out = Join-Path $env:USERPROFILE '.config\codewalk\codewalk-setup.json' }

function Ask([string]$question, [string]$default) {
    if ($NonInteractive) { return $default }
    $a = Read-Host ('{0} [{1}]' -f $question, $default)
    if ([string]::IsNullOrWhiteSpace($a)) { return $default }
    return $a.Trim()
}

function Choose([string]$question, [string[]]$options, [string]$default) {
    while ($true) {
        $a = (Ask ('{0} ({1})' -f $question, ($options -join '/')) $default).ToLowerInvariant()
        if ($options -contains $a) { return $a }
        if ($NonInteractive) { throw "Not one of $($options -join ', '): $a" }
        Write-Host ('  Please answer one of: ' + ($options -join ', '))
    }
}

function Test-Python([string]$exe) {
    if (-not $exe -or -not (Test-Path -LiteralPath $exe -PathType Leaf)) { return $null }
    if ($exe -like '*\WindowsApps\*') { return $null }      # the Microsoft Store alias opens the Store instead of running
    try {
        $v = & $exe -c "import sys; print('%d.%d.%d' % sys.version_info[:3]); print(sys.executable)" 2>$null
        if ($LASTEXITCODE -ne 0 -or -not $v -or $v.Count -lt 2) { return $null }
        $parts = ([string]$v[0]).Split('.')
        $ok = ([int]$parts[0] -gt 3) -or ([int]$parts[0] -eq 3 -and [int]$parts[1] -ge 10)
        return @{ Version = [string]$v[0]; Path = [string]$v[1]; Ok = $ok }
    } catch { return $null }
}

function Find-Python {
    $c = New-Object System.Collections.Generic.List[string]
    foreach ($n in @('python.exe', 'python3.exe')) {
        Get-Command $n -All -ErrorAction SilentlyContinue | ForEach-Object { if ($_.Source) { $c.Add($_.Source) } }
    }
    $py = Get-Command py.exe -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($py) {
        try { $p = & $py.Source -3 -c "import sys; print(sys.executable)" 2>$null; if ($LASTEXITCODE -eq 0 -and $p) { $c.Add([string]$p) } } catch { }
    }
    foreach ($base in @((Join-Path $env:LOCALAPPDATA 'Programs\Python'), $env:ProgramFiles, ($env:SystemDrive + '\'))) {
        if ($base -and (Test-Path -LiteralPath $base)) {
            Get-ChildItem -LiteralPath $base -Directory -Filter 'Python3*' -ErrorAction SilentlyContinue |
                Sort-Object Name -Descending | ForEach-Object { $c.Add((Join-Path $_.FullName 'python.exe')) }
        }
    }
    $old = $null
    foreach ($exe in $c) {
        $t = Test-Python $exe
        if ($t -and $t.Ok) { return $t }
        if ($t -and -not $old) { $old = $t }
    }
    return $old
}

function Find-Cli([string[]]$names, [string[]]$extra) {
    foreach ($n in $names) {
        $g = Get-Command $n -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($g -and $g.Source) { return $g.Source }
    }
    foreach ($p in $extra) { if ($p -and (Test-Path -LiteralPath $p -PathType Leaf)) { return $p } }
    return ''
}

function Test-CodexSignedIn([string]$exe) {
    try { $null = & $exe login status 2>&1; return ($LASTEXITCODE -eq 0) } catch { return $false }
}

function Test-ClaudeSignedIn([string]$exe) {
    # reads only the loggedIn field; the rest of the answer is never shown or kept
    try { $j = (& $exe auth status 2>$null | Out-String) | ConvertFrom-Json; return [bool]$j.loggedIn } catch { return $null }
}

function Get-WslDistros {
    try { $l = & wsl.exe -l -q 2>$null } catch { return @() }
    if (-not $l) { return @() }
    return @($l | ForEach-Object { ($_ -replace "`0", '').Trim() } | Where-Object { $_ })
}

Write-Host ''
Write-Host 'Codewalk setup: finds what is installed, asks a few questions, writes one settings file.'
Write-Host 'Nothing is installed and no keys are asked for.'
Write-Host ''

# 1. Python
$python = Find-Python
function Mark($ok) { if ($ok) { return '[ok]     ' } return '[missing]' }
if ($python -and $python.Ok) { Write-Host ('{0} Python {1}: {2}' -f (Mark $true), $python.Version, $python.Path) }
elseif ($python) { Write-Host ('{0} Python 3.10 or newer (found only {1}: {2})' -f (Mark $false), $python.Version, $python.Path) }
else { Write-Host ('{0} Python 3.10 or newer' -f (Mark $false)) }

# 2. The CLIs
$codex = Find-Cli @('codex.exe', 'codex.cmd') @((Join-Path $env:LOCALAPPDATA 'Programs\OpenAI\Codex\bin\codex.exe'), (Join-Path $env:APPDATA 'npm\codex.cmd'))
$claude = Find-Cli @('claude.exe', 'claude.cmd') @((Join-Path $env:USERPROFILE '.local\bin\claude.exe'), (Join-Path $env:APPDATA 'npm\claude.cmd'))
$codexIn = $null; $claudeIn = $null
if ($codex -and -not $SkipSignInCheck) { $codexIn = Test-CodexSignedIn $codex }
if ($claude -and -not $SkipSignInCheck) { $claudeIn = Test-ClaudeSignedIn $claude }
function Describe($path, $signedIn) {
    if (-not $path) { return 'not found' }
    if ($signedIn -eq $true) { return "$path (signed in)" }
    if ($signedIn -eq $false) { return "$path (NOT signed in)" }
    return "$path (sign-in not checked)"
}
Write-Host ('{0} Codex CLI: {1}' -f (Mark $codex), (Describe $codex $codexIn))
Write-Host ('{0} Claude Code: {1}' -f (Mark $claude), (Describe $claude $claudeIn))
Write-Host ''

# 3. Questions
$default = 'none'
if ($claude -and $claudeIn -ne $false) { $default = 'claude' }
if ($codex -and $codexIn -ne $false) { $default = 'codex' }
$quick = if ($Answers) { $Answers } else { Choose 'Which one answers quick questions (Ask in the panel)?' @('codex', 'claude', 'none') $default }

$voiceAnswer = if ($Voice) { $Voice } else { Choose 'Narrate walks with Azure Speech? You paste the key later in IDEA (Settings > Tools > Codewalk > Voice). Without one, walks play as captions.' @('yes', 'no') 'yes' }
$voiceOn = $voiceAnswer -eq 'yes'
$regionValue = ''
if ($voiceOn) {
    while ($true) {
        $regionValue = ([string]$(if ($Region) { $Region } else { Ask 'Azure region of your Speech resource' 'westus2' })).ToLowerInvariant()
        if ($regionValue -match '^[a-z0-9]+$') { break }
        if ($NonInteractive -or $Region) { throw "Not an Azure region name: $regionValue" }
        Write-Host '  A region name is lower-case letters and digits, for example westus2 or westeurope.'
    }
}

$t2Value = if ($T2) { $T2 } else { Choose 'Go deeper asks a longer-running session about a question. Set one for the project you import into?' @('none', 'claude', 'codex') 'none' }
$session = ''; $wsl = ''
if ($t2Value -eq 'claude') {
    while ($true) {
        $session = if ($T2Session) { $T2Session } else { Ask 'Claude Code session id (a UUID: the file names in %USERPROFILE%\.claude\projects\<project>\ are session ids), or Enter to leave Go deeper off' '' }
        if (-not $session -and -not $NonInteractive) { break }
        if ($session -match '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$') { break }
        if ($NonInteractive -or $T2Session) { throw "Not a Claude session id: $session" }
        Write-Host '  That is not a session id (8-4-4-4-12 hexadecimal digits).'
    }
    $distros = @()
    if ($session) { $distros = Get-WslDistros }
    if (-not $session) { Write-Host '  No session given: Go deeper stays off.'; $t2Value = 'none' }
    elseif ($T2Wsl -or ($distros.Count -gt 0 -and -not $NonInteractive)) {
        while ($true) {
            $wsl = if ($T2Wsl) { $T2Wsl } else { Ask ('Is that session in WSL? Distro name ({0}), or Enter if it is a Windows session' -f ($distros -join ', ')) '' }
            if (-not $wsl) { break }
            $match = $distros | Where-Object { $_ -ieq $wsl } | Select-Object -First 1
            if ($match) { $wsl = $match; break }
            if ($NonInteractive -or $T2Wsl) { throw "No WSL distro named $wsl (installed: $($distros -join ', '))" }
            Write-Host ('  No distro of that name. Installed: ' + ($distros -join ', '))
        }
    }
} elseif ($t2Value -eq 'codex') {
    $session = if ($T2Session) { $T2Session } else { Ask 'Codex session id, or the thread name as the Codex app shows it' '' }
    if (-not $session) { Write-Host '  No session given: Go deeper stays off.'; $t2Value = 'none' }
}

# 4. The settings file (no key, no consents: Import never takes consents from a file)
$app = [ordered]@{ quickProvider = $quick; azureEnabled = $voiceOn }
if ($python -and $python.Ok) { $app.python = $python.Path }
if ($codex) { $app.codexExe = $codex }
if ($claude) { $app.claudeExe = $claude }
if ($voiceOn) { $app.azureRegion = $regionValue }
$project = [ordered]@{ t2Provider = $t2Value }
if ($t2Value -ne 'none') { $project.t2Session = $session; $project.t2Wsl = $wsl }
$doc = [ordered]@{
    format = $Format
    madeBy = 'setup-codewalk.ps1'
    madeAt = (Get-Date).ToUniversalTime().ToString('o')
    note = 'Made by the Codewalk setup script. No Azure key in this file.'
    app = $app
    project = $project
}
$dir = Split-Path -Parent $Out
if ($dir) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
[System.IO.File]::WriteAllText($Out, ($doc | ConvertTo-Json -Depth 4) + "`n", (New-Object System.Text.UTF8Encoding($false)))

# 5. What is next
Write-Host ''
Write-Host "Written: $Out"
$todo = New-Object System.Collections.Generic.List[string]
if (-not ($python -and $python.Ok)) { $todo.Add('Install Python 3.10 or newer:  winget install Python.Python.3.13   (or https://www.python.org/downloads/)') }
if ($quick -eq 'codex' -and -not $codex) { $todo.Add('Install the Codex CLI (needs Node.js):  npm install -g @openai/codex   then:  codex login') }
elseif ($quick -eq 'codex' -and $codexIn -eq $false) { $todo.Add('Sign in to Codex:  codex login') }
if ($quick -eq 'claude' -and -not $claude) { $todo.Add('Install Claude Code (needs Node.js):  npm install -g @anthropic-ai/claude-code   then run  claude  once to sign in') }
elseif ($quick -eq 'claude' -and $claudeIn -eq $false) { $todo.Add('Sign in to Claude Code: run  claude  once') }
if ($todo.Count -gt 0) {
    Write-Host ''
    Write-Host 'Still missing (install yourself; this script installs nothing):'
    foreach ($t in $todo) { Write-Host "  - $t" }
}
Write-Host ''
Write-Host 'Next, in IDEA:'
Write-Host '  1. Codewalk panel > "Import the Result..." (or Settings > Tools > Codewalk > Import...). It lists every change first.'
if ($voiceOn) { Write-Host '  2. Settings > Tools > Codewalk > Voice: paste your Azure Speech key, then Apply.' }
if ($t2Value -ne 'none') { Write-Host '  The Go deeper session is set for the project where you press Import.' }

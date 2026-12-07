<#
  Isolated tests of the setup script (src/main/resources/setup/setup-codewalk.ps1), Windows PowerShell 5.1.

  Every case runs the script in its own new folder: USERPROFILE, LOCALAPPDATA, APPDATA and ProgramFiles point into it,
  and PATH holds only the case's fake folders plus System32 and WindowsPowerShell (never C:\Windows, where the real
  py.exe lives). fakes\Fake.cs, compiled with the csc.exe that ships with Windows, stands in for python, python3, py,
  codex, claude and wsl and logs every call. No real Python, CLI or WSL is run; nothing outside the work folder is
  written (checked: each case's changed files, and the real %USERPROFILE%\.config\codewalk before and after).

  Run:  powershell -NoProfile -ExecutionPolicy Bypass -File run-setup-tests.ps1 [-Work <empty folder>] [-Keep]
  Exit code 0 = all passed. The work folder is deleted unless -Keep is given or a check failed.
#>
param([string]$Script = '', [string]$Work = '', [switch]$Keep)
$ErrorActionPreference = 'Stop'
if (-not $Script) { $Script = Join-Path $PSScriptRoot '..\..\src\main\resources\setup\setup-codewalk.ps1' }
$Script = (Resolve-Path -LiteralPath $Script).Path
if (-not $Work) { $Work = Join-Path $env:TEMP ('cw-setup-tests-' + (Get-Date -Format 'yyyyMMdd-HHmmss')) }
if ((Test-Path -LiteralPath $Work) -and (Get-ChildItem -LiteralPath $Work -Force | Select-Object -First 1)) { throw "Work folder is not empty: $Work" }
New-Item -ItemType Directory -Force -Path $Work | Out-Null
$Work = (Resolve-Path -LiteralPath $Work).Path
Write-Host "Script: $Script"
Write-Host "Work:   $Work"

$script:pass = 0; $script:fail = 0
function Check([string]$name, [bool]$ok, [string]$detail = '') {
    if ($ok) { $script:pass++; Write-Host "PASS $name" }
    else { $script:fail++; Write-Host ("FAIL $name" + $(if ($detail) { "  -- $detail" } else { '' })) }
}

# ---- the fake program
$csc = Join-Path $env:SystemRoot 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$fakeExe = Join-Path $Work 'fake.exe'
& $csc /nologo /target:exe ('/out:' + $fakeExe) (Join-Path $PSScriptRoot 'fakes\Fake.cs') | Out-Null
if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $fakeExe)) { throw 'could not compile fakes\Fake.cs' }

$SystemPath = @((Join-Path $env:SystemRoot 'System32'), (Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0'))
$PowerShell = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
$Session = '7e57a002-0000-4000-8000-000000000002'
$Leaks = @('leak-check@example.invalid', 'LEAKCHECK-ORG')
$AllowedCalls = '^(python3? -c .+|py -3 -c .+|codex login status|claude auth status|wsl -l -q)$'

function New-Case([string]$name) {
    $root = Join-Path $Work $name
    $c = [pscustomobject]@{ Name = $name; Root = $root; Home = "$root\home"; Local = "$root\local"; Roaming = "$root\roaming"
                            PF = "$root\pf"; Bin = "$root\bin"; Path = @("$root\bin") }
    foreach ($d in @($c.Home, $c.Local, $c.Roaming, $c.PF, $c.Bin)) { New-Item -ItemType Directory -Force -Path $d | Out-Null }
    return $c
}

function Add-Fake([string]$dir, [string]$name, [hashtable]$conf = @{}) {
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    $exe = Join-Path $dir "$name.exe"
    Copy-Item -LiteralPath $fakeExe -Destination $exe
    $lines = @(foreach ($k in $conf.Keys) { "$k=$($conf[$k])" })
    if ($lines.Count -gt 0) { [IO.File]::WriteAllLines((Join-Path $dir "$name.fake"), [string[]]$lines) }
    return $exe
}

function Add-ClaudeCmd([string]$dir, [bool]$signedIn) {             # the npm shim form, claude.cmd
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    $f = Join-Path $dir 'claude.cmd'
    $j = if ($signedIn) { 'true' } else { 'false' }
    $body = "@echo off`r`necho claude %*>>""%~dp0calls.log""`r`nif ""%1 %2""==""auth status"" (`r`n  echo {""loggedIn"": $j, ""email"": ""leak-check@example.invalid""}`r`n  exit /b 0`r`n)`r`nexit /b 3`r`n"
    [IO.File]::WriteAllText($f, $body, [Text.Encoding]::ASCII)
    return $f
}

function Calls([string]$dir) {
    $f = Join-Path $dir 'calls.log'
    if (Test-Path -LiteralPath $f) { return @(Get-Content -LiteralPath $f | Where-Object { $_ }) }
    return @()
}

function Snapshot([string]$root) {
    $h = @{}
    Get-ChildItem -LiteralPath $root -Recurse -File -Force -ErrorAction SilentlyContinue |
        ForEach-Object { $h[$_.FullName] = "$($_.Length)|$($_.LastWriteTimeUtc.Ticks)" }
    return $h
}

function Invoke-Setup($case, [string[]]$argList, [string]$stdin = $null, [string]$file = $Script) {
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $PowerShell
    $quoted = @(foreach ($a in $argList) { if ($a -eq '' -or $a -match '[\s"]') { '"' + ($a -replace '"', '\"') + '"' } else { $a } })
    $psi.Arguments = ('-NoProfile -ExecutionPolicy Bypass -File "{0}" {1}' -f $file, ($quoted -join ' '))
    $psi.UseShellExecute = $false
    $psi.RedirectStandardInput = $true; $psi.RedirectStandardOutput = $true; $psi.RedirectStandardError = $true
    $psi.EnvironmentVariables['USERPROFILE'] = $case.Home
    $psi.EnvironmentVariables['LOCALAPPDATA'] = $case.Local
    $psi.EnvironmentVariables['APPDATA'] = $case.Roaming
    $psi.EnvironmentVariables['ProgramFiles'] = $case.PF
    $psi.EnvironmentVariables['PATH'] = (@($case.Path) + $SystemPath) -join ';'
    $before = Snapshot $case.Root
    $p = [System.Diagnostics.Process]::Start($psi)
    $outTask = $p.StandardOutput.ReadToEndAsync(); $errTask = $p.StandardError.ReadToEndAsync()
    if ($stdin) { $p.StandardInput.Write($stdin) }
    $p.StandardInput.Close()
    $timedOut = -not $p.WaitForExit(120000)
    if ($timedOut) { try { $p.Kill() } catch { } }
    $p.WaitForExit()
    $after = Snapshot $case.Root
    # what the script wrote: new or changed files, except the fakes' call logs and PowerShell's own cache
    $changed = @($after.Keys | Where-Object { -not $before.ContainsKey($_) -or $before[$_] -ne $after[$_] }) +
               @($before.Keys | Where-Object { -not $after.ContainsKey($_) })
    $changed = @($changed | Where-Object { $_ -notlike '*\calls.log' -and $_ -notlike '*\local\Microsoft\Windows\PowerShell\*' })
    return [pscustomobject]@{ Exit = $(if ($timedOut) { -1 } else { $p.ExitCode }); Out = $outTask.Result; Err = $errTask.Result
                              All = ($outTask.Result + "`n" + $errTask.Result); Changed = $changed }
}

function Read-Result([string]$file) {
    if (-not (Test-Path -LiteralPath $file)) { return $null }
    $bytes = [IO.File]::ReadAllBytes($file)
    $text = [Text.Encoding]::UTF8.GetString($bytes)
    $bom = $bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF
    $json = $null
    try { $json = $text.TrimStart([char]0xFEFF) | ConvertFrom-Json } catch { }     # a broken file is a FAIL, not a crash
    return [pscustomobject]@{ Bom = $bom; Text = $text; Json = $json }
}

function Has($o, [string]$name) { return $null -ne $o -and @($o.PSObject.Properties.Name) -contains $name }

function Check-File([string]$label, $res, $run, [string]$expectFile) {
    Check "${label}: exit 0" ($run.Exit -eq 0) ("exit $($run.Exit): " + $run.Err.Trim())
    Check "${label}: the file is written" ($null -ne $res)
    if ($null -eq $res) { return }
    Check "${label}: UTF-8 without BOM, the settings format" ((-not $res.Bom) -and $res.Json.format -eq 'arahet-codewalk-settings-v1') $(if ($res.Bom) { 'has a BOM' } elseif (-not $res.Json) { 'not JSON' } else { '' })
    $top = @($res.Json.PSObject.Properties.Name | Where-Object { @('format', 'madeBy', 'madeAt', 'note', 'app', 'project') -notcontains $_ })
    $app = @($res.Json.app.PSObject.Properties.Name | Where-Object { @('quickProvider', 'azureEnabled', 'python', 'codexExe', 'claudeExe', 'azureRegion') -notcontains $_ })
    $prj = @($res.Json.project.PSObject.Properties.Name | Where-Object { @('t2Provider', 't2Session', 't2Wsl') -notcontains $_ })
    Check "${label}: only known fields (no key, no consents)" ($top.Count + $app.Count + $prj.Count -eq 0) (($top + $app + $prj) -join ', ')
    $leak = @($Leaks | Where-Object { $res.Text.Contains($_) -or $run.All.Contains($_) })
    Check "${label}: nothing from claude auth status beyond loggedIn is shown or kept" ($leak.Count -eq 0)
    Check "${label}: writes only $expectFile" ($run.Changed.Count -eq 1 -and $run.Changed[0] -eq $expectFile) ($run.Changed -join '; ')
}

$realCodewalk = Join-Path $env:USERPROFILE '.config\codewalk'
$realBefore = if (Test-Path -LiteralPath $realCodewalk) { Snapshot $realCodewalk } else { @{} }

# ---- isolation: the restricted environment finds nothing real
$c = New-Case 'isolation'
$probe = Join-Path $Work 'probe.ps1'
[IO.File]::WriteAllText($probe, @'
$n = @('python.exe','python3.exe','py.exe','codex.exe','codex.cmd','claude.exe','claude.cmd') | ForEach-Object { Get-Command $_ -ErrorAction SilentlyContinue } | ForEach-Object { $_.Source }
$d = Get-ChildItem -LiteralPath ($env:SystemDrive + '\') -Directory -Filter 'Python3*' -ErrorAction SilentlyContinue
Write-Output ("found=" + (@($n) -join ',') + ";drive=" + (@($d) -join ','))
'@, [Text.Encoding]::ASCII)
$r = Invoke-Setup $c @() $null $probe
Check 'isolation: no Python, py, Codex or Claude on the restricted PATH, no Python folder at the drive root' ($r.Out.Trim() -eq 'found=;drive=') $r.Out.Trim()

# ---- 1. an empty machine
$c = New-Case 'empty'
$out = "$($c.Home)\out\setup.json"
$r = Invoke-Setup $c @('-NonInteractive', '-Answers', 'codex', '-Voice', 'no', '-T2', 'none', '-Out', $out)
$res = Read-Result $out
Check-File 'empty machine' $res $r $out
Check 'empty machine: reports Python, Codex and Claude missing' ($r.Out -match '\[missing\] Python 3\.10 or newer' -and $r.Out -match 'Codex CLI: not found' -and $r.Out -match 'Claude Code: not found')
Check 'empty machine: prints the install commands (Python, the chosen Codex CLI) and installs nothing' ($r.Out -match 'winget install Python\.Python\.3\.13' -and $r.Out -match 'npm install -g @openai/codex' -and $r.Out -match 'installs nothing')
if ($res) {
    Check 'empty machine: the file has only what was chosen (codex, voice off, T2 none), no paths' ($res.Json.app.quickProvider -eq 'codex' -and $res.Json.app.azureEnabled -eq $false -and -not (Has $res.Json.app 'python') -and -not (Has $res.Json.app 'codexExe') -and -not (Has $res.Json.app 'azureRegion') -and $res.Json.project.t2Provider -eq 'none' -and -not (Has $res.Json.project 't2Session'))
}

# ---- 2. the default output file, voice with the default region
$c = New-Case 'default-out'
$r = Invoke-Setup $c @('-NonInteractive', '-Answers', 'none', '-Voice', 'yes', '-T2', 'none')
$out = "$($c.Home)\.config\codewalk\codewalk-setup.json"
$res = Read-Result $out
Check-File 'default output' $res $r $out
if ($res) { Check 'default output: voice on, region westus2' ($res.Json.app.azureEnabled -eq $true -and $res.Json.app.azureRegion -eq 'westus2') }
Check 'default output: says to paste the Azure key in IDEA, no CLI install hints for "none"' ($r.Out -match 'paste your Azure Speech key' -and $r.Out -notmatch 'npm install')

# ---- 3. which Python: the Store alias is never run, 3.9 is too old, the newest Python3NN folder wins
$c = New-Case 'python-pick'
$store = "$($c.Root)\store\Microsoft\WindowsApps"
Add-Fake $store 'python' @{ version = '3.13.0' } | Out-Null
Add-Fake $c.Bin 'python' @{ version = '3.9.1' } | Out-Null
$want = Add-Fake "$($c.Local)\Programs\Python\Python312" 'python' @{ version = '3.12.4' }
Add-Fake "$($c.Local)\Programs\Python\Python311" 'python' @{ version = '3.11.2' } | Out-Null
$c.Path = @($store, $c.Bin)
$r = Invoke-Setup $c @('-NonInteractive', '-Answers', 'none', '-Voice', 'no', '-T2', 'none', '-Out', "$($c.Home)\r.json")
$res = Read-Result "$($c.Home)\r.json"
Check-File 'python pick' $res $r "$($c.Home)\r.json"
Check 'python pick: the WindowsApps alias is never run' ((Calls $store).Count -eq 0) ((Calls $store) -join '; ')
if ($res) { Check 'python pick: skips 3.9 on PATH, takes Python312 under LOCALAPPDATA (the newest folder)' ($res.Json.app.python -eq $want -and $r.Out -match [regex]::Escape("Python 3.12.4: $want")) $res.Json.app.python }

# ---- 4. only an old Python
$c = New-Case 'python-old'
Add-Fake $c.Bin 'python' @{ version = '3.9.1' } | Out-Null
$r = Invoke-Setup $c @('-NonInteractive', '-Answers', 'none', '-Voice', 'no', '-T2', 'none', '-Out', "$($c.Home)\r.json")
$res = Read-Result "$($c.Home)\r.json"
Check-File 'old python' $res $r "$($c.Home)\r.json"
Check 'old python: reported as too old, with the install command, not written' ($r.Out -match 'found only 3\.9\.1' -and $r.Out -match 'winget install' -and $res -and -not (Has $res.Json.app 'python'))

# ---- 5. the py launcher, and the 3.10 boundary through python3.exe
$c = New-Case 'py-launcher'
$target = Add-Fake "$($c.Root)\elsewhere" 'python' @{ version = '3.11.0' }
Add-Fake $c.Bin 'py' @{ target = $target } | Out-Null
$r = Invoke-Setup $c @('-NonInteractive', '-Answers', 'none', '-Voice', 'no', '-T2', 'none', '-Out', "$($c.Home)\r.json")
$res = Read-Result "$($c.Home)\r.json"
Check-File 'py launcher' $res $r "$($c.Home)\r.json"
if ($res) { Check 'py launcher: finds the Python that py -3 names' ($res.Json.app.python -eq $target) $res.Json.app.python }
$c = New-Case 'python3-boundary'
$p310 = Add-Fake $c.Bin 'python3' @{ version = '3.10.0' }
Add-Fake "$($c.PF)\Python313" 'python' @{ version = '3.13.1' } | Out-Null
$r = Invoke-Setup $c @('-NonInteractive', '-Answers', 'none', '-Voice', 'no', '-T2', 'none', '-Out', "$($c.Home)\r.json")
$res = Read-Result "$($c.Home)\r.json"
Check-File 'python3 3.10' $res $r "$($c.Home)\r.json"
if ($res) { Check 'python3 3.10: python3.exe on PATH at exactly 3.10 is accepted (PATH before Program Files)' ($res.Json.app.python -eq $p310) $res.Json.app.python }

# ---- 6. the CLIs and their sign-in
$c = New-Case 'clis'
$codex = Add-Fake $c.Bin 'codex' @{ signedIn = '1' }
$claude = Add-ClaudeCmd "$($c.Roaming)\npm" $false
$r = Invoke-Setup $c @('-NonInteractive', '-Voice', 'no', '-T2', 'none', '-Out', "$($c.Home)\r.json")
$res = Read-Result "$($c.Home)\r.json"
Check-File 'CLIs' $res $r "$($c.Home)\r.json"
Check 'CLIs: Codex on PATH signed in; Claude found as %APPDATA%\npm\claude.cmd, NOT signed in' ($r.Out -match [regex]::Escape("Codex CLI: $codex (signed in)") -and $r.Out -match [regex]::Escape("Claude Code: $claude (NOT signed in)"))
if ($res) { Check 'CLIs: the signed-in one is the default answerer; both paths kept' ($res.Json.app.quickProvider -eq 'codex' -and $res.Json.app.codexExe -eq $codex -and $res.Json.app.claudeExe -eq $claude) }
$calls = @(Calls $c.Bin) + @(Calls "$($c.Roaming)\npm")
Check 'CLIs: only the two sign-in checks were run (no model call)' ($calls.Count -eq 2 -and @($calls | Where-Object { $_ -notmatch $AllowedCalls }).Count -eq 0) ($calls -join '; ')

$c = New-Case 'claude-only'
$claude = Add-Fake "$($c.Home)\.local\bin" 'claude' @{ signedIn = '1' }
$r = Invoke-Setup $c @('-Out', "$($c.Home)\r.json") "`r`nno`r`n`r`n"
$res = Read-Result "$($c.Home)\r.json"
Check-File 'Claude only (interactive, Enter for defaults)' $res $r "$($c.Home)\r.json"
if ($res) { Check 'Claude only: found in ~\.local\bin; Enter takes claude, the suggested answerer; T2 default none' ($res.Json.app.quickProvider -eq 'claude' -and $res.Json.app.claudeExe -eq $claude -and $res.Json.project.t2Provider -eq 'none') }

$c = New-Case 'codex-not-signed'
$codex = Add-Fake "$($c.Local)\Programs\OpenAI\Codex\bin" 'codex' @{ signedIn = '0' }
$r = Invoke-Setup $c @('-NonInteractive', '-Answers', 'codex', '-Voice', 'no', '-T2', 'none', '-Out', "$($c.Home)\r.json")
$res = Read-Result "$($c.Home)\r.json"
Check-File 'Codex not signed in' $res $r "$($c.Home)\r.json"
Check 'Codex not signed in: found in the Codex app folder, says how to sign in' ($r.Out -match [regex]::Escape("Codex CLI: $codex (NOT signed in)") -and $r.Out -match 'Sign in to Codex:\s+codex login')
$r = Invoke-Setup $c @('-NonInteractive', '-Voice', 'no', '-T2', 'none', '-Out', "$($c.Home)\r.json")
$res = Read-Result "$($c.Home)\r.json"
if ($res) { Check 'Codex not signed in: not suggested as the answerer (default none)' ($res.Json.app.quickProvider -eq 'none') }

$c = New-Case 'skip-signin'
Add-Fake $c.Bin 'codex' | Out-Null
Add-Fake $c.Bin 'claude' | Out-Null
$r = Invoke-Setup $c @('-NonInteractive', '-SkipSignInCheck', '-Voice', 'no', '-T2', 'none', '-Out', "$($c.Home)\r.json")
$res = Read-Result "$($c.Home)\r.json"
Check-File 'skip sign-in' $res $r "$($c.Home)\r.json"
Check 'skip sign-in: runs neither CLI, says not checked' ((Calls $c.Bin).Count -eq 0 -and ([regex]::Matches($r.Out, 'sign-in not checked')).Count -eq 2)

$c = New-Case 'claude-missing'
$r = Invoke-Setup $c @('-NonInteractive', '-Answers', 'claude', '-Voice', 'no', '-T2', 'none', '-Out', "$($c.Home)\r.json")
Check 'Claude chosen but missing: prints its install command' ($r.Exit -eq 0 -and $r.Out -match 'npm install -g @anthropic-ai/claude-code')

# ---- 7. interactive answers with typos: asked again, never aborted
$c = New-Case 'typos'
Add-Fake $c.Bin 'codex' @{ signedIn = '1' } | Out-Null
Add-Fake $c.Bin 'wsl' @{ distros = 'Ubuntu-24.04;Debian' } | Out-Null
$answers = @('maybe', 'claude', 'yes', 'West Europe', 'westeurope', 'claude', 'not-a-uuid', $Session, 'ubuntu-2404', 'ubuntu-24.04') -join "`r`n"
$r = Invoke-Setup $c @('-Out', "$($c.Home)\r.json") ($answers + "`r`n")
$res = Read-Result "$($c.Home)\r.json"
Check-File 'typos' $res $r "$($c.Home)\r.json"
Check 'typos: each bad answer is explained and asked again' ($r.Out -match 'Please answer one of' -and $r.Out -match 'A region name is' -and $r.Out -match 'That is not a session id' -and $r.Out -match 'No distro of that name\. Installed: Ubuntu-24\.04, Debian')
if ($res) { Check 'typos: the corrected answers are written; the distro as WSL spells it (UTF-16 list read)' ($res.Json.app.quickProvider -eq 'claude' -and $res.Json.app.azureRegion -eq 'westeurope' -and $res.Json.project.t2Provider -eq 'claude' -and $res.Json.project.t2Session -eq $Session -and $res.Json.project.t2Wsl -eq 'Ubuntu-24.04') }

$c = New-Case 'claude-no-session'
Add-Fake $c.Bin 'wsl' | Out-Null
$r = Invoke-Setup $c @('-Out', "$($c.Home)\r.json") "none`r`nno`r`nclaude`r`n`r`n"
$res = Read-Result "$($c.Home)\r.json"
Check-File 'Claude T2 left empty' $res $r "$($c.Home)\r.json"
Check 'Claude T2 left empty: Go deeper stays off, WSL is not asked' ($res -and $res.Json.project.t2Provider -eq 'none' -and $r.Out -match 'Go deeper stays off' -and (Calls $c.Bin).Count -eq 0)

$c = New-Case 'codex-session'
$r = Invoke-Setup $c @('-Out', "$($c.Home)\r.json") "none`r`nno`r`ncodex`r`nmy thread`r`n"
$res = Read-Result "$($c.Home)\r.json"
Check-File 'Codex T2' $res $r "$($c.Home)\r.json"
if ($res) { Check 'Codex T2: a thread name is kept as given' ($res.Json.project.t2Provider -eq 'codex' -and $res.Json.project.t2Session -eq 'my thread') }
$r = Invoke-Setup $c @('-Out', "$($c.Home)\r.json") "none`r`nno`r`ncodex`r`n`r`n"
$res = Read-Result "$($c.Home)\r.json"
Check 'Codex T2 left empty: Go deeper stays off; the second run replaced the first file' ($res -and $res.Json.project.t2Provider -eq 'none' -and -not (Has $res.Json.project 't2Session'))

# ---- 8. refusals when unattended: nothing written
$c = New-Case 'refusals'
Add-Fake $c.Bin 'wsl' | Out-Null
$out = "$($c.Home)\r.json"
$r1 = Invoke-Setup $c @('-NonInteractive', '-Answers', 'none', '-Voice', 'yes', '-Region', 'West Europe', '-T2', 'none', '-Out', $out)
$r2 = Invoke-Setup $c @('-NonInteractive', '-Answers', 'none', '-Voice', 'no', '-T2', 'claude', '-T2Session', 'not-a-uuid', '-Out', $out)
$r3 = Invoke-Setup $c @('-NonInteractive', '-Answers', 'none', '-Voice', 'no', '-T2', 'claude', '-T2Session', $Session, '-T2Wsl', 'Debain', '-Out', $out)
$r4 = Invoke-Setup $c @('-NonInteractive', '-Answers', 'none', '-Voice', 'no', '-T2', 'claude', '-Out', $out)
Check 'refusals: a bad region, a bad or missing Claude session, an unknown distro all stop with an error' ($r1.Exit -ne 0 -and $r2.Exit -ne 0 -and $r3.Exit -ne 0 -and $r4.Exit -ne 0) "exits $($r1.Exit) $($r2.Exit) $($r3.Exit) $($r4.Exit)"
Check 'refusals: the messages say what is wrong (the distro one lists the installed distros)' ($r1.All -match 'Not an Azure region name' -and $r2.All -match 'Not a Claude session id' -and $r3.All -match 'installed: Ubuntu-24\.04, Debian')
Check 'refusals: nothing is written' (-not (Test-Path -LiteralPath $out) -and ($r1.Changed.Count + $r2.Changed.Count + $r3.Changed.Count + $r4.Changed.Count) -eq 0)

# ---- 9. the script itself
$text = [IO.File]::ReadAllText($Script)
Check 'script: plain ASCII (Windows PowerShell 5.1 reads scripts in the ANSI code page)' (-not ($text.ToCharArray() | Where-Object { [int]$_ -gt 127 } | Select-Object -First 1))
$realAfter = if (Test-Path -LiteralPath $realCodewalk) { Snapshot $realCodewalk } else { @{} }
$same = $realBefore.Count -eq $realAfter.Count -and -not ($realBefore.Keys | Where-Object { $realAfter[$_] -ne $realBefore[$_] })
Check 'isolation: the real %USERPROFILE%\.config\codewalk is unchanged' $same

Write-Host ''
Write-Host ("{0} passed, {1} failed" -f $script:pass, $script:fail)
if ($script:fail -eq 0 -and -not $Keep) { Remove-Item -LiteralPath $Work -Recurse -Force } else { Write-Host "Kept: $Work" }
exit $(if ($script:fail -eq 0) { 0 } else { 1 })

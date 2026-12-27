param(
    [Parameter(Mandatory = $true)]
    [string]$ExePath
)

$ExePath = (Resolve-Path -LiteralPath $ExePath).Path
$shell = New-Object -ComObject WScript.Shell
$desktop = [Environment]::GetFolderPath('Desktop')
$startMenu = [Environment]::GetFolderPath('StartMenu')
$targets = @(
    (Join-Path $desktop 'List.lnk'),
    (Join-Path (Join-Path $startMenu 'Programs') 'List.lnk')
)

foreach ($target in $targets) {
    $folder = Split-Path -Parent $target
    if (-not (Test-Path $folder)) {
        New-Item -ItemType Directory -Path $folder -Force | Out-Null
    }

    $shortcut = $shell.CreateShortcut($target)
    $shortcut.TargetPath = $ExePath
    $shortcut.WorkingDirectory = Split-Path -Parent $ExePath
    $shortcut.Description = 'List study workbench'
    $shortcut.IconLocation = "$ExePath,0"
    $shortcut.Save()
}

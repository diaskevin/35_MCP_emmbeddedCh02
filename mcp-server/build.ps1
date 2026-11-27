$ErrorActionPreference = "Stop"

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$projectRoot = Split-Path -Parent $scriptDir
$outDir = Join-Path $scriptDir "out"
New-Item -ItemType Directory -Force -Path $outDir | Out-Null

$m2Repo = Join-Path $env:USERPROFILE ".m2\repository"
$jars = @()
if (Test-Path $m2Repo) {
    $jars = Get-ChildItem -Path $m2Repo -Filter "*.jar" -Recurse |
        Where-Object {
            $_.Name -notmatch "-(sources|javadoc|tests)\.jar$" -and
            $_.FullName -notmatch "\\org\\apache\\maven\\"
        } |
        Select-Object -ExpandProperty FullName
}

$cp = ($jars -join ";")
$srcFiles = Get-ChildItem -Path (Join-Path $scriptDir "src\main\java") -Filter "*.java" -Recurse |
    Select-Object -ExpandProperty FullName

$argFile = Join-Path $outDir "javac-args.txt"
$argsList = @("-encoding", "UTF-8", "-d", ('"' + ($outDir -replace '\\', '\\') + '"'))
if ($cp) {
    $argsList += @("-cp", ('"' + ($cp -replace '\\', '\\') + '"'))
}
$argsList += ($srcFiles | ForEach-Object { '"' + ($_ -replace '\\', '\\') + '"' })
[System.IO.File]::WriteAllLines($argFile, $argsList, (New-Object System.Text.UTF8Encoding($false)))

javac "@$argFile"
if ($LASTEXITCODE -ne 0) {
    throw "javac failed with exit code $LASTEXITCODE"
}
Remove-Item $argFile -ErrorAction SilentlyContinue
Write-Host "Built MCP server to $outDir"

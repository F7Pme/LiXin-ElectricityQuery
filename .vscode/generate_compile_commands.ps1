param(
    [Parameter(Mandatory = $true)]
    [string]$ProjectDirectory,

    [Parameter(Mandatory = $true)]
    [string]$IntermediateDirectory,

    [Parameter(Mandatory = $true)]
    [string]$CompilerPath,

    [Parameter(Mandatory = $true)]
    [string]$OutputPath
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$projectDirectoryPath = [System.IO.Path]::GetFullPath($ProjectDirectory).TrimEnd('\')
$compilerPathValue = [System.IO.Path]::GetFullPath($CompilerPath)
$outputPathValue = [System.IO.Path]::GetFullPath($OutputPath)
$commandLogs = @(Get-ChildItem -LiteralPath $IntermediateDirectory -Recurse -File -Filter 'CL.command.*.tlog')

if ($commandLogs.Count -ne 1) {
    throw "Expected one compiler command log in $IntermediateDirectory, found $($commandLogs.Count)"
}

$lines = @(Get-Content -LiteralPath $commandLogs[0].FullName -Encoding Unicode)

if (($lines.Count -band 1) -ne 0) {
    throw "Invalid compiler command log $($commandLogs[0].FullName)"
}

$commands = [System.Collections.Generic.List[object]]::new()

for ($index = 0; $index -lt $lines.Count; $index += 2) {
    if (-not $lines[$index].StartsWith('^')) {
        throw "Invalid compiler command record at line $($index + 1)"
    }

    $commands.Add([ordered]@{
        directory = $projectDirectoryPath
        file = $lines[$index].Substring(1)
        command = "`"$compilerPathValue`" $($lines[$index + 1])"
    })
}

$temporaryPath = "$outputPathValue.$PID.tmp"
$json = ConvertTo-Json -InputObject $commands -Depth 3
[System.IO.File]::WriteAllText($temporaryPath, $json, [System.Text.UTF8Encoding]::new($false))
Move-Item -LiteralPath $temporaryPath -Destination $outputPathValue -Force

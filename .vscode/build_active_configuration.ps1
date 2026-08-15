param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('Windows', 'Android')]
    [string]$Platform,

    [Parameter(Mandatory = $true)]
    [ValidateSet('FastBuild', 'Production')]
    [string]$Configuration,

    [Parameter(Mandatory = $true)]
    [ValidateSet('Build', 'Rebuild')]
    [string]$Target
)

$ErrorActionPreference = 'Stop'
$projectDirectory = Split-Path -Parent $PSScriptRoot

if ($Platform -eq 'Windows') {
    $msBuild = 'E:\Microsoft Visual Studio\18\Community\MSBuild\Current\Bin\amd64\MSBuild.exe'
    & $msBuild `
        (Join-Path $projectDirectory 'LiXin-ElectricityQuery.vcxproj') `
        '/m' `
        '/nologo' `
        '/verbosity:minimal' `
        '/property:GenerateFullPaths=true' `
        "/target:$Target" `
        "/property:Configuration=$Configuration" `
        '/property:Platform=x64' `
        '/consoleloggerparameters:Summary;ForceNoAlign'
    exit $LASTEXITCODE
}

$androidRegistryRoot = 'HKCU:\Software\Xamarin\VisualStudio'
$androidConfiguration = Get-ChildItem -LiteralPath $androidRegistryRoot |
    ForEach-Object {
        $androidKey = Join-Path $_.PSPath 'Android'
        if (Test-Path -LiteralPath $androidKey) {
            Get-ItemProperty -LiteralPath $androidKey
        }
    } |
    Where-Object { $_.AndroidSdkDirectory -and $_.JavaSdkDirectory } |
    Select-Object -First 1

if (-not $androidConfiguration) {
    throw 'Visual Studio Android SDK and JDK configuration was not found'
}

$androidSdk = $androidConfiguration.AndroidSdkDirectory
$javaSdk = $androidConfiguration.JavaSdkDirectory
$androidNdkPath = Join-Path (Split-Path -Parent $androidSdk) 'AndroidNDK\android-ndk-r27c'
if (-not (Test-Path -LiteralPath (Join-Path $androidNdkPath 'source.properties'))) {
    throw 'Android NDK r27c was not found'
}

$gradleVersion = '9.4.1'
$gradleChecksum = '2AB2958F2A1E51120C326CAD6F385153BB11EE93B3C216C5FC' +
    'CEBFDFBB7EC6CB'
$gradleRoot = Join-Path $projectDirectory ".gradle\bootstrap\gradle-$gradleVersion"
$gradleExecutable = Join-Path $gradleRoot 'bin\gradle.bat'
if (-not (Test-Path -LiteralPath $gradleExecutable)) {
    $bootstrapDirectory = Split-Path -Parent $gradleRoot
    $gradleArchive = Join-Path $bootstrapDirectory "gradle-$gradleVersion-bin.zip"
    New-Item -ItemType Directory -Path $bootstrapDirectory -Force | Out-Null
    Invoke-WebRequest `
        -Uri "https://services.gradle.org/distributions/gradle-$gradleVersion-bin.zip" `
        -OutFile $gradleArchive
    if ((Get-FileHash -Algorithm SHA256 -LiteralPath $gradleArchive).Hash -ne $gradleChecksum) {
        Remove-Item -LiteralPath $gradleArchive -Force
        throw 'Gradle distribution checksum verification failed'
    }
    Expand-Archive -LiteralPath $gradleArchive -DestinationPath $bootstrapDirectory -Force
    Remove-Item -LiteralPath $gradleArchive -Force
}

$androidNdkDrive = $null
foreach ($candidateDrive in @('Z:', 'Y:', 'X:', 'W:', 'V:', 'U:', 'T:', 'S:', 'R:', 'Q:', 'P:')) {
    if (-not (Test-Path -LiteralPath "$candidateDrive\")) {
        cmd.exe /d /c "subst $candidateDrive `"$androidNdkPath`"" | Out-Null
        if ($LASTEXITCODE -eq 0) {
            $androidNdkDrive = $candidateDrive
            break
        }
    }
}
if (-not $androidNdkDrive) {
    throw 'No free drive letter is available for the Android NDK'
}

$env:JAVA_HOME = $javaSdk
$env:ANDROID_HOME = $androidSdk
$env:ANDROID_SDK_ROOT = $androidSdk
$env:ANDROID_NDK_HOME = "$androidNdkDrive\"
$env:GRADLE_USER_HOME = Join-Path $projectDirectory '.gradle\user-home'

$variant = if ($Configuration -eq 'FastBuild') { 'FastBuild' } else { 'Production' }
$variantDirectory = if ($Configuration -eq 'FastBuild') { 'fastBuild' } else { 'production' }
$gradleTasks = if ($Target -eq 'Rebuild') {
    @('clean', ":app:assemble$variant")
}
else {
    @(":app:assemble$variant")
}

try {
    & $gradleExecutable `
        '--project-dir' (Join-Path $projectDirectory 'android') `
        '--console=plain' `
        '--warning-mode=all' `
        $gradleTasks
    $androidBuildExitCode = $LASTEXITCODE
}
finally {
    cmd.exe /d /c "subst $androidNdkDrive /d" | Out-Null
}
if ($androidBuildExitCode -ne 0) {
    exit $androidBuildExitCode
}

$sourceApk = Join-Path $projectDirectory "android\app\build\outputs\apk\$variantDirectory\app-$variantDirectory.apk"
$outputDirectoryName = if ($Configuration -eq 'FastBuild') {
    'android-fastbuild-version'
}
else {
    'android-production-version'
}
$outputDirectory = Join-Path $projectDirectory "dist\$outputDirectoryName"
New-Item -ItemType Directory -Path $outputDirectory -Force | Out-Null
Copy-Item `
    -LiteralPath $sourceApk `
    -Destination (Join-Path $outputDirectory 'LiXin-ElectricityQuery.apk') `
    -Force

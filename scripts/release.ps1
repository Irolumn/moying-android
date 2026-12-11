[CmdletBinding()]
param(
    [string]$NotesFile,
    [string]$SdkPath,
    [string]$JdkPath,
    [string]$Owner = 'Irolumn',
    [string]$Repo = 'moying-android',
    [string]$ExpectedCertSha256 = '6d4af550622f76eca753da11f804b01ddc4dde125e3370b467d81773defc0107',
    [string]$InstallDevice,
    [switch]$SkipTests,
    [switch]$VerifyOnly,
    [switch]$AllowDirty
)

# 墨映 Android 自动化发布脚本：严格按 AGENTS.md 约定完成测试、打包、badging/签名/Baseline Profile 核验、
# Git 提交与标签推送、GitHub Release 草稿上传与回环 SHA-256 校验，最后正式发布并复核公网下载可用。
$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
Push-Location $repoRoot

function Resolve-Jdk17([string]$Preferred) {
    $candidates = if ($Preferred) { @($Preferred) } else {
        @(
            $env:JAVA_HOME,
            (Join-Path $repoRoot '..\..\work\toolchains\jdk17'),
            (Join-Path $env:USERPROFILE 'work\toolchains\jdk17')
        )
    }
    foreach ($candidate in $candidates) {
        if (-not $candidate) { continue }
        $javaExe = Join-Path $candidate 'bin\java.exe'
        if (-not (Test-Path -LiteralPath $javaExe -PathType Leaf)) { continue }
        $prev = $ErrorActionPreference
        try {
            $ErrorActionPreference = 'Continue'
            $ver = (& $javaExe -version 2>&1 | Out-String)
        } finally {
            $ErrorActionPreference = $prev
        }
        if ($ver -match 'version "17\.') { return (Resolve-Path -LiteralPath $candidate).Path }
    }
    throw '未找到 JDK 17，请用 -JdkPath 指定。'
}

function Resolve-AndroidSdk([string]$Preferred) {
    if ($Preferred -and (Test-Path -LiteralPath (Join-Path $Preferred 'platforms\android-35\android.jar'))) {
        return (Resolve-Path -LiteralPath $Preferred).Path
    }
    $candidates = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA 'Android\Sdk'), 'C:\AndroidGlassSdk')
    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path -LiteralPath (Join-Path $candidate 'platforms\android-35\android.jar'))) {
            return (Resolve-Path -LiteralPath $candidate).Path
        }
    }
    throw '未找到 Android SDK Platform 35，请用 -SdkPath 指定。'
}

function Invoke-NativeQuiet([string]$Exe, [string[]]$NativeArgs) {
    $prev = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        $output = & $Exe @NativeArgs 2>&1
        return [pscustomobject]@{ ExitCode = $LASTEXITCODE; Output = $output }
    } finally {
        $ErrorActionPreference = $prev
    }
}

function Run-GitDirect([string[]]$GitArgs) {
    $oldHttp = $env:HTTP_PROXY
    $oldHttps = $env:HTTPS_PROXY
    try {
        Remove-Item Env:HTTP_PROXY -ErrorAction SilentlyContinue
        Remove-Item Env:HTTPS_PROXY -ErrorAction SilentlyContinue
        $res = Invoke-NativeQuiet 'git' (@('-c', 'http.version=HTTP/1.1') + $GitArgs)
        if ($res.ExitCode -ne 0) {
            throw ("git {0} 失败：`n{1}" -f ($GitArgs -join ' '), ($res.Output | Out-String))
        }
        return $res.Output
    } finally {
        if ($null -ne $oldHttp) { $env:HTTP_PROXY = $oldHttp }
        if ($null -ne $oldHttps) { $env:HTTPS_PROXY = $oldHttps }
    }
}

try {
    # 1. 解析版本号并确认工作区干净
    $gradleContent = Get-Content -LiteralPath (Join-Path $repoRoot 'app\build.gradle.kts') -Raw -Encoding UTF8
    $appIdMatch = [regex]::Match($gradleContent, 'applicationId\s*=\s*"([^"]+)"')
    $versionNameMatch = [regex]::Match($gradleContent, 'versionName\s*=\s*"([^"]+)"')
    $versionCodeMatch = [regex]::Match($gradleContent, 'versionCode\s*=\s*(\d+)')
    if (-not ($appIdMatch.Success -and $versionNameMatch.Success -and $versionCodeMatch.Success)) {
        throw '无法从 app/build.gradle.kts 解析 applicationId / versionName / versionCode。'
    }
    $appId = $appIdMatch.Groups[1].Value
    $versionName = $versionNameMatch.Groups[1].Value
    $versionCode = $versionCodeMatch.Groups[1].Value
    $tagName = "v$versionName"
    $assetName = "moying-$versionName.apk"

    $dirty = (& git status --porcelain)
    if ($dirty -and -not $AllowDirty) {
        throw "工作区存在未提交改动，发布构建必须与提交一致。请先提交后再运行，或使用 -AllowDirty 仅做本地验证。"
    }
    $headCommit = (& git rev-parse HEAD).Trim()
    Write-Host "准备发布：appId=$appId, versionName=$versionName, versionCode=$versionCode, commit=$headCommit"

    # 2. 执行单元测试与 Release 构建
    $tasks = if ($SkipTests) {
        @(':app:assembleRelease')
    } else {
        @(':app:testDebugUnitTest', ':app:compileDebugAndroidTestKotlin', ':app:assembleRelease')
    }
    $buildParams = @{ Task = $tasks; SkipInstall = $true }
    if ($JdkPath) { $buildParams.JdkPath = $JdkPath }
    if ($SdkPath) { $buildParams.SdkPath = $SdkPath }
    & (Join-Path $repoRoot 'build-debug.ps1') @buildParams

    $apkRelativePath = 'app\build\outputs\apk\release\app-release.apk'
    $apkPath = Join-Path $repoRoot $apkRelativePath
    if (-not (Test-Path -LiteralPath $apkPath -PathType Leaf)) {
        throw "未找到构建产物：$apkPath"
    }

    # 3. 使用 Android SDK aapt 与 apksigner 严格核对包名、版本号、签名证书及 Baseline Profile
    $jdk = Resolve-Jdk17 $JdkPath
    $sdk = Resolve-AndroidSdk $SdkPath
    $buildToolsRoot = Join-Path $sdk 'build-tools'
    $latestBuildTools = Get-ChildItem -LiteralPath $buildToolsRoot -Directory |
        Sort-Object { [version]($_.Name -replace '[^0-9.]', '') } -Descending |
        Select-Object -First 1
    if (-not $latestBuildTools) { throw "未在 $buildToolsRoot 找到 Android build-tools。" }

    $aaptExe = Join-Path $latestBuildTools.FullName 'aapt.exe'
    $apksignerBat = Join-Path $latestBuildTools.FullName 'apksigner.bat'

    $badgingRes = Invoke-NativeQuiet $aaptExe @('dump', 'badging', $apkRelativePath)
    $badging = ($badgingRes.Output | Out-String)
    if ($badgingRes.ExitCode -ne 0) { throw "aapt dump badging 失败：$badging" }
    if ($badging -notmatch "package: name='$([regex]::Escape($appId))' versionCode='$([regex]::Escape($versionCode))' versionName='$([regex]::Escape($versionName))'") {
        throw "APK badging 与 Gradle 版本不一致：`n$($badging.Split("`n")[0])"
    }
    Write-Host "aapt 核验通过：$appId ($versionName / $versionCode)"

    $oldJavaHome = $env:JAVA_HOME
    try {
        $env:JAVA_HOME = $jdk
        $certRes = Invoke-NativeQuiet $apksignerBat @('verify', '--print-certs', $apkRelativePath)
        $certOutput = ($certRes.Output | Out-String)
        if ($certRes.ExitCode -ne 0) { throw "apksigner 签名校验失败：$certOutput" }
    } finally {
        $env:JAVA_HOME = $oldJavaHome
    }
    if ($certOutput -notmatch "(?i)SHA-256 digest:\s*$([regex]::Escape($ExpectedCertSha256))") {
        throw "签名证书 SHA-256 与预期分发指纹不一致！预期：$ExpectedCertSha256`n实际：$certOutput"
    }
    Write-Host "apksigner 签名核验通过：SHA-256=$ExpectedCertSha256"

    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::OpenRead($apkPath)
    try {
        $profEntry = $zip.Entries | Where-Object { $_.FullName -eq 'assets/dexopt/baseline.prof' } | Select-Object -First 1
        if (-not $profEntry) { throw 'Release APK 缺少预编译 assets/dexopt/baseline.prof！' }
        Write-Host "Baseline Profile 核验通过：assets/dexopt/baseline.prof ($($profEntry.Length) bytes)"
    } finally {
        $zip.Dispose()
    }

    $apkSize = (Get-Item -LiteralPath $apkPath).Length
    $apkSha256 = (Get-FileHash -LiteralPath $apkPath -Algorithm SHA256).Hash.ToLowerInvariant()
    Write-Host "APK 大小：$apkSize bytes；SHA-256：$apkSha256"

    if ($VerifyOnly) {
        Write-Host 'VerifyOnly 模式：本地构建与签名核验全部通过。'
        return
    }

    # 4. 打标签并直连推送 main 与版本标签，再用 ls-remote 复核
    $existingTag = (& git tag -l $tagName | Out-String).Trim()
    if (-not $existingTag) {
        & git tag -a $tagName -m "墨映 $tagName"
        if ($LASTEXITCODE -ne 0) { throw "创建标签 $tagName 失败。" }
    } else {
        $tagCommit = (& git rev-list -n 1 $tagName | Out-String).Trim()
        if ($tagCommit -ne $headCommit) {
            throw "本地标签 $tagName 指向 $tagCommit，与当前提交 $headCommit 不一致！"
        }
    }

    Write-Host "推送 main 与标签 $tagName 到 origin..."
    Run-GitDirect @('push', 'origin', 'main') | Out-Null
    Run-GitDirect @('push', 'origin', $tagName) | Out-Null

    $remoteTagLines = @(Run-GitDirect @('ls-remote', '--tags', 'origin', "refs/tags/$tagName", "refs/tags/$tagName^{}") | ForEach-Object { $_.ToString().Trim() })
    $remoteTarget = ($remoteTagLines | Where-Object { $_ -match '\^\{\}$' } | Select-Object -First 1)
    if (-not $remoteTarget) { $remoteTarget = ($remoteTagLines | Select-Object -First 1) }
    if (-not $remoteTarget -or -not $remoteTarget.StartsWith($headCommit)) {
        throw "远端标签核验失败：$($remoteTagLines -join "`n")（预期提交：$headCommit）"
    }
    Write-Host "远端标签核验通过：$tagName -> $headCommit"

    # 5. 创建/复用 GitHub Draft Release，上传 APK，回环校验 SHA-256，发布并复核公网下载
    $nodeArgs = @(
        'scripts\github-release.mjs',
        '--owner', $Owner,
        '--repo', $Repo,
        '--tag', $tagName,
        '--commit', $headCommit,
        '--version-code', $versionCode,
        '--apk', $apkRelativePath,
        '--asset', $assetName
    )
    if ($NotesFile) { $nodeArgs += @('--notes', $NotesFile) }

    $oldHttp = $env:HTTP_PROXY
    $oldHttps = $env:HTTPS_PROXY
    try {
        Remove-Item Env:HTTP_PROXY -ErrorAction SilentlyContinue
        Remove-Item Env:HTTPS_PROXY -ErrorAction SilentlyContinue
        $nodeRes = Invoke-NativeQuiet 'node' $nodeArgs
        $nodeRes.Output | ForEach-Object { Write-Host $_ }
        if ($nodeRes.ExitCode -ne 0) { throw "GitHub Release 发布失败，退出码：$($nodeRes.ExitCode)" }
    } finally {
        if ($null -ne $oldHttp) { $env:HTTP_PROXY = $oldHttp }
        if ($null -ne $oldHttps) { $env:HTTPS_PROXY = $oldHttps }
    }

    # 6. 正式发布复核通过后，更新仓库根目录 update.json 并推送到 main（不改动已打好的 v<ver> 标签），供国内客户端零服务器检测新版。
    $notesText = if ($NotesFile -and (Test-Path -LiteralPath $NotesFile -PathType Leaf)) {
        (Get-Content -LiteralPath $NotesFile -Raw -Encoding UTF8).Trim() `
            -replace '\{\{APK_SHA256\}\}', $apkSha256 `
            -replace '\{\{APK_SIZE\}\}', $apkSize `
            -replace '\{\{VERSION_CODE\}\}', $versionCode `
            -replace '\{\{COMMIT\}\}', $headCommit
    } else {
        "墨映 $tagName 正式版"
    }
    $updateManifest = [ordered]@{
        versionName = $versionName
        versionCode = [int]$versionCode
        apkSize     = [long]$apkSize
        apkSha256   = $apkSha256
        apkUrl      = "https://github.com/$Owner/$Repo/releases/download/$tagName/$assetName"
        htmlUrl     = "https://github.com/$Owner/$Repo/releases/tag/$tagName"
        notes       = $notesText
    }
    $updateJsonPath = Join-Path $repoRoot 'update.json'
    [IO.File]::WriteAllText($updateJsonPath, ($updateManifest | ConvertTo-Json -Depth 4) + "`n", [Text.UTF8Encoding]::new($false))
    $updateDirty = (& git status --porcelain -- update.json | Out-String).Trim()
    if ($updateDirty) {
        & git add update.json
        & git commit -m "chore(release): publish update.json for $tagName"
        if ($LASTEXITCODE -eq 0) {
            Run-GitDirect @('push', 'origin', 'main') | Out-Null
            Write-Host "已同步更新并推送 update.json（$tagName）"
        }
    }

    if ($InstallDevice) {
        $adbExe = Join-Path $sdk 'platform-tools\adb.exe'
        if (Test-Path -LiteralPath $adbExe -PathType Leaf) {
            Write-Host "正在覆盖安装到设备 $InstallDevice..."
            & $adbExe -s $InstallDevice install -r $apkPath
            if ($LASTEXITCODE -ne 0) { throw "ADB 安装失败，退出码：$LASTEXITCODE" }
        }
    }
}
finally {
    Pop-Location
}

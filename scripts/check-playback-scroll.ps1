# Run against a disposable emulator. The debug build and test runner share its app data directory.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-\d+$')][string]$Serial,
    [ValidateRange(1, 240)][int]$MinFps = 24,
    [ValidateRange(1, 1000)][int]$MaxP95Ms = 150,
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'
function Invoke-RegressionAdb([string[]]$Arguments) {
    $output = & adb -s $Serial @Arguments
    if ($LASTEXITCODE -ne 0) { throw "ADB failed on $Serial. $output" }
    return $output
}

$mediaName = "moying-recovery-$([guid]::NewGuid().ToString('N')).mp4"
$local = Join-Path ([IO.Path]::GetTempPath()) $mediaName
$directory = '/sdcard/Android/data/com.moying.app/files'
$runner = 'com.moying.app.test/com.moying.app.SourceDeletionInstrumentation'
$pushed = $false
Push-Location (Join-Path $PSScriptRoot '..')
try {
    Get-Command ffmpeg -ErrorAction Stop | Out-Null
    if ((Invoke-RegressionAdb @('shell','getprop','sys.boot_completed')) -ne '1') { throw 'Emulator has not finished booting' }
    if (!$SkipBuild) {
        ./build-debug.ps1 -Task ':app:testDebugUnitTest', ':app:assembleDebug', ':app:assembleDebugAndroidTest' -SkipInstall
    }
    Invoke-RegressionAdb @('install','-r','-t','app/build/outputs/apk/debug/app-debug.apk')
    Invoke-RegressionAdb @('install','-r','-t','app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')
    Invoke-RegressionAdb @('shell','input','keyevent','KEYCODE_WAKEUP')
    Invoke-RegressionAdb @('shell','wm','dismiss-keyguard')
    & ffmpeg -loglevel error -f lavfi -i 'testsrc2=size=480x270:rate=24:duration=45' -f lavfi -i 'anullsrc=r=44100:cl=stereo:d=45' -c:v libx264 -pix_fmt yuv420p -preset ultrafast -g 24 -crf 33 -c:a aac -movflags +faststart $local
    if ($LASTEXITCODE -ne 0) { throw 'Cannot generate test video' }
    Invoke-RegressionAdb @('shell','mkdir','-p',$directory)
    Invoke-RegressionAdb @('push',$local,"$directory/$mediaName")
    $pushed = $true
    foreach ($suite in @('scroll-frames','playback-recovery')) {
        $report = Invoke-RegressionAdb @('shell','am','instrument','-w','-r','-e','suite',$suite,
            '-e','mediaFile',$mediaName,'-e','minFps',"$MinFps",'-e','maxP95Ms',"$MaxP95Ms",$runner)
        $report
        if (!($report -match '^INSTRUMENTATION_CODE: -1') -or $report -match 'INSTRUMENTATION_FAILED|failureCount=[1-9]') {
            throw "$suite did not pass"
        }
    }
} finally {
    if ($pushed) { & adb -s $Serial shell rm -f "$directory/$mediaName" }
    if (Test-Path -LiteralPath $local) { Remove-Item -LiteralPath $local }
    Pop-Location
}

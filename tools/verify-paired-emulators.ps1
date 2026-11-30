param(
    [Parameter(Mandatory=$true)][string]$BabyApk,
    [Parameter(Mandatory=$true)][string]$ParentApk,
    [ValidatePattern('^emulator-[0-9]+$')][string]$Baby = 'emulator-5556',
    [ValidatePattern('^emulator-[0-9]+$')][string]$Parent = 'emulator-5558',
    [ValidateSet('Smoke','Regression','Soak')][string]$Mode = 'Regression',
    [ValidateRange(1,20)][int]$ModeCycles = 20,
    [ValidateRange(1,10)][int]$NetworkCycles = 10,
    [ValidateRange(1,480)][int]$SoakMinutes = 60
)
[Console]::OutputEncoding=[Text.Encoding]::UTF8
$ErrorActionPreference='Continue'
$adb=Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
$pkg='com.homebabymonitor'
function adbRun($d,[string[]]$args2){$o=& $adb -s $d @args2;if($LASTEXITCODE -ne 0){throw "ADB failed on $d"};return $o}
function ui($d){ for($i=0;$i -lt 4;$i++){ & $adb -s $d shell rm -f /sdcard/hbm-reg.xml; & $adb -s $d shell uiautomator dump /sdcard/hbm-reg.xml | Out-Null; & $adb -s $d pull /sdcard/hbm-reg.xml "$env:TEMP\hbm-$d-reg.xml" 2>$null | Out-Null; if($LASTEXITCODE -eq 0){return [xml]([IO.File]::ReadAllText("$env:TEMP\hbm-$d-reg.xml"))}; Start-Sleep 1 }; throw "UI dump failed: $d"}
function node($x,$label){$x.SelectNodes('//node') | Where-Object {$_.GetAttribute('text') -eq $label} | Select-Object -First 1}
function tap($d,$n){if(!$n){throw 'UI element missing'};$m=[regex]::Matches($n.GetAttribute('bounds'),'\d+'); & $adb -s $d shell input tap ([int](([int]$m[0].Value+[int]$m[2].Value)/2)) ([int](([int]$m[1].Value+[int]$m[3].Value)/2))}
function waitText($d,$label,$seconds=35){$until=(Get-Date).AddSeconds($seconds); do {$x=ui $d;$n=node $x $label;if($n){return $n}; Start-Sleep 1}while((Get-Date) -lt $until);throw "Missing expected UI text: $label"}
if ($Baby -eq $Parent) { throw 'Two distinct emulators required' }
foreach ($d in @($baby,$parent)) {
    if ((adbRun $d @('shell','getprop','ro.kernel.qemu')) -ne '1') { throw 'Test only accepts emulators' }
}
foreach ($apk in @($BabyApk,$ParentApk)) {
    if (!(Test-Path -LiteralPath $apk -PathType Leaf)) { throw 'APK not found' }
}
try{
foreach($d in @($baby,$parent)){
$deadline=(Get-Date).AddSeconds(150); do {$boot=(& $adb -s $d shell getprop sys.boot_completed 2>$null);if($boot -eq '1'){break};Start-Sleep 2}while((Get-Date) -lt $deadline);if($boot -ne '1'){throw "Boot failed: $d"}
& $adb -s $d shell input keyevent 224
& $adb -s $d shell input keyevent 82
& $adb -s $d shell svc wifi enable
& $adb -s $d shell am force-stop $pkg
$apk = if ($d -eq $baby) { $BabyApk } else { $ParentApk }
adbRun $d @('install','-r',$apk)
adbRun $d @('logcat','-c') | Out-Null
foreach($p in @('android.permission.CAMERA','android.permission.RECORD_AUDIO','android.permission.NEARBY_WIFI_DEVICES','android.permission.POST_NOTIFICATIONS')){adbRun $d @('shell','pm','grant',$pkg,$p)}
& $adb -s $d shell am start -W -n "$pkg/.ui.MainActivity"
}
tap $baby (waitText $baby 'Рация')
[void](waitText $baby 'Ожидание родительского телефона')
$x=ui $baby
$pin=($x.SelectNodes('//node')|ForEach-Object {$_.GetAttribute('text')}|Where-Object {($_ -replace '[ -]','') -match '^[0-9A-Z]{20}$'}|Select-Object -First 1) -replace '[ -]',''
$ip=(& $adb -s $baby shell ip -4 addr show wlan0 | Select-String 'inet (\d+\.\d+\.\d+\.\d+)/'|Select-Object -First 1).Matches[0].Groups[1].Value
if(!$pin -or !$ip){throw 'Pairing data missing'}
tap $parent (waitText $parent 'Ввести код вручную')
$x=ui $parent;$edits=@($x.SelectNodes('//node[@class="android.widget.EditText"]'))
tap $parent $edits[0];& $adb -s $parent shell input text $pin;& $adb -s $parent shell input keyevent 4
$x=ui $parent;$edits=@($x.SelectNodes('//node[@class="android.widget.EditText"]'))
if(($edits[0].GetAttribute('text') -replace '[ -]','') -ne $pin){throw 'PIN input failed'}
tap $parent $edits[1];& $adb -s $parent shell input text $ip;& $adb -s $parent shell input keyevent 4
$x=ui $parent;$edits=@($x.SelectNodes('//node[@class="android.widget.EditText"]'))
if($edits[1].GetAttribute('text') -ne $ip){throw 'IP input failed'}
tap $parent (node $x 'Подключиться')
[void](waitText $parent 'Рация' 45); [void](waitText $parent 'Звук поступает' 45);Write-Output 'PASS: audio RTP on upgraded WebRTC'
tap $baby (waitText $baby 'Видео');[void](waitText $parent 'Видео идёт' 45);Write-Output 'PASS: audio to video'
if ($Mode -eq 'Smoke') {
    tap $baby (waitText $baby 'Рация')
    [void](waitText $parent 'Рация' 45); [void](waitText $parent 'Звук поступает' 45)
    Write-Output 'PASS: audio / video / audio'
    exit 0
}
if ($Mode -eq 'Soak') {
    $end = (Get-Date).AddMinutes($SoakMinutes)
    $samples = 0
    while ((Get-Date) -lt $end) {
        [void](waitText $parent 'Видео идёт' 5)
        foreach ($d in @($baby,$parent)) {
            if (!((& $adb -s $d shell dumpsys activity services $pkg) -match 'isForeground=true')) { throw 'Foreground service missing' }
        }
        $samples++
        Start-Sleep 30
    }
    Write-Output "PASS: sampled video and foreground services for $SoakMinutes minutes ($samples samples)"
    exit 0
}
for ($i=1; $i -le $ModeCycles; $i++) {
    tap $baby (waitText $baby 'Рация')
    [void](waitText $parent 'Рация' 45); [void](waitText $parent 'Звук поступает' 45)
    tap $baby (waitText $baby 'Видео')
    [void](waitText $parent 'Видео идёт' 45)
    Write-Output "PASS: mode cycle $i"
}
$until=(Get-Date).AddSeconds(30)
do {
  $found=(& $adb -s $parent logcat -d -s RtcEngine:I | Select-String 'Expiring feedback sent' | Select-Object -Last 1)
  if($found){break}; Start-Sleep 2
}while((Get-Date) -lt $until)
if(!$found){throw 'Parent did not send expiring feedback'}
Write-Output 'PASS: parent sent expiring feedback'
if(!(& $adb -s $baby logcat -d -s RtcEngine:I | Select-String 'Expiring feedback channel open')){throw 'Baby feedback channel not open'}
Write-Output 'PASS: child feedback channel open'
$q=& $adb -s $baby shell su 0 tc qdisc show dev wlan0
if(-not ($q -match 'noqueue.*root')){throw 'Unexpected root qdisc; not modifying'}
& $adb -s $baby shell su 0 tc qdisc add dev wlan0 root handle 1234: netem delay 450ms loss 3% rate 96kbit limit 100
if($LASTEXITCODE -ne 0){throw 'Network shaping failed'}
try {
  Start-Sleep 18
  & $adb -s $baby logcat -d -s RtcEngine:I | Select-String 'Video sender ceiling|Expiring feedback channel open' | Select-Object -Last 10
  & $adb -s $baby shell su 0 tc -s qdisc show dev wlan0
}finally{& $adb -s $baby shell su 0 tc qdisc del dev wlan0 root handle 1234:}
[void](waitText $parent 'Видео идёт' 60)
Write-Output 'PASS: video available after impairment'
tap $baby (waitText $baby 'Рация')
[void](waitText $parent 'Рация' 45); [void](waitText $parent 'Звук поступает' 45)
Write-Output 'PASS: audio mode after impairment'
for ($i=1; $i -le $NetworkCycles; $i++) {
    $targets = switch ($i % 3) { 0 { @($baby,$parent) }; 1 { $baby }; 2 { $parent } }
    foreach ($d in $targets) { adbRun $d @('shell','svc','wifi','disable') | Out-Null }
    Start-Sleep 12
    if (node (ui $parent) 'Звук поступает') { throw 'False live status during Wi-Fi loss' }
    foreach ($d in $targets) { adbRun $d @('shell','svc','wifi','enable') | Out-Null }
    [void](waitText $parent 'Рация' 60); [void](waitText $parent 'Звук поступает' 60)
    Write-Output "PASS: network cycle $i"
}
tap $baby (waitText $baby 'Видео')
[void](waitText $parent 'Видео идёт' 45)
Write-Output 'PASS: video after reconnect'
$x=ui $parent
$full=$x.SelectNodes('//node') | Where-Object {$_.GetAttribute('content-desc') -eq 'Развернуть видео на весь экран'} | Select-Object -First 1
tap $parent $full
Start-Sleep 1
$systemHint=node (ui $parent) 'Got it'
if ($systemHint) { tap $parent $systemHint; Start-Sleep 1 }
& $adb -s $parent shell input keyevent 4
[void](waitText $parent 'Видео идёт' 20)
Write-Output 'PASS: fullscreen back preserves session'
foreach($nightMode in @('yes','no')){
  & $adb -s $parent shell cmd uimode night $nightMode
  [void](waitText $parent 'Видео идёт' 20)
  Write-Output "PASS: theme change $nightMode preserves stream"
}
& $adb -s $baby shell input keyevent 223
& $adb -s $parent shell input keyevent 223
Start-Sleep 12
foreach($d in @($baby,$parent)){
  if(-not ((& $adb -s $d shell dumpsys activity services $pkg) -match 'isForeground=true')){throw "FGS not active $d"}
  & $adb -s $d shell input keyevent 224
  & $adb -s $d shell input keyevent 82
}
[void](waitText $parent 'Видео идёт' 45)
Write-Output 'PASS: both foreground services retained after screen off'
exit 0
}catch {Write-Output $_;exit 1}finally{& $adb -s $baby shell svc wifi enable; & $adb -s $parent shell svc wifi enable;foreach($d in @($baby,$parent)){& $adb -s $d shell rm -f /sdcard/hbm-reg.xml;Remove-Item -LiteralPath "$env:TEMP\hbm-$d-reg.xml" -ErrorAction SilentlyContinue}}

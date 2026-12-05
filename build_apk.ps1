$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$work = 'C:\Users\Public\wbuild'   # ASCII-путь: aapt2 не понимает кириллицу в аргументах

Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $work | Out-Null
Copy-Item -Recurse (Join-Path $root 'src\weatherwall') (Join-Path $work 'proj')
Copy-Item (Join-Path $root 'src\keystore.jks') (Join-Path $work 'proj\keystore.jks')
Copy-Item -Recurse (Join-Path $root 'tools\bt35\android-15') (Join-Path $work 'bt')
New-Item -ItemType Directory -Force -Path (Join-Path $work 'plat') | Out-Null
Copy-Item (Join-Path $root 'tools\plat33\android-13\android.jar') (Join-Path $work 'plat\android.jar')

$proj = Join-Path $work 'proj'
$bt = Join-Path $work 'bt'
$jar = Join-Path $work 'plat\android.jar'
$build = Join-Path $work 'build'
$outAscii = Join-Path $work 'WeatherWall_new.apk'
$out = Join-Path $root 'WeatherWall_new.apk'

New-Item -ItemType Directory -Force -Path (Join-Path $build 'gen'), (Join-Path $build 'classes'), (Join-Path $build 'dex') | Out-Null

Write-Host '== 1/6 aapt2 compile =='
& "$bt\aapt2.exe" compile --dir (Join-Path $proj 'res') -o (Join-Path $build 'res.zip')
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }

Write-Host '== 2/6 aapt2 link =='
& "$bt\aapt2.exe" link -o (Join-Path $build 'base.apk') `
  -I $jar `
  --manifest (Join-Path $proj 'AndroidManifest.xml') `
  --java (Join-Path $build 'gen') `
  --min-sdk-version 29 --target-sdk-version 29 `
  --version-code 2 --version-name '1.1' `
  (Join-Path $build 'res.zip')
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

Write-Host '== 3/6 javac =='
$sources = @()
$sources += Get-ChildItem -Recurse (Join-Path $proj 'src') -Filter *.java | ForEach-Object { $_.FullName }
$sources += Get-ChildItem -Recurse (Join-Path $build 'gen') -Filter *.java | ForEach-Object { $_.FullName }
$srcList = Join-Path $build 'sources.txt'
[System.IO.File]::WriteAllLines($srcList, $sources)
& javac -encoding UTF-8 --release 8 -g -nowarn -classpath $jar -d (Join-Path $build 'classes') "@$srcList"
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }
Write-Host ("class files: " + (Get-ChildItem -Recurse (Join-Path $build 'classes') -Filter *.class).Count)

Write-Host '== 4/6 d8 =='
$classes = @()
$classes += Get-ChildItem -Recurse (Join-Path $build 'classes') -Filter *.class | ForEach-Object { $_.FullName }
& "$bt\d8.bat" --release --lib $jar --min-api 29 --output (Join-Path $build 'dex') $classes
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }

Write-Host '== 5/6 add classes.dex + zipalign =='
$base = Join-Path $build 'base.apk'
$tmp = $base + '.tmp'
$dex = Join-Path $build 'dex\classes.dex'
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zin = [System.IO.Compression.ZipFile]::OpenRead($base)
$zout = [System.IO.Compression.ZipFile]::Open($tmp, [System.IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($entry in $zin.Entries) {
        $ne = $zout.CreateEntry($entry.FullName, [System.IO.Compression.CompressionLevel]::Optimal)
        $s = $entry.Open(); $d = $ne.Open()
        try { $s.CopyTo($d) } finally { $s.Dispose(); $d.Dispose() }
    }
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zout, $dex, 'classes.dex', [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
} finally { $zin.Dispose(); $zout.Dispose() }
Copy-Item $tmp $base -Force
& "$bt\zipalign.exe" -f -p 4 $base (Join-Path $build 'aligned.apk')
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed' }

Write-Host '== 6/6 sign =='
$ks = Join-Path $proj 'keystore.jks'
if (-not (Test-Path $ks)) {
    & 'C:\Program Files\Java\jdk-25\bin\keytool.exe' -genkeypair -v -keystore $ks -storepass weatherwall -keypass weatherwall `
      -alias weatherwall -keyalg RSA -keysize 2048 -validity 10000 `
      -dname 'CN=WeatherWall, OU=Home, O=Personal, C=RU' | Out-Null
}
& "$bt\apksigner.bat" sign --ks $ks --ks-pass pass:weatherwall `
  --key-pass pass:weatherwall --ks-key-alias weatherwall `
  --out $outAscii (Join-Path $build 'aligned.apk')
if ($LASTEXITCODE -ne 0) { throw 'apksigner failed' }
& "$bt\apksigner.bat" verify --print-certs $outAscii
Copy-Item $outAscii $out -Force
Write-Host ("BUILD OK: " + $out)

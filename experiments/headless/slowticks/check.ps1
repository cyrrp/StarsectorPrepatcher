param(
    [Parameter(Mandatory=$true)][string]$Game,
    [ValidateSet('core','nex','aotd')][string]$Scenario = 'core'
)
$ErrorActionPreference = 'Stop'
$root = (Get-Item -LiteralPath $Game).FullName
$jdk = Join-Path $root 'jdk-28+29\bin'
if (!(Test-Path -LiteralPath "$jdk\javac.exe")) { $jdk = Join-Path $root 'jdk-28+13\bin' }
$work = New-Item -ItemType Directory -Path (Join-Path ([System.IO.Path]::GetTempPath()) ([System.IO.Path]::GetRandomFileName()))
try {
    $bin = Join-Path $root 'Headless'
    $core = Join-Path $root 'starsector-core'
    $cp = @($work.FullName, "$bin\WindowsHost.jar", "$bin\host.jar", "$bin\core.jar", "$bin\client.jar",
            "$core\starfarer.api.jar", "$core\starfarer_obf.jar", "$core\fs.common_obf.jar", "$core\json.jar",
            "$root\mikohime\lwjgl.jar", "$root\mikohime\lwjgl_util.jar") -join ';'
    $sources = 'WindowsTicks.java','SlowTicks.java','ExecutionProbe.java','DemandCheck.java',
               '..\..\..\source\headless\example\Sector.java' | ForEach-Object { Join-Path $PSScriptRoot $_ }
    & "$jdk\javac.exe" -encoding UTF-8 -proc:none -cp $cp -d $work.FullName $sources
    if ($LASTEXITCODE) { throw 'Cannot compile the campaign check' }
    & "$jdk\java.exe" -Xmx128m -cp $cp WindowsTicks $root $Scenario
    if ($LASTEXITCODE) { throw 'Campaign check failed' }
} finally {
    $work.Delete($true)
}

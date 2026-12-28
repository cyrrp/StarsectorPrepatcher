$ErrorActionPreference = 'Stop'
$modRoot = (Resolve-Path $PSScriptRoot).Path
function Find-GameRoot([string] $startPath) {
    $candidate = [IO.DirectoryInfo]::new($startPath)
    while ($null -ne $candidate) {
        if (Test-Path -LiteralPath (Join-Path $candidate.FullName 'starsector-core') -PathType Container) {
            return $candidate.FullName
        }
        $candidate = $candidate.Parent
    }
    throw "Could not find a Starsector root above $startPath."
}
$gameRoot = if ($env:STARSECTOR_ROOT) { (Resolve-Path -LiteralPath $env:STARSECTOR_ROOT).Path } else { Find-GameRoot $modRoot }
$core = Join-Path $gameRoot 'starsector-core'
$build = Join-Path $modRoot '.build'
$agentRawClasses = Join-Path $build 'agent-raw-classes'
$asmRawClasses = Join-Path $build 'asm-raw-classes'
$agentClasses = Join-Path $build 'agent-classes'
$buildClasses = Join-Path $build 'build-classes'
$bootstrapClasses = Join-Path $build 'bootstrap-classes'
foreach ($buildDirectory in @($agentRawClasses, $asmRawClasses, $agentClasses, $buildClasses, $bootstrapClasses)) {
    $resolvedBuildDirectory = [IO.Path]::GetFullPath($buildDirectory)
    if (-not $resolvedBuildDirectory.StartsWith([IO.Path]::GetFullPath($build) + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
        throw "Build directory escapes .build: $buildDirectory"
    }
    foreach ($candidate in @($build, $resolvedBuildDirectory)) {
        if ((Test-Path -LiteralPath $candidate) -and ((Get-Item -LiteralPath $candidate).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw "Refusing linked build directory: $candidate"
        }
    }
    if (Test-Path -LiteralPath $resolvedBuildDirectory) { Remove-Item -LiteralPath $resolvedBuildDirectory -Recurse -Force }
}
New-Item -ItemType Directory -Force $agentRawClasses, $asmRawClasses, $agentClasses, $buildClasses, $bootstrapClasses, (Join-Path $modRoot 'agent'), (Join-Path $modRoot 'jars') | Out-Null
$agentSources = Get-ChildItem -Recurse -Filter *.java (Join-Path $modRoot 'source\agent') | ForEach-Object FullName
$buildSources = Get-ChildItem -Recurse -Filter *.java (Join-Path $modRoot 'source\build') | ForEach-Object FullName
$bootstrapSources = Get-ChildItem -Recurse -Filter *.java (Join-Path $modRoot 'source\bootstrap') | ForEach-Object FullName
$asmCore = Join-Path $modRoot 'lib\asm-9.11.1.jar'
$asmTree = Join-Path $modRoot 'lib\asm-tree-9.11.1.jar'
$asmAnalysis = Join-Path $modRoot 'lib\asm-analysis-9.11.1.jar'
$asmCommons = Join-Path $modRoot 'lib\asm-commons-9.11.1.jar'
$buildCp = @($asmCore,$asmCommons,$asmTree,$asmAnalysis) -join ';'
$agentSource = Join-Path $modRoot 'source/agent'
$bindingsSource = Join-Path $agentSource 'com/starsector/prepatcher/agent/RoleBindings.java'
& javac -encoding UTF-8 --release 17 -cp $buildCp -sourcepath $agentSource -d $buildClasses $buildSources $bindingsSource
if ($LASTEXITCODE -ne 0) { throw 'Build tools compilation failed.' }
$bindings = Join-Path $build 'game-bindings.tsv'
$compileCore = Join-Path $build 'compile-core'
New-Item -ItemType Directory -Force $compileCore | Out-Null
& java -cp "$buildClasses;$buildCp" com.starsector.prepatcher.agent.RoleBindings $core $bindings
if ($LASTEXITCODE -ne 0) { throw 'Game binding discovery failed.' }
foreach ($gameJar in @('starfarer_obf.jar','fs.common_obf.jar','fs.sound_obf.jar','starfarer.api.jar')) {
    & java -cp "$buildClasses;$buildCp" com.starsector.prepatcher.build.NamespaceJarTool $bindings (Join-Path $core $gameJar) (Join-Path $compileCore $gameJar)
    if ($LASTEXITCODE -ne 0) { throw "Cannot prepare compile-time game classes: $gameJar" }
}
$zstd = Join-Path $modRoot 'lib/zstd-jni-1.5.7-4-x64.jar'
$agentCp = @($zstd,(Join-Path $compileCore 'starfarer.api.jar'),(Join-Path $compileCore 'starfarer_obf.jar'),(Join-Path $compileCore 'fs.common_obf.jar'),(Join-Path $compileCore 'fs.sound_obf.jar'),(Join-Path $core 'lwjgl.jar'),(Join-Path $core 'lwjgl_util.jar'),(Join-Path $core 'json.jar'),$buildCp) -join ';'
$bootstrapCp = @((Join-Path $core 'starfarer.api.jar'),(Join-Path $core 'starfarer_obf.jar'),(Join-Path $core 'log4j-1.2.9.jar')) -join ';'
# A full checkout path for each source can exceed Windows' command line limit.
$utf8 = New-Object Text.UTF8Encoding($false)
$sourceList = Join-Path $build 'agent-sources.args'
[IO.File]::WriteAllLines($sourceList, [string[]]($agentSources | ForEach-Object { '"' + $_.Replace('\', '/') + '"' }), $utf8)
& javac '-J-Dfile.encoding=UTF-8' -encoding UTF-8 --release 17 -cp $agentCp -d $agentRawClasses "@$sourceList"
if ($LASTEXITCODE -ne 0) { throw 'Agent compilation failed.' }
& javac -encoding UTF-8 --release 17 -cp $bootstrapCp -d $bootstrapClasses $bootstrapSources
if ($LASTEXITCODE -ne 0) { throw 'Bootstrap compilation failed.' }

# Extract only the runtime ASM components. A build-only ASM Commons pass then moves
# every ASM class and every agent reference into the private Prepatcher namespace.
foreach ($asmJarName in @('asm-9.11.1.jar','asm-tree-9.11.1.jar','asm-analysis-9.11.1.jar','asm-commons-9.11.1.jar')) {
    $asmJarPath = Join-Path $modRoot "lib\$asmJarName"
    if (-not (Test-Path -LiteralPath $asmJarPath -PathType Leaf)) {
        throw "Required ASM library is missing: $asmJarPath"
    }
    Push-Location $asmRawClasses
    try {
        & jar xf $asmJarPath
        if ($LASTEXITCODE -ne 0) { throw "Failed to extract $asmJarName into agent class tree." }
    } finally {
        Pop-Location
    }
}
& java -cp "$buildClasses;$buildCp" com.starsector.prepatcher.build.AsmRelocator $agentClasses $agentRawClasses $asmRawClasses
if ($LASTEXITCODE -ne 0) { throw 'ASM relocation failed.' }
Push-Location $agentClasses
try {
    & jar xf $zstd
    if ($LASTEXITCODE -ne 0) { throw "Failed to extract Zstandard." }
} finally { Pop-Location }
$asmLicenseTarget = Join-Path $agentClasses 'META-INF\LICENSES\ASM.txt'
New-Item -ItemType Directory -Force (Split-Path -Parent $asmLicenseTarget) | Out-Null
Copy-Item -LiteralPath (Join-Path $modRoot 'lib\ASM-LICENSE.txt') -Destination $asmLicenseTarget -Force

$binaryEncoding = [Text.Encoding]::GetEncoding(28591)
foreach ($classFile in Get-ChildItem -LiteralPath $agentClasses -Filter *.class -File -Recurse) {
    $classText = $binaryEncoding.GetString([IO.File]::ReadAllBytes($classFile.FullName))
    if ($classText.Contains('org/objectweb/asm') -or $classText.Contains('jdk/internal/org/objectweb/asm')) {
        throw "Unrelocated ASM reference remains in $($classFile.FullName)"
    }
}
$agentManifest = Join-Path $build 'agent.mf'
$bootstrapManifest = Join-Path $build 'bootstrap.mf'
[IO.File]::WriteAllText($agentManifest, "Manifest-Version: 1.0`nImplementation-Title: StarsectorPrepatcher Agent`nImplementation-Version: 0.25.1`nPremain-Class: com.starsector.prepatcher.agent.PrepatcherAgent`nCan-Redefine-Classes: false`nCan-Retransform-Classes: false`n`n", $utf8)
[IO.File]::WriteAllText($bootstrapManifest, "Manifest-Version: 1.0`nImplementation-Title: StarsectorPrepatcher Bootstrap`nImplementation-Version: 0.25.1`n`n", $utf8)
$agentJar = Join-Path $modRoot 'agent\StarsectorPrepatcherAgent.jar'
& jar --create --file $agentJar --manifest $agentManifest --date=2026-01-01T00:00:00Z -C $agentClasses .
if ($LASTEXITCODE -ne 0) { throw 'Agent JAR creation failed.' }
& jar --create --file (Join-Path $modRoot 'jars\StarsectorPrepatcherBootstrap.jar') --manifest $bootstrapManifest --date=2026-01-01T00:00:00Z -C $bootstrapClasses .
if ($LASTEXITCODE -ne 0) { throw 'Bootstrap JAR creation failed.' }

# RuntimeInstaller reads these classfiles as bytes from the agent JAR and
# defines them in the target game loader. Keep them as normal class entries,
# but never link to them from the agent control-loader classes.
$requiredRuntimePayload = @(
    'com/fs/starfarer/api/StarsectorPrepatcherAudio.class',
    'com/fs/starfarer/api/StarsectorPrepatcherNormalCache.class',
    'com/fs/starfarer/api/StarsectorPrepatcherPreload.class',
    'com/fs/starfarer/api/StarsectorPrepatcherNormalCache$Issued.class',
    'com/fs/starfarer/api/StarsectorPrepatcherShipVariants.class',
    'com/fs/starfarer/api/StarsectorPrepatcherTextureSources.class',
    'com/fs/starfarer/api/StarsectorPrepatcherDocuments.class',
    'com/fs/starfarer/api/StarsectorPrepatcherFactionTagIndex.class',
    'com/fs/starfarer/api/StarsectorPrepatcherRuleIdIndex.class',
    'com/fs/starfarer/api/StarsectorPrepatcherSaveStreams.class',
    'com/fs/starfarer/api/StarsectorPrepatcherHooks.class',
    'com/fs/starfarer/api/StarsectorPrepatcherHyperspaceHooks.class',
    'com/fs/starfarer/api/StarsectorPrepatcherRuntimeBridge.class',
    'com/fs/starfarer/api/StarsectorPrepatcherCoreWorldsRuntime.class',
    'com/fs/starfarer/api/StarsectorPrepatcherTempModHooks.class',
    'com/fs/starfarer/api/StarsectorPrepatcherPresentationHooks.class',
    'com/fs/starfarer/api/StarsectorPrepatcherStrategicJumpIndex.class',
    'com/fs/starfarer/api/StarsectorPrepatcherMarketShareRuntime.class',
    'com/fs/starfarer/api/StarsectorPrepatcherDistantContacts.class',
    'com/fs/starfarer/api/StarsectorPrepatcherPointUpdates.class',
    'com/fs/starfarer/api/StarsectorPrepatcherPointSleep.class',
    'com/fs/starfarer/api/StarsectorPrepatcherPointGroups.class',
    'com/fs/starfarer/api/StarsectorPrepatcherCursorRadar.class',
    'com/fs/starfarer/api/StarsectorPrepatcherAnchorMotion.class',
    'com/fs/starfarer/api/StarsectorPrepatcherMarketIteration.class'
    'com/fs/starfarer/api/StarsectorPrepatcherEconomyHotpathRuntime.class'
)
$agentEntries = @(& jar tf $agentJar)
if ($LASTEXITCODE -ne 0) { throw 'Could not inspect the agent JAR.' }
foreach ($entry in $requiredRuntimePayload) {
    if ($agentEntries -cnotcontains $entry) {
        throw "Required target-loader runtime payload is missing from the agent JAR: $entry"
    }
}
$expectedRuntimePayloadCount = 166
$runtimePayloadEntries = @($agentEntries | Where-Object {
    $_ -cmatch '^com/fs/starfarer/api/StarsectorPrepatcher[^/]*\.class$'
})
if ($runtimePayloadEntries.Count -ne $expectedRuntimePayloadCount) {
    throw "Target-loader runtime payload inventory changed: expected $expectedRuntimePayloadCount class entries, found $($runtimePayloadEntries.Count)."
}

# Keep the release manifest synchronized with the exact tree produced by this build.
# Runtime logs, build intermediates and SHA256SUMS.txt itself are intentionally excluded.
$checksumFiles = [System.Collections.Generic.List[System.IO.FileInfo]]::new()
Get-ChildItem -LiteralPath $modRoot -File -Force | Where-Object {
    $_.Name -notin @('SHA256SUMS.txt', '.git') -and
    $_.Name -cnotlike 'StarsectorPrepatcher-*.zip' -and
    $_.Name -cnotlike 'StarsectorPrepatcher-*.zip.sha256'
} | ForEach-Object { $checksumFiles.Add($_) }
foreach ($directory in @('agent', 'decisions', 'docs', 'jars', 'lib', 'media', 'profiles', 'scripts', 'source', 'tools')) {
    Get-ChildItem -LiteralPath (Join-Path $modRoot $directory) -File -Force -Recurse |
        ForEach-Object { $checksumFiles.Add($_) }
}
$logsReadme = Join-Path $modRoot 'logs\README.txt'
if (-not (Test-Path -LiteralPath $logsReadme -PathType Leaf)) {
    throw 'Required checksum input logs\README.txt is missing.'
}
$checksumFiles.Add((Get-Item -LiteralPath $logsReadme -Force))

[string[]] $checksumRelativePaths = $checksumFiles | ForEach-Object {
    $_.FullName.Substring($modRoot.Length + 1).Replace('\', '/')
}
[Array]::Sort($checksumRelativePaths, [StringComparer]::Ordinal)
$checksumLines = foreach ($relativePath in $checksumRelativePaths) {
    $nativePath = $relativePath.Replace('/', [IO.Path]::DirectorySeparatorChar)
    $digest = (Get-FileHash -LiteralPath (Join-Path $modRoot $nativePath) -Algorithm SHA256).Hash.ToLowerInvariant()
    "$digest  $relativePath"
}
$checksumTarget = Join-Path $modRoot 'SHA256SUMS.txt'
$checksumTemp = Join-Path $build 'SHA256SUMS.txt.tmp'
$checksumBackup = Join-Path $build 'SHA256SUMS.txt.bak'
[IO.File]::WriteAllText($checksumTemp, (($checksumLines -join "`n") + "`n"), $utf8)
if (Test-Path -LiteralPath $checksumTarget -PathType Leaf) {
    [IO.File]::Replace($checksumTemp, $checksumTarget, $checksumBackup)
    Remove-Item -LiteralPath $checksumBackup -Force
} else {
    [IO.File]::Move($checksumTemp, $checksumTarget)
}

Write-Host 'Build and checksum manifest completed.' -ForegroundColor Green

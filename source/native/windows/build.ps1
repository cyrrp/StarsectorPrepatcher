# Run in the x64 Visual Studio developer shell with JAVA_HOME set to a JDK.
param([switch]$Test)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../../..").Path
$lib = Join-Path $root 'lib/windows'
$build = Join-Path $root '.build/audio'
$null = New-Item -ItemType Directory -Force $build
Push-Location $build
try {
    tar.exe -xf "$lib/openal-soft-1.25.2.tar.gz" openal-soft-1.25.2/include
    if ($LASTEXITCODE) { throw 'OpenAL Soft headers unavailable' }
    $options = @('/nologo','/std:c++17','/W4','/wd4191','/WX','/MT','/O2',
        "/I$env:JAVA_HOME/include","/I$env:JAVA_HOME/include/win32",'/Iopenal-soft-1.25.2/include')
    cl.exe @options /LD "$PSScriptRoot/FollowDefaultAudioDevice.cpp" /link /Brepro
    if ($LASTEXITCODE) { throw 'Audio bridge compilation failed' }
    if ($Test) {
        Copy-Item "$lib/StarsectorPrepatcherOpenAL.dll" . -Force
        cl.exe @options "$PSScriptRoot/AudioDeviceSmoke.cpp"
        if ($LASTEXITCODE) { throw 'Audio test compilation failed' }
        .\AudioDeviceSmoke.exe
        if ($LASTEXITCODE) { throw 'Audio test failed' }
    }
    Copy-Item FollowDefaultAudioDevice.dll $lib -Force
} finally {
    Pop-Location
}

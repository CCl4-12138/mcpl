# 从标签对应的源码与正式 JAR 生成两个平台共用的发布包。
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string] $Source,
    [Parameter(Mandatory)][ValidatePattern('^v[0-9]+\.[0-9]+\.[0-9]+$')][string] $Tag,
    [Parameter(Mandatory)][string] $OutputDirectory
)

$ErrorActionPreference = 'Stop'

function Read-GradleProperty([string] $Path, [string] $Name) {
    $line = @(Get-Content -LiteralPath $Path | Where-Object { $_ -match "^$Name=" })
    if ($line.Count -ne 1) { throw "Expected exactly one '$Name' in $Path." }
    return $line[0].Substring($Name.Length + 1).Trim()
}

$version = $Tag.Substring(1)
$properties = Join-Path $Source 'gradle.properties'
if ((Read-GradleProperty $properties mod_version) -cne $version) {
    throw "$Tag does not match mod_version in the tagged commit."
}
$minecraft = Read-GradleProperty $properties minecraft_version
if ($minecraft -notmatch '^[0-9]+\.[0-9]+(\.[0-9]+)?$') { throw "Invalid Minecraft version '$minecraft'." }

$changelog = Get-Content -LiteralPath (Join-Path $Source 'CHANGELOG.md') -Raw
$escapedVersion = [regex]::Escape($version)
$section = [regex]::Match($changelog, "(?ms)^## $escapedVersion[ \t]*\r?\n(.*?)(?=^## |\z)")
if (!$section.Success -or [string]::IsNullOrWhiteSpace($section.Groups[1].Value)) {
    throw "CHANGELOG.md must contain a nonempty section for $version."
}
$notes = $section.Groups[1].Value.Trim()

# 精确选取游戏用的 JAR，避免发布源码包或之前的构建产物。
$name = "mcpl-neoforge-$minecraft-$version.jar"
$jar = (Resolve-Path -LiteralPath (Join-Path $Source "build/libs/$name")).Path
$archive = [IO.Compression.ZipFile]::OpenRead($jar)
try {
    $entry = $archive.GetEntry('META-INF/neoforge.mods.toml')
    if ($null -eq $entry) { throw "$name has no NeoForge metadata." }
    $reader = [IO.StreamReader]::new($entry.Open())
    try { $metadata = $reader.ReadToEnd() }
    finally { $reader.Dispose() }
    if ($metadata -notmatch "(?m)^version=`"$escapedVersion`"\r?$" -or $metadata -notmatch '(?m)^modId="mcpl"\r?$') {
        throw "$name does not declare MCPL $version."
    }
} finally {
    $archive.Dispose()
}

$curseforge = @{
    changelog = $notes
    changelogType = 'markdown'
    displayName = "MCPL $version"
    gameVersionNames = @($minecraft, 'NeoForge', 'Java 21', 'Client', 'Server')
    releaseType = 'release'
    relations = @{
        projects = @(
            @{ slug = 'mekanism'; type = 'requiredDependency' }
            @{ slug = 'mekanism-generators'; type = 'optionalDependency' }
        )
    }
}

New-Item -ItemType Directory -Path $OutputDirectory -Force | Out-Null
Copy-Item -LiteralPath $jar -Destination (Join-Path $OutputDirectory $name)
$notes | Set-Content -LiteralPath (Join-Path $OutputDirectory 'release-notes.md') -Encoding utf8NoBOM
$curseforge | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $OutputDirectory 'curseforge.json') -Encoding utf8NoBOM
$hash = (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash.ToLowerInvariant()
"$hash  $name" | Set-Content -LiteralPath (Join-Path $OutputDirectory 'SHA256SUMS') -Encoding ascii

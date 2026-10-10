[CmdletBinding()]
param([Parameter(Mandatory)][string]$ExpectedWindowsIdentity,
      [string]$UploadRoot='C:\RowadData\uploads',
      [string]$StatusRoot='C:\RowadData\status')
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
if(-not $IsWindows -or -not [Environment]::Is64BitProcess -or $PSVersionTable.PSVersion.Major -lt 7){throw 'Windows x64 / PowerShell 7 required.'}
if([string]::IsNullOrWhiteSpace($ExpectedWindowsIdentity) -or
   $ExpectedWindowsIdentity -ne [Security.Principal.WindowsIdentity]::GetCurrent().Name){throw 'Run as the approved hosting identity.'}
foreach($item in @(@{path=$UploadRoot;expected='C:\RowadData\uploads'},@{path=$StatusRoot;expected='C:\RowadData\status'})){
    $full=[IO.Path]::GetFullPath($item.path).TrimEnd('\')
    if(-not $full.Equals($item.expected,[StringComparison]::OrdinalIgnoreCase)){throw 'Only the approved local file/status roots are accepted.'}
    $walk=$full
    while($walk){if((Get-Item -LiteralPath $walk -Force -ErrorAction Stop).Attributes -band [IO.FileAttributes]::ReparsePoint){throw 'Linked host path refused.'};$walk=[IO.Path]::GetDirectoryName($walk)}
    Assert-RowadProtectedDirectory $full
}
$drive=[IO.DriveInfo]::new([IO.Path]::GetPathRoot([IO.Path]::GetFullPath($UploadRoot)))
if(-not $drive.IsReady -or $drive.DriveType -ne [IO.DriveType]::Fixed -or $drive.DriveFormat -ne 'NTFS'){throw 'Upload host volume must be a ready local fixed NTFS disk.'}
$total=[long]$drive.TotalSize;$usable=[long]$drive.AvailableFreeSpace
if($total -le 0 -or $usable -lt 0 -or $usable -gt $total){throw 'Host disk measurement invalid.'}
$now=[DateTimeOffset]::UtcNow.ToString('o')
# Disk measurement does not certify clock accuracy. Preserve that distinction.
$body="schemaVersion=1`ncheckedAtUtc=$now`ndiskTotalBytes=$total`ndiskUsableBytes=$usable`nclockState=NOT_CHECKED`n"
$bytes=[Text.UTF8Encoding]::new($false).GetBytes($body)
if($bytes.Length -gt 512){throw 'Host status exceeds executable reader bound.'}
$target=Join-Path $StatusRoot 'rowad-host-status.properties'
if(Test-Path -LiteralPath $target){Assert-RowadProtectedFile $target}
$temporary=Join-Path $StatusRoot ('rowad-host-status.'+[guid]::NewGuid().ToString('N')+'.tmp')
try{
    $stream=[IO.FileStream]::new($temporary,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
    try{$stream.Write($bytes,0,$bytes.Length);$stream.Flush($true)}finally{$stream.Dispose()}
    Assert-RowadProtectedFile $temporary
    [IO.File]::Move($temporary,$target,$true)
    Assert-RowadProtectedFile $target
}finally{[Array]::Clear($bytes,0,$bytes.Length);if(Test-Path -LiteralPath $temporary -PathType Leaf){Remove-Item -LiteralPath $temporary -Force}}
Write-Output "Measured upload host volume $($drive.Name) at $now; totalBytes=$total usableBytes=$usable."

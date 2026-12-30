#requires -Version 7.3
[CmdletBinding()]
param([switch]$Rotate,[switch]$Qa30)
$ErrorActionPreference='Stop'
$relative=if ($Qa30) { 'data/qa30/qa30-models/owner' } else { 'data/model-owner' }
$folder=Join-Path (Split-Path $PSScriptRoot) $relative
$file=Join-Path $folder 'verifier'
if ((Test-Path -LiteralPath $file) -ne $Rotate.IsPresent) {
    throw 'Для смены существующего секрета используйте -Rotate. Для первой настройки не указывайте этот параметр.'
}
[void][IO.Directory]::CreateDirectory($folder)
if ((Get-Item -LiteralPath $folder).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Проверьте каталог' }
if ($IsWindows) {
    $acl=[Security.AccessControl.DirectorySecurity]::new()
    $acl.SetAccessRuleProtection($true,$false)
    $who=[Security.Principal.WindowsIdentity]::GetCurrent().User
    $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new(
        $who,'FullControl','ContainerInherit,ObjectInherit','None','Allow'))
    [IO.FileSystemAclExtensions]::SetAccessControl([IO.DirectoryInfo]::new($folder),$acl)
} else {
    [IO.File]::SetUnixFileMode($folder,[IO.UnixFileMode]'UserRead,UserWrite,UserExecute')
}
function Get-OwnerProof([byte[]]$Salt) {
    $inputSecret=Read-Host 'Секрет владельца (12–256 символов)' -AsSecureString
    try {
        if ($inputSecret.Length -lt 12 -or $inputSecret.Length -gt 256) { throw 'Проверьте длину секрета' }
        $bytes=[Text.Encoding]::UTF8.GetBytes([Net.NetworkCredential]::new('',$inputSecret).Password)
        try {
            [Convert]::ToHexString([Security.Cryptography.Rfc2898DeriveBytes]::Pbkdf2(
                $bytes,$Salt,600000,[Security.Cryptography.HashAlgorithmName]::SHA256,32)).ToLowerInvariant()
        } finally { [Array]::Clear($bytes,0,$bytes.Length) }
    } finally { $inputSecret.Dispose() }
}
$salt=[Security.Cryptography.RandomNumberGenerator]::GetBytes(16)
$proof=Get-OwnerProof $salt
Write-Host 'Повторите ввод'
if ($proof -cne (Get-OwnerProof $salt)) { throw 'Секреты не совпали' }
$staged=Join-Path $folder ([guid]::NewGuid().ToString('N'))
[IO.File]::WriteAllText($staged,([Convert]::ToHexString($salt).ToLowerInvariant()+':'+$proof))
[IO.File]::Move($staged,$file,$Rotate.IsPresent)
Write-Host 'Проверочное значение обновлено. Подключите каталог только для чтения и задайте MODEL_OWNER_FILE.'

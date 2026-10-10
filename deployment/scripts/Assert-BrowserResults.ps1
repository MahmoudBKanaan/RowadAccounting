[CmdletBinding()]
param([Parameter(Mandatory)][string] $ReportPath)
$ErrorActionPreference = 'Stop'
if (-not (Test-Path -LiteralPath $ReportPath -PathType Leaf)) {
    throw 'Browser verification requires a JUnit report; process exit alone is insufficient.'
}
$settings = [Xml.XmlReaderSettings]::new()
$settings.DtdProcessing = [Xml.DtdProcessing]::Prohibit
$settings.XmlResolver = $null
$reader = [Xml.XmlReader]::Create([IO.Path]::GetFullPath($ReportPath), $settings)
try { $report = [Xml.XmlDocument]::new(); $report.XmlResolver = $null; $report.Load($reader) }
finally { $reader.Dispose() }
$cases = @($report.SelectNodes('//testcase'))
if ($cases.Count -eq 0) { throw 'Browser verification executed no test cases.' }
$skipped = @($cases | Where-Object { $_.SelectSingleNode('skipped') })
$failed = @($cases | Where-Object { $_.SelectSingleNode('failure|error') })
if ($skipped.Count -or $failed.Count) {
    throw "Browser verification incomplete: $($cases.Count) cases, $($skipped.Count) skipped, $($failed.Count) failed. Required scenarios must execute and pass."
}
Write-Output "Browser result gate: $($cases.Count) cases passed; zero skipped. This covers only the selected invocation; release acceptance also requires every declared specialized case."

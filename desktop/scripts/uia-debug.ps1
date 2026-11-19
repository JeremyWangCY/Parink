<#
.SYNOPSIS
  GoRP Windows UI Automation (UIA) 控制树导出与按控件定位截图工具（issue #23）。
  仅作本地开发/验收调试使用，不进入生产 UI，也不依赖 CDP 9222 调试端口。

.EXAMPLE
  # 列出当前 GoRP 窗口下所有 gorp-* 稳定 AutomationId 控件
  pwsh -File desktop/scripts/uia-debug.ps1 -Action list

.EXAMPLE
  # 导出完整 UIA 控件树到 JSON 文件
  pwsh -File desktop/scripts/uia-debug.ps1 -Action tree -MaxDepth 8 -OutFile .verify-win/uia-tree.json

.EXAMPLE
  # 截取整个 GoRP 主窗口
  pwsh -File desktop/scripts/uia-debug.ps1 -Action capture -OutFile .verify-win/main.png

.EXAMPLE
  # 按 AutomationId 定位截取特定区域（如 Inspector 或设置中心）
  pwsh -File desktop/scripts/uia-debug.ps1 -Action capture -AutomationId gorp-inspector -OutFile .verify-win/inspector.png

.EXAMPLE
  # 按 UIA Name 定位截取控件
  pwsh -File desktop/scripts/uia-debug.ps1 -Action capture -Name "设置与 API Key" -OutFile .verify-win/settings-btn.png
#>

[CmdletBinding()]
param(
  [Parameter(Mandatory = $false)]
  [ValidateSet('list', 'tree', 'capture')]
  [string]$Action = 'list',

  [string]$WindowTitle = 'GoRP',
  [string]$ProcessName = 'gorp-desktop',
  [string]$AutomationId = '',
  [string]$Name = '',
  [int]$MaxDepth = 10,
  [string]$OutFile = '',
  [switch]$FocusWindow
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

Add-Type -AssemblyName UIAutomationClient
Add-Type -AssemblyName UIAutomationTypes
Add-Type -AssemblyName System.Drawing
Add-Type -AssemblyName System.Windows.Forms

Add-Type @"
using System;
using System.Runtime.InteropServices;

public static class GorpWin32 {
  [DllImport("user32.dll")]
  public static extern bool SetForegroundWindow(IntPtr hWnd);

  [DllImport("user32.dll")]
  public static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);

  [DllImport("user32.dll")]
  public static extern bool SetProcessDPIAware();
}
"@

[void][GorpWin32]::SetProcessDPIAware()

function Find-GorpWindow {
  $root = [System.Windows.Automation.AutomationElement]::RootElement
  $children = $root.FindAll(
    [System.Windows.Automation.TreeScope]::Children,
    [System.Windows.Automation.Condition]::TrueCondition
  )

  $procIds = @(Get-Process -Name $ProcessName -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Id)

  for ($i = 0; $i -lt $children.Count; $i++) {
    $win = $children.Item($i)
    $pidMatch = ($procIds.Count -gt 0) -and ($procIds -contains $win.Current.ProcessId)
    $titleMatch = $win.Current.Name -eq $WindowTitle -or $win.Current.Name -like "$WindowTitle*"
    if ($pidMatch -and $titleMatch) {
      return $win
    }
  }

  for ($i = 0; $i -lt $children.Count; $i++) {
    $win = $children.Item($i)
    if ($win.Current.Name -eq $WindowTitle) {
      return $win
    }
  }

  throw "未找到 GoRP 窗口（WindowTitle='$WindowTitle', ProcessName='$ProcessName'）。请先启动 GoRP 桌面端。"
}

function Format-Rect([System.Windows.Rect]$rect) {
  if ($rect.IsEmpty -or [double]::IsInfinity($rect.Width) -or [double]::IsInfinity($rect.Height)) {
    return $null
  }
  return [ordered]@{
    x      = [int][Math]::Round($rect.X)
    y      = [int][Math]::Round($rect.Y)
    width  = [int][Math]::Round($rect.Width)
    height = [int][Math]::Round($rect.Height)
  }
}

function Export-Node([System.Windows.Automation.AutomationElement]$el, [int]$depth) {
  $cur = $el.Current
  $node = [ordered]@{
    automationId = $cur.AutomationId
    name         = $cur.Name
    controlType  = ($cur.ControlType.ProgrammaticName -replace '^ControlType\.', '')
    enabled      = [bool]$cur.IsEnabled
    offscreen    = [bool]$cur.IsOffscreen
    bounds       = Format-Rect $cur.BoundingRectangle
    children     = @()
  }

  if ($depth -lt $MaxDepth) {
    $walker = [System.Windows.Automation.TreeWalker]::ControlViewWalker
    $child = $walker.GetFirstChild($el)
    $list = New-Object System.Collections.ArrayList
    while ($null -ne $child) {
      [void]$list.Add((Export-Node -el $child -depth ($depth + 1)))
      $child = $walker.GetNextSibling($child)
    }
    $node.children = $list.ToArray()
  }

  return $node
}

function Collect-GorpIds([System.Windows.Automation.AutomationElement]$el, [int]$depth, [System.Collections.ArrayList]$acc) {
  $cur = $el.Current
  if ($cur.AutomationId -like 'gorp-*') {
    [void]$acc.Add([ordered]@{
      automationId = $cur.AutomationId
      name         = $cur.Name
      controlType  = ($cur.ControlType.ProgrammaticName -replace '^ControlType\.', '')
      enabled      = [bool]$cur.IsEnabled
      offscreen    = [bool]$cur.IsOffscreen
      bounds       = Format-Rect $cur.BoundingRectangle
    })
  }
  if ($depth -ge $MaxDepth) { return }
  $walker = [System.Windows.Automation.TreeWalker]::ControlViewWalker
  $child = $walker.GetFirstChild($el)
  while ($null -ne $child) {
    Collect-GorpIds -el $child -depth ($depth + 1) -acc $acc
    $child = $walker.GetNextSibling($child)
  }
}

function Find-TargetElement([System.Windows.Automation.AutomationElement]$win) {
  if ([string]::IsNullOrWhiteSpace($AutomationId) -and [string]::IsNullOrWhiteSpace($Name)) {
    return $win
  }

  $conds = New-Object System.Collections.ArrayList
  if (-not [string]::IsNullOrWhiteSpace($AutomationId)) {
    [void]$conds.Add((New-Object System.Windows.Automation.PropertyCondition(
      [System.Windows.Automation.AutomationElement]::AutomationIdProperty,
      $AutomationId
    )))
  }
  if (-not [string]::IsNullOrWhiteSpace($Name)) {
    [void]$conds.Add((New-Object System.Windows.Automation.PropertyCondition(
      [System.Windows.Automation.AutomationElement]::NameProperty,
      $Name
    )))
  }

  $condition = if ($conds.Count -eq 1) {
    $conds[0]
  } else {
    New-Object System.Windows.Automation.AndCondition($conds.ToArray([System.Windows.Automation.Condition]))
  }

  $found = $win.FindFirst([System.Windows.Automation.TreeScope]::Subtree, $condition)
  if ($null -eq $found) {
    throw "未找到目标控件（AutomationId='$AutomationId', Name='$Name'）。"
  }
  return $found
}

function Save-ElementScreenshot([System.Windows.Automation.AutomationElement]$win, [System.Windows.Automation.AutomationElement]$target, [string]$path) {
  if ($FocusWindow) {
    $hwnd = [IntPtr]$win.Current.NativeWindowHandle
    if ($hwnd -ne [IntPtr]::Zero) {
      [void][GorpWin32]::ShowWindow($hwnd, 9)
      [void][GorpWin32]::SetForegroundWindow($hwnd)
      Start-Sleep -Milliseconds 250
    }
  }

  $rect = $target.Current.BoundingRectangle
  $bounds = Format-Rect $rect
  if ($null -eq $bounds -or $bounds.width -le 0 -or $bounds.height -le 0) {
    throw "目标控件边界无效（可能被隐藏或在屏幕外）：AutomationId='$($target.Current.AutomationId)', Name='$($target.Current.Name)'。"
  }

  $dir = Split-Path -Parent $path
  if (-not [string]::IsNullOrWhiteSpace($dir) -and -not (Test-Path $dir)) {
    New-Item -ItemType Directory -Path $dir -Force | Out-Null
  }

  $bitmap = New-Object System.Drawing.Bitmap($bounds.width, $bounds.height)
  try {
    $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
    try {
      $graphics.CopyFromScreen($bounds.x, $bounds.y, 0, 0, $bitmap.Size)
    } finally {
      $graphics.Dispose()
    }
    $bitmap.Save($path, [System.Drawing.Imaging.ImageFormat]::Png)
  } finally {
    $bitmap.Dispose()
  }

  return [ordered]@{
    path         = (Resolve-Path $path).Path
    automationId = $target.Current.AutomationId
    name         = $target.Current.Name
    controlType  = ($target.Current.ControlType.ProgrammaticName -replace '^ControlType\.', '')
    bounds       = $bounds
  }
}

$win = Find-GorpWindow

switch ($Action) {
  'list' {
    $acc = New-Object System.Collections.ArrayList
    Collect-GorpIds -el $win -depth 0 -acc $acc
    $json = $acc.ToArray() | ConvertTo-Json -Depth 6
    if (-not [string]::IsNullOrWhiteSpace($OutFile)) {
      $dir = Split-Path -Parent $OutFile
      if (-not [string]::IsNullOrWhiteSpace($dir) -and -not (Test-Path $dir)) { New-Item -ItemType Directory -Path $dir -Force | Out-Null }
      Set-Content -Path $OutFile -Value $json -Encoding utf8
      Write-Output "已导出 $($acc.Count) 个 gorp-* 控件到 $OutFile"
    } else {
      Write-Output $json
    }
  }
  'tree' {
    $tree = Export-Node -el $win -depth 0
    $json = $tree | ConvertTo-Json -Depth ($MaxDepth + 4)
    if (-not [string]::IsNullOrWhiteSpace($OutFile)) {
      $dir = Split-Path -Parent $OutFile
      if (-not [string]::IsNullOrWhiteSpace($dir) -and -not (Test-Path $dir)) { New-Item -ItemType Directory -Path $dir -Force | Out-Null }
      Set-Content -Path $OutFile -Value $json -Encoding utf8
      Write-Output "已导出 UIA 控件树到 $OutFile"
    } else {
      Write-Output $json
    }
  }
  'capture' {
    if ([string]::IsNullOrWhiteSpace($OutFile)) {
      $OutFile = Join-Path $env:TEMP "gorp-uia-capture.png"
    }
    $target = Find-TargetElement -win $win
    $meta = Save-ElementScreenshot -win $win -target $target -path $OutFile
    $meta | ConvertTo-Json -Depth 4
  }
}

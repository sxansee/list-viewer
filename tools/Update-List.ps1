<#
  Update-List.ps1  (безопасная версия от 25.11.2026)
  Обновляет файлы проекта List в папке репозитория из zip-архива.
  Ничего не коммитит и ничего не отправляет в GitHub.

  Запуск (PowerShell):
      powershell -ExecutionPolicy Bypass -File .\Update-List.ps1
  Сначала только посмотреть, что изменится (ничего не меняет и копию не делает):
      powershell -ExecutionPolicy Bypass -File .\Update-List.ps1 -DryRun
  Свои пути:
      powershell -ExecutionPolicy Bypass -File .\Update-List.ps1 -Repo "D:\my-projects\list" -Zip "C:\Users\Имя\Downloads\List-android-project.zip"

  Папка репозитория: если вы запускаете скрипт из папки с .git, это она, иначе D:\my-projects\list.
  Архив ищется в текущей папке, рядом со скриптом, в «Загрузках» и на Рабочем столе (берётся самый новый).

  Что делает скрипт, по порядку:
    1. Проверяет репозиторий (есть .git, адрес похож на list-viewer, это проект List, нет чужих неоформленных
       изменений) и архив. Архив распаковывается во временную папку, а не в репозиторий.
    2. Сравнивает каждый файл архива с файлом в репозитории (по содержимому, переводы строк не важны)
       и печатает план: сколько файлов новых, изменённых, без изменений. Ключ -DryRun на этом заканчивает работу.
    3. Делает полную копию папки в .backups\list-ДАТА (в git она не попадает; хранятся 5 последних, число
       меняется ключом -Keep; совсем без копии: -NoBackup).
    4. Копирует только новые и изменённые файлы архива. Всё остальное в репозитории скрипт НЕ ТРОГАЕТ: чужие
       файлы и папки, .git, .gradle, .idea, build, .backups, local.properties. Единственное удаление: в app\src
       убираются устаревшие файлы, которые отслеживает git и которых нет в новой версии проекта.
    5. Сверяет результат по каждому файлу архива и показывает, что изменилось с точки зрения git.
  Если что-то пошло не так, скрипт печатает красным ОСТАНОВЛЕНО. Это значит: ничего не коммитить
  (git add, commit, push) и прислать весь текст.
#>
param(
    [string]$Zip = "",
    [string]$Repo = "",
    [switch]$DryRun,
    [switch]$NoBackup,
    [int]$Keep = 5
)

$ErrorActionPreference = "Stop"
$script:changed = $false
$script:cancelled = $false
$script:failed = $false
$script:tmp = $null
$script:backup = $null
# Папки, которые скрипт не берёт из архива и не обходит.
$script:skipDirs = @(".git", ".gradle", ".idea", "build", ".backups")

function Say([string]$text, [string]$color = "Gray") {
    Write-Host $text -ForegroundColor $color
}

# Остановка по ответу пользователя: это не ошибка.
function Stop-Update([string]$text) {
    $script:cancelled = $true
    throw $text
}

# Запускает git и возвращает вывод одним текстом без пробелов по краям; ошибка git не прерывает скрипт.
function Invoke-GitText([string[]]$gitArgs) {
    $old = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $text = (& git @gitArgs 2>&1 | Out-String)
    } catch {
        $text = ""
    } finally {
        $ErrorActionPreference = $old
    }
    return $text.Trim()
}

# Запускает git и возвращает вывод по строкам, без обрезки пробелов (в "git status" первый символ строки может быть пробелом).
function Invoke-GitLines([string[]]$gitArgs) {
    $old = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $text = (& git @gitArgs 2>&1 | Out-String)
    } catch {
        $text = ""
    } finally {
        $ErrorActionPreference = $old
    }
    return @($text -split "`r?`n" | Where-Object { $_ -ne "" })
}

# Строки "git status --short" (две буквы состояния, пробел, путь).
function Get-StatusLines([string]$repoPath) {
    return @(Invoke-GitLines @("-C", $repoPath, "status", "--short") | Where-Object { $_ -match '^[ MADRCU?!]{2} ' })
}

function Find-Zip([string]$given) {
    if (-not [string]::IsNullOrWhiteSpace($given)) {
        if (-not (Test-Path -LiteralPath $given -PathType Leaf)) {
            throw ("Архив не найден: " + $given)
        }
        return (Resolve-Path -LiteralPath $given).Path
    }
    $places = @((Get-Location).Path)
    if ($PSScriptRoot) { $places += $PSScriptRoot }
    $places += (Join-Path $env:USERPROFILE "Downloads")
    $places += (Join-Path $env:USERPROFILE "Desktop")
    $found = @()
    foreach ($p in $places) {
        if (Test-Path -LiteralPath $p -PathType Container) {
            $found += @(Get-ChildItem -LiteralPath $p -Filter "List-android-project*.zip" -File -ErrorAction SilentlyContinue)
        }
    }
    if ($found.Count -eq 0) {
        throw "Не нашёл List-android-project.zip ни в текущей папке, ни в Загрузках, ни на Рабочем столе. Положите архив в Загрузки или укажите путь: -Zip ""C:\путь\List-android-project.zip"""
    }
    return ($found | Sort-Object LastWriteTime -Descending | Select-Object -First 1).FullName
}

# Все файлы папки как относительные пути с обратной косой чертой. Папки из $skipDirs не обходятся.
function Get-RelFiles([string]$root, [string[]]$skipDirs) {
    $result = New-Object System.Collections.Generic.List[string]
    $pending = New-Object System.Collections.Generic.Stack[string]
    $pending.Push("")
    while ($pending.Count -gt 0) {
        $rel = $pending.Pop()
        if ($rel -eq "") { $dir = $root } else { $dir = Join-Path $root $rel }
        foreach ($item in @(Get-ChildItem -LiteralPath $dir -Force)) {
            if ($rel -eq "") { $childRel = $item.Name } else { $childRel = $rel + "\" + $item.Name }
            if ($item.PSIsContainer) {
                if ($skipDirs -notcontains $item.Name) { $pending.Push($childRel) }
            } else {
                $result.Add($childRel)
            }
        }
    }
    return $result.ToArray()
}

# Отпечаток содержимого файла. У текстовых файлов переводы строк CRLF и LF считаются одинаковыми,
# у двоичных (в них есть нулевой байт) сравнение побайтовое.
function Get-ContentKey([string]$path) {
    $bytes = [System.IO.File]::ReadAllBytes($path)
    $probe = [Math]::Min($bytes.Length, 8192)
    if ([Array]::IndexOf($bytes, [byte]0, 0, $probe) -lt 0) {
        $latin1 = [System.Text.Encoding]::GetEncoding(28591)
        $bytes = $latin1.GetBytes($latin1.GetString($bytes).Replace("`r`n", "`n"))
    }
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        return [System.BitConverter]::ToString($sha.ComputeHash($bytes))
    } finally {
        $sha.Dispose()
    }
}

# Печатает не больше $limit элементов списка с отступом и меткой.
function Show-Items([string]$prefix, $items, [string]$color, [int]$limit) {
    $all = @($items)
    $shown = 0
    foreach ($item in $all) {
        if ($shown -ge $limit) {
            Say ("    ... и ещё " + ($all.Count - $limit)) "Gray"
            break
        }
        Say ("    " + $prefix + $item) $color
        $shown++
    }
}

function Invoke-Update {
    Say "Update-List: безопасная версия от 25.11.2026" "Cyan"
    if ($DryRun) { Say "Пробный запуск (-DryRun): ничего не будет изменено." "Yellow" }

    # 1. Репозиторий
    $repoGiven = $Repo
    if ([string]::IsNullOrWhiteSpace($repoGiven)) {
        if (Test-Path -LiteralPath (Join-Path (Get-Location).Path ".git")) {
            $repoGiven = (Get-Location).Path
        } else {
            $repoGiven = "D:\my-projects\list"
        }
    }
    if (-not (Test-Path -LiteralPath $repoGiven -PathType Container)) {
        throw ("Папка репозитория не найдена: " + $repoGiven + ". Если репозиторий лежит в другом месте, добавьте -Repo ""D:\путь""")
    }
    $repoPath = (Resolve-Path -LiteralPath $repoGiven).Path.TrimEnd("\")
    if ($repoPath.Length -le 3) {
        throw ("Указан корень диска (" + $repoPath + "). Нужна папка самого репозитория.")
    }
    if (-not (Test-Path -LiteralPath (Join-Path $repoPath ".git"))) {
        throw ("В папке " + $repoPath + " нет .git, значит, это не репозиторий. Проверьте путь.")
    }
    Say ("Репозиторий:     " + $repoPath) "White"

    $gitOk = [bool](Get-Command git -ErrorAction SilentlyContinue)
    $remote = ""
    if ($gitOk) {
        $remote = Invoke-GitText @("-C", $repoPath, "remote", "get-url", "origin")
        if ($remote -match "^(fatal|error)") { $remote = "" }
    }
    if ($remote) {
        Say ("Адрес на GitHub: " + $remote) "White"
    } else {
        Say "Адрес на GitHub узнать не удалось (git не найден или у репозитория нет origin)." "Yellow"
    }
    if ($remote -notmatch "list-viewer") {
        Say "Убедитесь, что это нужная папка: адрес не похож на list-viewer." "Yellow"
        $answer = Read-Host "Продолжить? Введите y и нажмите Enter (любой другой ответ отменит)"
        if ($answer -ne "y") { Stop-Update "Отменено по вашему ответу, ничего не изменено." }
    }
    if (-not (Test-Path -LiteralPath (Join-Path $repoPath "app\src\main\AndroidManifest.xml"))) {
        Say "В этой папке нет app\src\main\AndroidManifest.xml, она не похожа на проект List." "Yellow"
        $answer = Read-Host "Продолжить? Введите y и нажмите Enter (любой другой ответ отменит)"
        if ($answer -ne "y") { Stop-Update "Отменено по вашему ответу, ничего не изменено." }
    }
    if ($gitOk) {
        $before = @(Get-StatusLines $repoPath)
        if ($before.Count -gt 0) {
            Say ("В репозитории уже есть неоформленные изменения (git status): " + $before.Count) "Yellow"
            Show-Items "" $before "Gray" 10
            if (-not $DryRun) {
                $answer = Read-Host "Всё равно обновить? Введите y и нажмите Enter (любой другой ответ отменит)"
                if ($answer -ne "y") { Stop-Update "Отменено по вашему ответу, ничего не изменено. Сначала оформите или отмените эти изменения." }
            }
        }
    }

    # 2. Архив
    $zipPath = Find-Zip $Zip
    $zipInfo = Get-Item -LiteralPath $zipPath
    Say ("Архив:           " + $zipPath + "  (" + [math]::Round($zipInfo.Length / 1MB, 1) + " МБ, изменён " + $zipInfo.LastWriteTime.ToString("dd.MM.yyyy HH:mm") + ")") "White"

    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $script:tmp = Join-Path ([System.IO.Path]::GetTempPath()) ("list-update-" + [guid]::NewGuid().ToString("N"))
    try {
        [System.IO.Compression.ZipFile]::ExtractToDirectory($zipPath, $script:tmp)
    } catch {
        throw ("Не удалось распаковать архив (возможно, он скачался не полностью). " + $_.Exception.Message)
    }

    $src = $null
    foreach ($candidate in @($script:tmp, (Join-Path $script:tmp "List"))) {
        if (Test-Path -LiteralPath (Join-Path $candidate "gradlew")) { $src = $candidate; break }
    }
    if ($null -eq $src) {
        throw "В архиве нет проекта (не нашёл файл gradlew). Похоже, это не тот архив."
    }
    $required = @(
        "settings.gradle.kts",
        "build.gradle.kts",
        "app\build.gradle.kts",
        "app\src\main\AndroidManifest.xml",
        "app\src\main\java\app\fileviewer\MainActivity.kt",
        "app\src\main\java\app\fileviewer\HomeParts.kt",
        "app\src\main\java\app\fileviewer\Backup.kt",
        ".github\workflows\build.yml",
        "README.md"
    )
    foreach ($r in $required) {
        if (-not (Test-Path -LiteralPath (Join-Path $src $r))) {
            throw ("В архиве нет файла " + $r + ". Архив неполный или это старая версия, ничего не заменено.")
        }
    }
    $srcRel = @(Get-RelFiles $src $script:skipDirs | Where-Object { $_ -ne "local.properties" })
    if ($srcRel.Count -lt 60) {
        throw ("В архиве слишком мало файлов (" + $srcRel.Count + "). Архив неполный, ничего не заменено.")
    }
    Say ("Архив проверен, файлов в проекте: " + $srcRel.Count) "Green"

    $inArchive = @{}
    foreach ($rel in $srcRel) { $inArchive[$rel] = $true }
    $tracked = @{}
    if ($gitOk) {
        foreach ($line in @(Invoke-GitLines @("-C", $repoPath, "-c", "core.quotepath=false", "ls-files"))) {
            $tracked[$line.Replace("/", "\")] = $true
        }
    }

    # 3. План: что новое, что изменилось, что устарело
    Say "Сравниваю файлы архива с папкой репозитория..." "Gray"
    $newFiles = New-Object System.Collections.Generic.List[string]
    $changedFiles = New-Object System.Collections.Generic.List[string]
    $sameCount = 0
    foreach ($rel in $srcRel) {
        $to = Join-Path $repoPath $rel
        if (-not (Test-Path -LiteralPath $to -PathType Leaf)) {
            $newFiles.Add($rel)
        } elseif ((Get-ContentKey (Join-Path $src $rel)) -eq (Get-ContentKey $to)) {
            $sameCount++
        } else {
            $changedFiles.Add($rel)
        }
    }

    # Устаревшими считаются только файлы внутри app\src, которых нет в архиве И которые отслеживает git
    # (значит, их можно вернуть из git). Остальные лишние файлы в app\src только показываются.
    $staleFiles = New-Object System.Collections.Generic.List[string]
    $leftover = New-Object System.Collections.Generic.List[string]
    $purgeRoot = Join-Path $repoPath "app\src"
    if (Test-Path -LiteralPath $purgeRoot -PathType Container) {
        foreach ($rel in @(Get-RelFiles $purgeRoot $script:skipDirs)) {
            $full = "app\src\" + $rel
            if (-not $inArchive.ContainsKey($full)) {
                if ($tracked.ContainsKey($full)) { $staleFiles.Add($full) } else { $leftover.Add($full) }
            }
        }
    }

    # Файлы git вне app\src, которых нет в архиве: скрипт их не трогает, но показывает.
    $foreign = New-Object System.Collections.Generic.List[string]
    foreach ($key in $tracked.Keys) {
        if ($key.StartsWith("app\src\", [System.StringComparison]::OrdinalIgnoreCase)) { continue }
        if (-not $inArchive.ContainsKey($key)) { $foreign.Add($key) }
    }
    $foreign.Sort()

    $staleColor = "Gray"
    if ($staleFiles.Count -gt 0) { $staleColor = "Yellow" }
    Say ""
    Say "План обновления:" "White"
    Say ("  новых файлов:      " + $newFiles.Count) "Cyan"
    Say ("  изменённых файлов: " + $changedFiles.Count) "Cyan"
    Say ("  без изменений:     " + $sameCount) "Gray"
    Say ("  устаревших, будут удалены из app\src: " + $staleFiles.Count) $staleColor
    Show-Items "+ " $newFiles "Green" 40
    Show-Items "~ " $changedFiles "Cyan" 40
    Show-Items "- " $staleFiles "Yellow" 40
    if ($leftover.Count -gt 0) {
        Say ("Заметка: в app\src есть файлы, которых нет в архиве и которые git не отслеживает. Скрипт их не трогает: " + $leftover.Count) "Yellow"
        Show-Items "? " $leftover "Gray" 10
    }
    if ($foreign.Count -gt 20) {
        Say ("Заметка: в репозитории " + $foreign.Count + " файлов, которых нет в архиве (похоже, файлы другого проекта). Скрипт их не трогает.") "Yellow"
        Show-Items "= " $foreign "Gray" 8
    } elseif ($foreign.Count -gt 0) {
        Say ("Заметка: в репозитории есть файлы, которых нет в архиве (" + $foreign.Count + "). Скрипт их не трогает.") "Gray"
        Show-Items "= " $foreign "Gray" 8
    }

    if (($newFiles.Count + $changedFiles.Count + $staleFiles.Count) -eq 0) {
        Say ""
        Say "Папка уже соответствует архиву, менять нечего." "Green"
        return
    }
    if ($DryRun) {
        Say ""
        Say "Пробный запуск закончен: ничего не изменено." "Green"
        return
    }
    if ($staleFiles.Count -gt 25) {
        Say ("Удаляется необычно много устаревших файлов: " + $staleFiles.Count + ".") "Yellow"
        $answer = Read-Host "Удалить их? Введите y и нажмите Enter (любой другой ответ отменит, ничего не изменится)"
        if ($answer -ne "y") { Stop-Update "Отменено по вашему ответу, ничего не изменено." }
    }

    # 4. Резервная копия: папка .backups внутри репозитория (она исключена из git)
    $backup = $null
    if (-not $NoBackup) {
        $backupRoot = Join-Path $repoPath ".backups"
        $backup = Join-Path $backupRoot ("list-" + (Get-Date -Format "yyyyMMdd-HHmmss"))
        Say "Делаю резервную копию текущей папки..." "Gray"
        & robocopy $repoPath $backup /E /XD ".git" ".gradle" ".idea" "build" ".backups" /NFL /NDL /NJH /NJS /NP | Out-Null
        if ($LASTEXITCODE -ge 8) {
            throw ("Не удалось сделать резервную копию (код " + $LASTEXITCODE + "). Ничего не изменено.")
        }
        $script:backup = $backup
        Say ("Резервная копия: " + $backup) "Green"
        # Старые копии не копятся без конца: остаются последние (по умолчанию 5).
        $limit = [Math]::Max($Keep, 1)
        $old = @(Get-ChildItem -LiteralPath $backupRoot -Directory -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -match '^list-\d{8}-\d{6}$' } |
            Sort-Object Name -Descending |
            Select-Object -Skip $limit)
        foreach ($d in $old) {
            Remove-Item -LiteralPath $d.FullName -Recurse -Force -ErrorAction SilentlyContinue
            Say ("Удалена старая копия: " + $d.Name) "Gray"
        }
    }

    # 5. Обновление: копируются только новые и изменённые файлы; удаляются только устаревшие из app\src
    $script:changed = $true
    Say "Обновляю файлы..." "Gray"
    foreach ($rel in (@($newFiles) + @($changedFiles))) {
        $from = Join-Path $src $rel
        $to = Join-Path $repoPath $rel
        [void][System.IO.Directory]::CreateDirectory((Split-Path -Parent $to))
        if (Test-Path -LiteralPath $to -PathType Leaf) {
            [System.IO.File]::SetAttributes($to, [System.IO.FileAttributes]::Normal)
        }
        [System.IO.File]::Copy($from, $to, $true)
        [System.IO.File]::SetLastWriteTime($to, (Get-Date))
    }
    foreach ($rel in $staleFiles) {
        $p = Join-Path $repoPath $rel
        [System.IO.File]::SetAttributes($p, [System.IO.FileAttributes]::Normal)
        [System.IO.File]::Delete($p)
    }

    # 6. Сверка: каждый файл архива должен лежать в папке с тем же содержимым, устаревших быть не должно
    Say "Сверяю результат с архивом..." "Gray"
    $bad = New-Object System.Collections.Generic.List[string]
    foreach ($rel in $srcRel) {
        $to = Join-Path $repoPath $rel
        if (-not (Test-Path -LiteralPath $to -PathType Leaf)) {
            $bad.Add($rel + "  (файла нет)")
        } elseif ((Get-ContentKey (Join-Path $src $rel)) -ne (Get-ContentKey $to)) {
            $bad.Add($rel + "  (отличается от архива)")
        }
    }
    foreach ($rel in $staleFiles) {
        if (Test-Path -LiteralPath (Join-Path $repoPath $rel)) { $bad.Add($rel + "  (устаревший файл не удалился)") }
    }
    if ($bad.Count -gt 0) {
        $badText = (@($bad | Select-Object -First 20) -join "`n  ")
        throw ("После обновления файлов, не совпавших с архивом: " + $bad.Count + ".`n  " + $badText)
    }

    Say ""
    Say ("Готово: обновлено файлов " + ($newFiles.Count + $changedFiles.Count) + ", удалено устаревших " + $staleFiles.Count + ". Результат сверен с архивом.") "Green"
    if ($backup) {
        Say ("Полная копия до изменений: " + $backup + " (папка .backups в git не попадает; когда убедитесь, что всё в порядке, копии можно удалить).") "Gray"
    }
    if ($gitOk) {
        $lines = @(Get-StatusLines $repoPath)
        Say ("Изменено с точки зрения git: " + $lines.Count) "Cyan"
        Show-Items "" $lines "Gray" 40
        $deletedOutside = @($lines | Where-Object { ($_ -match '^(D.|.D) ') -and ($_.Substring(3).Trim('"') -notlike 'app/src/*') })
        if ($deletedOutside.Count -gt 0) {
            $deletedText = (@($deletedOutside | Select-Object -First 15) -join "`n  ")
            throw ("git видит удалённые файлы вне app/src (" + $deletedOutside.Count + "). Так быть не должно:`n  " + $deletedText)
        }
    }
    Say ""
    Say 'Дальше по порядку: git add -A, затем git commit -m "List X.Y.Z: что изменилось", затем git push.' "Cyan"
    Say "Если выше есть слово ОСТАНОВЛЕНО, ничего не коммитьте и пришлите мне весь текст." "Yellow"
}

try {
    Invoke-Update
} catch {
    $message = $_.Exception.Message
    Write-Host ""
    if ($script:cancelled) {
        Write-Host $message -ForegroundColor Yellow
    } else {
        $script:failed = $true
        Write-Host "==============================================================" -ForegroundColor Red
        Write-Host " ОСТАНОВЛЕНО. НЕ ДЕЛАЙТЕ git add, git commit и git push." -ForegroundColor Red
        Write-Host "==============================================================" -ForegroundColor Red
        Write-Host $message -ForegroundColor Red
        if ($script:changed) {
            Write-Host "Файлы в папке репозитория уже частично изменены." -ForegroundColor Yellow
            if ($script:backup) {
                Write-Host ("Полная копия папки до изменений: " + $script:backup) -ForegroundColor Yellow
            }
        } else {
            Write-Host "Файлы репозитория не тронуты." -ForegroundColor Yellow
        }
        Write-Host "Пришлите мне весь этот текст, я разберусь." -ForegroundColor Yellow
    }
} finally {
    if ($script:tmp -and (Test-Path -LiteralPath $script:tmp)) {
        Remove-Item -LiteralPath $script:tmp -Recurse -Force -ErrorAction SilentlyContinue
    }
}
if ($script:failed) { exit 1 }

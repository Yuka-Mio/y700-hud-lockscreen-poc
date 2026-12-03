$ErrorActionPreference = 'Continue'
$adb = 'C:\Android\Sdk\platform-tools\adb.exe'
$pkg = 'com.y700.hudlock.poc'

Write-Host "[Rollback] Stopping HUD Guard Service..."
& $adb shell am startservice -n "$pkg/.HudGuardService" -a STOP 2>$null
& $adb shell am force-stop $pkg 2>$null

Write-Host "[Rollback] Restoring DND/popups & revoking notification listener & battery whitelist..."
& $adb shell cmd notification set_dnd off 2>$null
& $adb shell cmd notification disallow_dnd $pkg 2>$null
& $adb shell cmd notification disallow_listener "$pkg/$pkg.HudNotificationListener" 2>$null
& $adb shell pm revoke $pkg android.permission.RECORD_AUDIO 2>$null
& $adb shell appops set $pkg WRITE_SETTINGS default 2>$null
& $adb shell dumpsys deviceidle whitelist -$pkg 2>$null

Write-Host "[Rollback] Uninstalling $pkg..."
& $adb uninstall $pkg

Write-Host "[Rollback] Done! Device restored to untouched native state."

@echo off
:loop
D:\Tools\platform-tools\adb.exe reverse tcp:18321 tcp:18321 >nul 2>&1
timeout /t 60 /nobreak >nul
goto loop

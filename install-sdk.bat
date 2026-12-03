@echo off
set SDK=E:\system\Desktop\xiangqi-assist\sdk
set SM=%SDK%\cmdline-tools\latest\bin\sdkmanager.bat
echo y> "%TEMP%\xq_yes.txt"
for /l %%i in (1,1,40) do echo y>> "%TEMP%\xq_yes.txt"
call "%SM%" --sdk_root=%SDK% --licenses < "%TEMP%\xq_yes.txt"
call "%SM%" --sdk_root=%SDK% "platform-tools" "platforms;android-35" "build-tools;35.0.0" < "%TEMP%\xq_yes.txt"
echo SDK_INSTALL_EXIT=%ERRORLEVEL%

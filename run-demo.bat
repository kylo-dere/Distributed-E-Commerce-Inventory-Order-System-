@echo off
rem Build, then run the non-interactive demo.
cd /d %~dp0
call build.bat
if %errorlevel% neq 0 exit /b %errorlevel%
java -cp out com.kylo.ecommerce.app.Main --demo

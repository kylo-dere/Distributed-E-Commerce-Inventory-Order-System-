@echo off
rem Build, then start the web UI at http://localhost:8080
cd /d %~dp0
call build.bat
if %errorlevel% neq 0 exit /b %errorlevel%
java -cp out com.kylo.ecommerce.web.WebApp %*

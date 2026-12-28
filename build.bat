@echo off
rem Compile all main sources into out\ (no external dependencies, JDK 17+).
cd /d %~dp0
if not exist out mkdir out
dir /s /b src\main\java\*.java > out\sources.txt
javac -d out @out\sources.txt
if %errorlevel% neq 0 exit /b %errorlevel%
if exist src\main\resources xcopy /E /I /Y src\main\resources out >nul
echo Build OK -^> out\

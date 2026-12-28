@echo off
rem Build main + test sources and run the integration tests.
cd /d %~dp0
call build.bat
if %errorlevel% neq 0 exit /b %errorlevel%
dir /s /b src\test\java\*.java > out\test-sources.txt
javac -cp out -d out @out\test-sources.txt
if %errorlevel% neq 0 exit /b %errorlevel%
java -cp out com.kylo.ecommerce.SystemTest

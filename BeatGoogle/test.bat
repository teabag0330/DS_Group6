@echo off
chcp 65001 >nul
setlocal EnableDelayedExpansion
cd /d "%~dp0"

echo ==========================================
echo   Beat Google - Self Test ^(Offline^)
echo ==========================================

where javac >nul 2>&1
if errorlevel 1 (
    echo [ERROR] javac not found. Please install JDK 21 and add it to PATH.
    pause
    exit /b 1
)

if exist "out-test" rmdir /s /q "out-test"
mkdir "out-test"

type nul > "out-test\sources.txt"
for /r "src" %%f in (*.java) do (
    set "p=%%~ff"
    echo "!p:\=/!">> "out-test\sources.txt"
)
for /r "test" %%f in (*.java) do (
    set "p=%%~ff"
    echo "!p:\=/!">> "out-test\sources.txt"
)

javac -encoding UTF-8 -d out-test @"out-test\sources.txt"
if errorlevel 1 (
    echo [ERROR] Test compilation failed.
    rmdir /s /q "out-test"
    pause
    exit /b 1
)

java -Dfile.encoding=UTF-8 -cp out-test SelfTest
set "TEST_EXIT=%ERRORLEVEL%"

rmdir /s /q "out-test"

echo.
if not "%TEST_EXIT%"=="0" (
    echo [FAIL] SelfTest failed ^(exit code: %TEST_EXIT%^).
) else (
    echo [PASS] All SelfTest checks passed!
)
pause
exit /b %TEST_EXIT%
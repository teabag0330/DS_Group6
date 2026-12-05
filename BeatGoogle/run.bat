@echo off
chcp 65001 >nul
setlocal EnableDelayedExpansion
cd /d "%~dp0"

echo ==========================================
echo   Beat Google - Build and Start Server
echo ==========================================

where javac >nul 2>&1
if errorlevel 1 (
    echo [ERROR] javac not found. Please install JDK 21 and add it to PATH.
    pause
    exit /b 1
)

if not exist "secrets.properties" (
    if "%GOOGLE_API_KEY%"=="" if "%TAVILY_API_KEY%"=="" (
        if exist "secrets.properties.example" (
            copy /y "secrets.properties.example" "secrets.properties" >nul
            echo [INFO] Created secrets.properties from secrets.properties.example
        ) else (
            (
                echo # Fill either Google ^(GOOGLE_API_KEY + GOOGLE_CX^) or Tavily ^(TAVILY_API_KEY^)
                echo GOOGLE_API_KEY=
                echo GOOGLE_CX=
                echo TAVILY_API_KEY=
                echo PORT=8080
            ) > "secrets.properties"
            echo [INFO] Created empty secrets.properties
        )
        echo Please edit BeatGoogle\secrets.properties with your API key, then run run.bat again.
        pause
        exit /b 1
    )
)

echo [1/2] Compiling Java sources...
if exist "out" rmdir /s /q "out"
mkdir "out"

type nul > "out\sources.txt"
for /r "src" %%f in (*.java) do (
    set "p=%%~ff"
    echo "!p:\=/!">> "out\sources.txt"
)

javac -encoding UTF-8 -d out @"out\sources.txt"
if errorlevel 1 (
    echo.
    echo [ERROR] Compilation failed.
    pause
    exit /b 1
)
del /q "out\sources.txt" >nul 2>&1

echo [2/2] Starting WebServer ^(Press Ctrl+C to stop^)...
echo Open in browser: http://localhost:8080/
echo.
java -Dfile.encoding=UTF-8 -cp out server.WebServer

echo.
echo Server stopped.
pause
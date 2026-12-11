@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

echo ==========================================
echo   Beat Google ^(Spring Boot App^)
echo ==========================================

where java >nul 2>&1
if errorlevel 1 (
    echo [ERROR] java not found. Please install JDK 21 and add it to PATH.
    pause
    exit /b 1
)

if not exist "src\main\resources\secrets.properties" (
    if "%TAVILY_API_KEY%"=="" (
        echo [WARN] src\main\resources\secrets.properties not found.
        echo        Please copy src\main\resources\secrets.properties.example to secrets.properties
        echo        and fill in tavily.apiKey ^(plus optional gemini.apiKey / openai.apiKey^).
        echo.
    )
)

set "PORT=8080"
netstat -ano | findstr /R /C:":8080 .*LISTENING" >nul 2>&1
if not errorlevel 1 (
    set "PORT=8081"
    echo [INFO] Port 8080 is already in use ^(e.g. BeatGoogle is running^).
    echo        Switching Spring Boot app to port 8081 automatically.
    echo.
)

echo Starting Spring Boot server on port %PORT% ^(Press Ctrl+C to stop^)...
echo URL: http://localhost:%PORT%/
echo ^(Browser will open automatically once the server is ready.^)
echo.

start "" /b powershell -NoProfile -WindowStyle Hidden -Command "for($i=0;$i -lt 60;$i++){try{$null=Invoke-WebRequest -UseBasicParsing -Uri 'http://localhost:%PORT%/' -TimeoutSec 1; Start-Process 'http://localhost:%PORT%/'; break}catch{Start-Sleep -Seconds 1}}"

call mvnw.cmd spring-boot:run "-Dspring-boot.run.arguments=--server.port=%PORT%"

echo.
echo Server stopped.
pause

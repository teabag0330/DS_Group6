#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

echo "=========================================="
echo "  Beat Google (Spring Boot App)"
echo "=========================================="

if ! command -v java >/dev/null 2>&1; then
    echo "[ERROR] java not found. Please install JDK 21 and add it to PATH."
    exit 1
fi

if [ ! -f "src/main/resources/secrets.properties" ] && [ -z "${TAVILY_API_KEY:-}" ]; then
    echo "[WARN] src/main/resources/secrets.properties not found."
    echo "       Please copy src/main/resources/secrets.properties.example to secrets.properties"
    echo "       and fill in tavily.apiKey (plus optional gemini.apiKey / openai.apiKey)."
    echo ""
fi

PORT=8080
if command -v lsof >/dev/null 2>&1 && lsof -iTCP:8080 -sTCP:LISTEN -t >/dev/null 2>&1; then
    PORT=8081
    echo "[INFO] Port 8080 is already in use. Switching Spring Boot app to port 8081 automatically."
    echo ""
fi

echo "Starting Spring Boot server on port $PORT (Press Ctrl+C to stop)..."
echo "URL: http://localhost:$PORT/"
echo "(Browser will open automatically once the server is ready.)"
echo ""

(
    for _ in $(seq 1 60); do
        if curl -fsS "http://localhost:$PORT/" >/dev/null 2>&1; then
            if command -v open >/dev/null 2>&1; then
                open "http://localhost:$PORT/" >/dev/null 2>&1 || true
            elif command -v xdg-open >/dev/null 2>&1; then
                xdg-open "http://localhost:$PORT/" >/dev/null 2>&1 || true
            fi
            break
        fi
        sleep 1
    done
) &

chmod +x ./mvnw
exec ./mvnw spring-boot:run "-Dspring-boot.run.arguments=--server.port=$PORT"

#!/bin/bash
# ============================================================
# CuraMatrix HSM — Deploy to EC2
# Builds the JAR locally (requires Java 17), SCPs it to EC2,
# and restarts the systemd service.
#
# Usage: ./deploy/deploy.sh [path/to/curamatrix.pem]
# ============================================================

set -euo pipefail

EC2_HOST="ec2-user@13.239.23.143"
PEM_KEY="${1:-$HOME/.ssh/curamatrix.pem}"
REMOTE_APP_DIR="/opt/hsm"
REMOTE_JAR="$REMOTE_APP_DIR/hsm.jar"

if [[ ! -f "$PEM_KEY" ]]; then
  echo "ERROR: PEM key not found at $PEM_KEY"
  echo "Usage: $0 /path/to/curamatrix.pem"
  exit 1
fi

chmod 400 "$PEM_KEY"

echo "==> [1/4] Building JAR (skipping tests)..."
./gradlew bootJar -x test --no-daemon

JAR_PATH=$(find build/libs -name "*.jar" ! -name "*-plain.jar" | head -1)
if [[ -z "$JAR_PATH" ]]; then
  echo "ERROR: No JAR found in build/libs/"
  exit 1
fi
echo "    JAR: $JAR_PATH ($(du -sh "$JAR_PATH" | cut -f1))"

echo "==> [2/4] Uploading JAR to EC2..."
scp -i "$PEM_KEY" -o StrictHostKeyChecking=no "$JAR_PATH" "$EC2_HOST:$REMOTE_JAR"

echo "==> [3/4] Restarting service..."
ssh -i "$PEM_KEY" -o StrictHostKeyChecking=no "$EC2_HOST" \
  "sudo systemctl restart hsm && sleep 3 && sudo systemctl status hsm --no-pager -l"

echo "==> [4/4] Health check..."
sleep 5
HTTP_STATUS=$(curl -s -o /dev/null -w "%{http_code}" \
  "http://13.239.23.143:8080/actuator/health" || echo "000")

if [[ "$HTTP_STATUS" == "200" ]]; then
  echo "    Health check PASSED (HTTP $HTTP_STATUS)"
else
  echo "    Health check status: HTTP $HTTP_STATUS (app may still be starting)"
  echo "    Watch logs: ssh -i $PEM_KEY $EC2_HOST 'tail -f /opt/hsm/logs/app.log'"
fi

echo ""
echo "==> Deployment complete!"
echo "    App: http://13.239.23.143:8080"
echo "    Swagger: http://13.239.23.143:8080/swagger-ui.html"

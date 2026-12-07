#!/bin/bash
# ============================================================
# CuraMatrix HSM — One-time EC2 server setup
# Run this ONCE on a fresh Amazon Linux 2023 / Amazon Linux 2 instance.
# Usage: ./deploy/setup-server.sh [path/to/curamatrix.pem]
# ============================================================

set -euo pipefail

EC2_HOST="ec2-user@13.239.23.143"
PEM_KEY="${1:-$HOME/.ssh/curamatrix.pem}"

if [[ ! -f "$PEM_KEY" ]]; then
  echo "ERROR: PEM key not found at $PEM_KEY"
  echo "Usage: $0 /path/to/curamatrix.pem"
  exit 1
fi

chmod 400 "$PEM_KEY"

echo "==> Setting up EC2 server at $EC2_HOST"

ssh -i "$PEM_KEY" "$EC2_HOST" 'bash -s' << 'REMOTE'
set -euo pipefail

echo "--- Installing Java 17 ---"
# Amazon Linux 2023
if command -v dnf &>/dev/null; then
  sudo dnf install -y java-17-amazon-corretto-headless
# Amazon Linux 2
elif command -v yum &>/dev/null; then
  sudo amazon-linux-extras enable corretto17
  sudo yum install -y java-17-amazon-corretto-headless
else
  echo "ERROR: Unsupported OS — install Java 17 manually"
  exit 1
fi

java -version

echo "--- Creating app directory ---"
sudo mkdir -p /opt/hsm/logs
sudo chown -R ec2-user:ec2-user /opt/hsm

echo "--- Writing environment file ---"
# Edit /opt/hsm/prod.env after setup with your real secrets
sudo tee /opt/hsm/prod.env > /dev/null << 'ENV'
SPRING_DATASOURCE_URL=jdbc:postgresql://curamatrixdb1.cfi4e8ooyy6h.ap-southeast-2.rds.amazonaws.com:5432/curamatrix_db
SPRING_DATASOURCE_USERNAME=root
SPRING_DATASOURCE_PASSWORD=CHANGE_ME
JWT_SECRET=CHANGE_ME_minimum_512_bit_secret_key_here
PORT=8080
LOG_PATH=/opt/hsm/logs
ENV
sudo chmod 600 /opt/hsm/prod.env

echo "--- Creating systemd service ---"
sudo tee /etc/systemd/system/hsm.service > /dev/null << 'SERVICE'
[Unit]
Description=CuraMatrix HSM - Hospital Management System
After=network.target
Wants=network-online.target

[Service]
Type=simple
User=ec2-user
WorkingDirectory=/opt/hsm
EnvironmentFile=/opt/hsm/prod.env
ExecStart=/usr/bin/java \
  -XX:+UseContainerSupport \
  -XX:MaxRAMPercentage=70.0 \
  -XX:InitialRAMPercentage=40.0 \
  -XX:+ExitOnOutOfMemoryError \
  -jar /opt/hsm/hsm.jar
ExecStop=/bin/kill -TERM $MAINPID
SuccessExitStatus=143
Restart=on-failure
RestartSec=10
StandardOutput=append:/opt/hsm/logs/app.log
StandardError=append:/opt/hsm/logs/app.log

[Install]
WantedBy=multi-user.target
SERVICE

sudo systemctl daemon-reload
sudo systemctl enable hsm

echo ""
echo "==> Server setup complete!"
echo "IMPORTANT: Edit /opt/hsm/prod.env with real credentials before first deploy."
echo "           Run: ssh -i curamatrix.pem ec2-user@13.239.23.143 'nano /opt/hsm/prod.env'"
REMOTE

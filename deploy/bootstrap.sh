# Appended to a bash user-data header by seoul.py. No credentials in user data.
export AWS_DEFAULT_REGION=ap-northeast-2
for i in {1..20}; do
  if dnf install -y docker nginx jq openssl logrotate; then break; fi
  sleep 10
done
systemctl enable --now docker amazon-ssm-agent
install -d -m 700 /opt/chozy
cd /opt/chozy
printf 'export %s\n' "REGISTRY=$REGISTRY" "SECRET=$SECRET" "DATABASE=$DATABASE" \
  "ORIGIN=$ORIGIN" "AWS_DEFAULT_REGION=$AWS_DEFAULT_REGION" > settings
curl --retry 5 -fsS https://truststore.pki.rds.amazonaws.com/ap-northeast-2/ap-northeast-2-bundle.pem -o ca.pem
openssl x509 -in ca.pem -noout
chmod 644 ca.pem
if [[ ! -s tls.crt ]]; then
  openssl req -x509 -newkey rsa:3072 -nodes -days 90 -subj /CN=localhost \
    -addext 'subjectAltName=DNS:localhost,IP:127.0.0.1' -addext 'basicConstraints=critical,CA:FALSE' \
    -keyout tls.key -out tls.crt
fi
cat >/etc/nginx/nginx.conf <<'NGINX'
user nginx;
events { worker_connections 512; }
http {
  log_format timing '$time_iso8601 $status $request_time';
  access_log /var/log/nginx/access.log timing;
  limit_req_zone $binary_remote_addr zone=staging:1m rate=10r/s;
  server {
    listen 127.0.0.1:8443 ssl;
    ssl_certificate /opt/chozy/tls.crt;
    ssl_certificate_key /opt/chozy/tls.key;
    ssl_protocols TLSv1.2 TLSv1.3;
    location / {
      limit_req zone=staging burst=30 nodelay;
      limit_req_status 429;
      proxy_pass http://127.0.0.1:8080;
      proxy_set_header Host $host;
      proxy_set_header X-Forwarded-Proto https;
    }
  }
}
NGINX
nginx -t
cat >/etc/logrotate.d/nginx <<'EOF'
/var/log/nginx/*.log {
    daily
    rotate 14
    maxage 14
    compress
    missingok
    sharedscripts
    postrotate
        /usr/bin/systemctl kill -s USR1 --kill-who=main nginx.service
    endscript
}
EOF
systemctl enable --now logrotate.timer
systemctl enable --now nginx
systemctl reload nginx
cat >memory <<'EOF'
#!/bin/bash
set -eu
value=$(awk '/^MemAvailable:/ {print $2}' /proc/meminfo)
aws cloudwatch put-metric-data --region ap-northeast-2 --namespace Chozy/Staging \
  --metric-name AvailableMemory --unit Kilobytes --value "$value"
EOF
chmod 700 memory
cat > /etc/systemd/system/chozy-memory.service <<'EOF'
[Service]
Type=oneshot
ExecStart=/opt/chozy/memory
EOF
cat >/etc/systemd/system/chozy-memory.timer <<'EOF'
[Timer]
OnBootSec=90s
OnUnitActiveSec=300s
[Install]
WantedBy=timers.target
EOF
systemctl daemon-reload
systemctl enable --now chozy-memory.timer
cat >release <<'RELEASE'
#!/bin/bash
set -euo pipefail
cd /opt/chozy
source ./settings
exec 9>/run/chozy-release.lock
flock -w 180 9
[[ "$1" == server || "$1" == collector ]]
[[ "$2" =~ ^sha256:[a-f0-9]{64}$ ]]
image="$REGISTRY/chozy-staging-$1@$2"
export DOCKER_CONFIG
DOCKER_CONFIG=$(mktemp -d /run/chozy.XXXXXXXX)
trap 'rm -f "$DOCKER_CONFIG/config.json" "$DOCKER_CONFIG/app.env"; rmdir "$DOCKER_CONFIG" || true' EXIT
aws ecr get-login-password | docker login --username AWS --password-stdin "$REGISTRY"
docker pull "$image"
[[ $(docker inspect -f '{{.Architecture}}' "$image") == arm64 ]]
if [[ "$1" == collector ]]; then
  docker run --rm --network none --read-only --cap-drop ALL --security-opt no-new-privileges \
    --user 10001:10001 --memory 768m --cpus 0.5 "$image" \
    plan --config product_data_collector/operations/example.yaml | \
    jq -e '.automatic_enabled == false and .execute == false and .slots == []'
  docker tag "$image" chozy-collector:staged
  exit 0
fi
umask 077
aws secretsmanager get-secret-value --secret-id "$SECRET" --query SecretString --output text |
  jq -er 'if (.password | test("^[a-zA-Z0-9_-]{32,128}$")) and
             (.jwt | test("^[A-Za-z0-9+/]{43,}={0,2}$"))
          then "CHOZY_DB_PASSWORD=\(.password)\nJWT_SECRET_BASE64=\(.jwt)"
          else error("invalid runtime secret") end' >"$DOCKER_CONFIG/app.env"
ready() {
  local base=https://127.0.0.1:8443 status
  status=$(curl --max-time 3 --cacert tls.crt -s -o /dev/null -w '%{http_code}' "$base/my/dashboard") || return 1
  [[ "$status" == 401 ]] || return 1
  # A 401 can come from the authentication filter without reaching PostgreSQL.
  curl --max-time 3 --cacert tls.crt -fs "$base/auth/check-login-id?loginId=chozyprobe" |
    jq -es 'length == 1 and .[0].status == 200 and .[0].data.loginId == "chozyprobe" and
            (.[0].data.available | type == "boolean")' >/dev/null
}
start() {
  docker run -d --name chozy-server --restart unless-stopped --read-only --tmpfs /tmp \
    --memory 1500m --cpus 1.25 --cap-drop ALL --security-opt no-new-privileges \
    -p 127.0.0.1:8080:8080 -v /opt/chozy/ca.pem:/rds-ca.pem:ro \
    --log-driver awslogs --log-opt awslogs-region=ap-northeast-2 \
    --log-opt awslogs-group=/chozy/staging --log-opt awslogs-stream=server \
    --log-opt mode=non-blocking --env-file "$DOCKER_CONFIG/app.env" \
    -e SPRING_PROFILES_ACTIVE=prod -e CHOZY_DB_USERNAME=chozy_runtime \
    -e "CHOZY_DB_URL=jdbc:postgresql://$DATABASE:5432/chozy?sslmode=verify-full&sslrootcert=/rds-ca.pem" \
    -e CORS_ALLOWED_ORIGINS="$ORIGIN" -e APP_AUTH_UNVERIFIED_SIGNUP_ENABLED=false \
    -e APP_SECURITY_LIMIT_TOTAL=360 -e APP_SECURITY_LIMIT_WRITES=60 \
    -e OPENAPI_ENABLED=false -e OPENAPI_PUBLIC=false "$1" || return 1
  local deadline=$((SECONDS + 120))
  while (( SECONDS < deadline )); do
    sleep 2
    if ready; then return 0; fi
  done
  return 1
}
old=$(docker inspect --format '{{.Image}}' chozy-server 2>/dev/null || true)
if [[ -n $old ]]; then docker stop chozy-server && docker rm chozy-server; fi
if ! start "$image"; then
  docker rm -f chozy-server || true
  if [[ -n $old ]]; then start "$old"; fi
  exit 1
fi
RELEASE
chmod 700 release

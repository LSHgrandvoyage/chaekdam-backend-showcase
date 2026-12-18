#!/usr/bin/env bash
set -euo pipefail
sample_root="$(cd "$(dirname "$0")/.." && pwd)"
sample_container="chaekdam-showcase-check-$$"
cleanup() { docker rm -f "$sample_container" >/dev/null 2>&1 || true; }
trap cleanup EXIT
docker run -d --name "$sample_container" --network none \
  --tmpfs /var/lib/postgresql/data \
  -e POSTGRES_HOST_AUTH_METHOD=trust \
  -v "$sample_root:/samples:ro" \
  pgvector/pgvector:0.8.7-pg16 >/dev/null
for attempt in $(seq 1 30); do
  if docker exec "$sample_container" pg_isready -U postgres >/dev/null 2>&1; then break; fi
  sleep 1
done
docker exec "$sample_container" psql -X -U postgres -v ON_ERROR_STOP=1 \
  -f /samples/tests/migration-check.sql
echo 'PASS: migration, atomic synchronization, repeatable backfill, invalid dimensions'
docker exec "$sample_container" psql -X -U postgres -v ON_ERROR_STOP=1 \
  -f /samples/tests/memory-worker-check.sql
echo 'PASS: source hash, timezone equivalence, duplicate registration, changed source'

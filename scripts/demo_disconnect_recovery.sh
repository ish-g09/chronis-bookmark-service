#!/usr/bin/env bash
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

echo "=== 1. Register Owner A (Maya) & Owner B (Bob) ==="
OWNER_A_RESP=$(curl -sS -X POST "$BASE_URL/api/v1/users" \
  -H "Content-Type: application/json" \
  -d "{\"email\":\"maya.$(uuidgen | tr '[:upper:]' '[:lower:]')@chronis.dev\",\"displayName\":\"Maya\"}")
TOKEN_A=$(python3 -c 'import sys,json; print(json.load(sys.stdin)["apiToken"])' <<< "$OWNER_A_RESP")

OWNER_B_RESP=$(curl -sS -X POST "$BASE_URL/api/v1/users" \
  -H "Content-Type: application/json" \
  -d "{\"email\":\"bob.$(uuidgen | tr '[:upper:]' '[:lower:]')@chronis.dev\",\"displayName\":\"Bob\"}")
TOKEN_B=$(python3 -c 'import sys,json; print(json.load(sys.stdin)["apiToken"])' <<< "$OWNER_B_RESP")

echo "=== 2. Pair Pendant Device for Maya ==="
DEVICE_RESP=$(curl -sS -X POST "$BASE_URL/api/v1/devices" \
  -H "Authorization: Bearer $TOKEN_A" \
  -H "Content-Type: application/json" \
  -d "{\"hardwareSerial\":\"CHR-$(uuidgen | cut -c1-8)\",\"firmwareVersion\":\"1.4.0\"}")
DEVICE_ID=$(python3 -c 'import sys,json; print(json.load(sys.stdin)["deviceId"])' <<< "$DEVICE_RESP")
DEVICE_TOKEN=$(python3 -c 'import sys,json; print(json.load(sys.stdin)["deviceToken"])' <<< "$DEVICE_RESP")

echo "=== 3. Prepare 2048-byte Bookmark Payload & Split into Two 1024-byte Chunks ==="
dd if=/dev/urandom of="$TMP_DIR/full.bin" bs=1024 count=2 status=none
dd if="$TMP_DIR/full.bin" of="$TMP_DIR/part1.bin" bs=1024 count=1 status=none
dd if="$TMP_DIR/full.bin" of="$TMP_DIR/part2.bin" bs=1024 skip=1 count=1 status=none
SHA256=$(shasum -a 256 "$TMP_DIR/full.bin" | awk '{print $1}')
EVENT_ID=$(uuidgen | tr '[:upper:]' '[:lower:]')

INIT_BODY=$(cat <<EOF
{
  "clientEventId": "$EVENT_ID",
  "title": "Product Roadmap Decision",
  "transcriptSummary": "Prioritize offline-first pendant buffering and resumable chunk sync.",
  "contentType": "audio/ogg",
  "expectedBytes": 2048,
  "expectedSha256": "$SHA256",
  "durationMs": 9500,
  "capturedAt": "2026-12-24T10:00:00Z",
  "batteryPercent": 88
}
EOF
)

echo "=== 4. Initiate Upload & Upload First 50% (Simulating Mid-Upload Disconnect) ==="
INIT_RESP=$(curl -sS -X POST "$BASE_URL/api/v1/uploads/init" \
  -H "X-Device-Id: $DEVICE_ID" \
  -H "X-Device-Token: $DEVICE_TOKEN" \
  -H "Content-Type: application/json" \
  -d "$INIT_BODY")
UPLOAD_ID=$(python3 -c 'import sys,json; print(json.load(sys.stdin)["uploadId"])' <<< "$INIT_RESP")

curl -sS -X PUT "$BASE_URL/api/v1/uploads/$UPLOAD_ID/chunks" \
  -H "X-Device-Id: $DEVICE_ID" \
  -H "X-Device-Token: $DEVICE_TOKEN" \
  -H "X-Upload-Offset: 0" \
  -H "Content-Type: application/octet-stream" \
  --data-binary @"$TMP_DIR/part1.bin" > /dev/null
echo "Connection dropped at 1024 / 2048 bytes!"

echo "=== 5. Reconnect & Retry Init with Same clientEventId ==="
RESUME_RESP=$(curl -sS -X POST "$BASE_URL/api/v1/uploads/init" \
  -H "X-Device-Id: $DEVICE_ID" \
  -H "X-Device-Token: $DEVICE_TOKEN" \
  -H "Content-Type: application/json" \
  -d "$INIT_BODY")
echo "Resume response: $RESUME_RESP"

echo "=== 6. Upload Remaining Bytes from Offset 1024 & Finalize Twice (Idempotent Retry) ==="
curl -sS -X PUT "$BASE_URL/api/v1/uploads/$UPLOAD_ID/chunks" \
  -H "X-Device-Id: $DEVICE_ID" \
  -H "X-Device-Token: $DEVICE_TOKEN" \
  -H "X-Upload-Offset: 1024" \
  -H "Content-Type: application/octet-stream" \
  --data-binary @"$TMP_DIR/part2.bin" > /dev/null

FINAL_1=$(curl -sS -X POST "$BASE_URL/api/v1/uploads/$UPLOAD_ID/finalize" \
  -H "X-Device-Id: $DEVICE_ID" \
  -H "X-Device-Token: $DEVICE_TOKEN")
BOOKMARK_ID=$(python3 -c 'import sys,json; print(json.load(sys.stdin)["id"])' <<< "$FINAL_1")

FINAL_2=$(curl -sS -X POST "$BASE_URL/api/v1/uploads/$UPLOAD_ID/finalize" \
  -H "X-Device-Id: $DEVICE_ID" \
  -H "X-Device-Token: $DEVICE_TOKEN")
echo "Retry finalize response (deduplicated=true): $FINAL_2"

echo "=== 7. Verify Maya Sees Exactly 1 Bookmark & Bob Gets 403 Forbidden ==="
MAYA_LIST=$(curl -sS "$BASE_URL/api/v1/bookmarks" -H "Authorization: Bearer $TOKEN_A")
COUNT=$(python3 -c 'import sys,json; print(len(json.load(sys.stdin)))' <<< "$MAYA_LIST")
echo "Maya bookmark count: $COUNT"

BOB_STATUS=$(curl -sS -o /dev/null -w "%{http_code}" "$BASE_URL/api/v1/bookmarks/$BOOKMARK_ID" \
  -H "Authorization: Bearer $TOKEN_B")
echo "Bob cross-account read HTTP status: $BOB_STATUS (expected 403)"

#!/bin/bash
set -euo pipefail
DEST=/var/backups/melody
DAY=$(date +%F)
mkdir -p "$DEST/$DAY"
sqlite3 /opt/melody-cloud/data/melody.db ".backup '$DEST/$DAY/melody.db'"
rsync -a --delete /opt/melody-cloud/data/files/ "$DEST/$DAY/files/"
find "$DEST" -maxdepth 1 -type d -mtime +7 -exec rm -rf {} +

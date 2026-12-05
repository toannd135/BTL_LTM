#!/usr/bin/env bash
set -euo pipefail
PREFIX="${1:-ftp}"
KEEP="${2:-7}"
RG="rg-${PREFIX}"
DISK="disk-${PREFIX}-storage"
STAMP="$(date -u +%Y%m%d-%H%M%S)"

az snapshot create -g "$RG" -n "snap-${PREFIX}-seaweedfs-${STAMP}" \
  --source "$(az disk show -g "$RG" -n "$DISK" --query id -o tsv)" \
  --incremental true --tags purpose=seaweedfs-backup -o none
echo "Da tao snapshot snap-${PREFIX}-seaweedfs-${STAMP}"

az snapshot list -g "$RG" --query "[?tags.purpose=='seaweedfs-backup'] | sort_by(@, &timeCreated) | [].name" -o tsv \
  | head -n -"$KEEP" | while read -r old; do
      [ -n "$old" ] && az snapshot delete -g "$RG" -n "$old" && echo "Xoa snapshot cu $old"
    done

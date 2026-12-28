#!/usr/bin/env bash
# Build, then run the non-interactive demo (starts 3 warehouse nodes,
# places a cross-warehouse order via 2PC, prints the receipt).
set -euo pipefail
cd "$(dirname "$0")"
bash build.sh
java -cp out com.kylo.ecommerce.app.Main --demo

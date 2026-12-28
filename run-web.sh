#!/usr/bin/env bash
# Build, then start the web UI at http://localhost:8080
set -euo pipefail
cd "$(dirname "$0")"
bash build.sh
java -cp out com.kylo.ecommerce.web.WebApp "$@"

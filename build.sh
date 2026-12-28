#!/usr/bin/env bash
# Compile all main sources into out/ (no external dependencies, JDK 17+).
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p out
find src/main/java -name '*.java' > out/sources.txt
javac -d out @out/sources.txt
if [ -d src/main/resources ]; then cp -r src/main/resources/. out/; fi
echo "Build OK -> out/"

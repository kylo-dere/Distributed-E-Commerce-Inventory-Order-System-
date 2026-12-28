#!/usr/bin/env bash
# Build main + test sources and run the integration tests.
set -euo pipefail
cd "$(dirname "$0")"
./build.sh
find src/test/java -name '*.java' > out/test-sources.txt
javac -cp out -d out @out/test-sources.txt
java -cp out com.kylo.ecommerce.SystemTest

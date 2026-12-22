#!/bin/sh
# Builds and runs the PC unit tests of the pure firmware logic (no ESP32 toolchain needed).
set -e
cd "$(dirname "$0")"
g++ -std=c++17 -Wall -Wextra -O1 -o /tmp/fv_host_tests test_logic.cpp
/tmp/fv_host_tests

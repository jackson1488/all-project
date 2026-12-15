#!/bin/bash
set -eu
cd "$(dirname "$0")"
exec bash ../linux/setup.sh 127.0.0.1

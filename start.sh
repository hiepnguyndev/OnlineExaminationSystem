#!/usr/bin/env bash
set -e
cd "$(dirname "$0")"
docker compose up -d --build
echo "Server dang chay: admin 2203, giam thi 1702, thi sinh 2009."

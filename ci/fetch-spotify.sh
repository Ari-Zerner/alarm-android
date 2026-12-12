#!/bin/bash
# Spotify App Remote SDK (not on Maven), pinned by checksum.
set -euo pipefail
mkdir -p app/libs
curl -fsSL -o app/libs/spotify-app-remote.aar https://github.com/spotify/android-sdk/releases/download/v0.8.0-appremote_v2.1.0-auth/spotify-app-remote-release-0.8.0.aar
echo "b5a6dd880eaf01f63a871cba9ef7af77c341f8a94ffc8fdf2e9021f9a9d4c198  app/libs/spotify-app-remote.aar" | sha256sum -c

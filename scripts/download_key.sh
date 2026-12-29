#!/bin/bash

set -euo pipefail

dest="${1:-}"
url="${IDE_SIGNING_URL:-}"
user="${IDE_SIGNING_AUTH_USER:-}"
pass="${IDE_SIGNING_AUTH_PASS:-}"

if [ -z "$dest" ]; then
    echo "Please specify destination file" >&2
    exit 1
fi

if [ -z "$url" ]; then
    echo "Please specify signing key URL via IDE_SIGNING_URL" >&2
    exit 1
fi

if [ -z "$user" ]; then
    echo "Please specify auth user via IDE_SIGNING_AUTH_USER" >&2
    exit 1
fi

if [ -z "$pass" ]; then
    echo "Please specify auth password via IDE_SIGNING_AUTH_PASS" >&2
    exit 1
fi

if [[ "$user" == *$'\n'* || "$user" == *$'\r'* || "$pass" == *$'\n'* || "$pass" == *$'\r'* ]]; then
    echo "Auth credentials must not contain newline characters" >&2
    exit 1
fi

if [ -f "$dest" ] && [ -s "$dest" ]; then
    echo "Skipping signing key download as $dest already exists"
    exit 0
fi

dest_dir="$(dirname -- "$dest")"
mkdir -p -- "$dest_dir"

tmp_dest=""
cleanup() {
    if [ -n "$tmp_dest" ] && [ -e "$tmp_dest" ]; then
        rm -f -- "$tmp_dest"
    fi
}
trap cleanup EXIT

tmp_dest="$(mktemp "${dest_dir}/.signing-key.XXXXXX")"
chmod 0600 "$tmp_dest"

escape_curl_config_value() {
    local val="$1"
    val="${val//\\/\\\\}"
    val="${val//\"/\\\"}"
    printf '%s' "$val"
}

escaped_user="$(escape_curl_config_value "$user")"
escaped_pass="$(escape_curl_config_value "$pass")"

# Pass credentials via stdin config to avoid exposing them in process arguments
printf 'user = "%s:%s"\n' "$escaped_user" "$escaped_pass" \
    | curl --config - \
        --fail \
        --silent \
        --show-error \
        --location \
        --http1.1 \
        --output "$tmp_dest" \
        -- "$url"

if [ ! -s "$tmp_dest" ]; then
    echo "Downloaded signing key is empty" >&2
    exit 1
fi

mv -f -- "$tmp_dest" "$dest"

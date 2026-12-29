#!/bin/bash

set -euo pipefail

if [ "$#" -ne 2 ]; then
    echo "Usage: IDE_SIGNING_AUTH_USER=<user> IDE_SIGNING_AUTH_PASS=<pass> $0 <dest> <https-url>" >&2
    echo "Credentials must be passed via IDE_SIGNING_AUTH_USER and IDE_SIGNING_AUTH_PASS environment variables, not positional arguments." >&2
    exit 1
fi

dest=$1
url=$2
user=${IDE_SIGNING_AUTH_USER:-}
pass=${IDE_SIGNING_AUTH_PASS:-}
expected_sha256=${IDE_SIGNING_KEY_SHA256:-}

if [ -z "$dest" ]; then
    echo "Please specify destination file" >&2
    exit 1
fi

if [ -z "$url" ]; then
    echo "Please specify signing key URL" >&2
    exit 1
fi

if [[ ! "$url" =~ ^https://[^[:space:]]+$ ]]; then
    echo "Signing key URL must be a valid HTTPS URL without whitespace" >&2
    exit 1
fi

if [ -z "$user" ]; then
    echo "Please set IDE_SIGNING_AUTH_USER" >&2
    exit 1
fi

if [ -z "$pass" ]; then
    echo "Please set IDE_SIGNING_AUTH_PASS" >&2
    exit 1
fi

if [[ "$user" == *$'\n'* || "$user" == *$'\r'* || "$pass" == *$'\n'* || "$pass" == *$'\r'* ]]; then
    echo "Credentials must not contain newline or carriage return characters" >&2
    exit 1
fi

if [ -f "$dest" ]; then
    echo "Skipping signing key download as $dest already exists"
    exit 0
fi

escape_curl_config() {
    local val="$1"
    val="${val//\\/\\\\}"
    val="${val//\"/\\\"}"
    printf '%s' "$val"
}

dest_dir=$(dirname -- "$dest")
mkdir -p -- "$dest_dir"

umask 077
tmp_dest=$(mktemp "${dest_dir}/.signing-key.XXXXXX")
trap 'rm -f -- "$tmp_dest"' EXIT

escaped_user=$(escape_curl_config "$user")
escaped_pass=$(escape_curl_config "$pass")

# Pass credentials via stdin (--config -) so they never appear in process argv
printf 'user = "%s:%s"\n' "$escaped_user" "$escaped_pass" | \
    curl -fLsS \
        --http1.1 \
        --proto '=https' \
        --proto-redir '=https' \
        --config - \
        --output "$tmp_dest" \
        -- "$url"

if [ -n "$expected_sha256" ]; then
    normalized_expected=$(printf '%s' "$expected_sha256" | tr '[:upper:]' '[:lower:]')
    if [[ ! "$normalized_expected" =~ ^[0-9a-f]{64}$ ]]; then
        echo "Invalid IDE_SIGNING_KEY_SHA256 value: expected a 64-character hexadecimal SHA-256 digest" >&2
        exit 1
    fi
    if command -v sha256sum >/dev/null 2>&1; then
        actual_sha256=$(sha256sum -- "$tmp_dest" | awk '{print tolower($1)}')
    elif command -v shasum >/dev/null 2>&1; then
        actual_sha256=$(shasum -a 256 -- "$tmp_dest" | awk '{print tolower($1)}')
    else
        echo "Neither sha256sum nor shasum is available to verify IDE_SIGNING_KEY_SHA256" >&2
        exit 1
    fi
    if [ "$actual_sha256" != "$normalized_expected" ]; then
        echo "SHA-256 checksum mismatch for signing key" >&2
        exit 1
    fi
fi

mv -f -- "$tmp_dest" "$dest"
trap - EXIT

#!/bin/bash

set -euo pipefail

if [ "$#" -lt 1 ] || [ "$#" -gt 2 ]; then
    echo "Usage: IDE_SIGNING_AUTH_USER=<user> IDE_SIGNING_AUTH_PASS=<pass> $0 <dest> [<https-url>]" >&2
    echo "Credentials must be passed via IDE_SIGNING_AUTH_USER and IDE_SIGNING_AUTH_PASS environment variables, not positional arguments." >&2
    exit 1
fi

dest="$1"
if [ "$#" -eq 2 ]; then
    url="$2"
else
    url="${IDE_SIGNING_URL:-}"
fi
user="${IDE_SIGNING_AUTH_USER:-}"
pass="${IDE_SIGNING_AUTH_PASS:-}"
expected_sha256="${IDE_SIGNING_KEY_SHA256:-}"

if [ -z "$dest" ]; then
    echo "Please specify destination file" >&2
    exit 1
fi

if [ -z "$url" ]; then
    echo "Please specify signing key URL via argument or IDE_SIGNING_URL" >&2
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

umask 077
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

# Pass credentials via stdin (--config -) so they never appear in process argv
printf 'user = "%s:%s"\n' "$escaped_user" "$escaped_pass" \
    | curl --config - \
        --fail \
        --silent \
        --show-error \
        --location \
        --http1.1 \
        --proto '=https' \
        --proto-redir '=https' \
        --output "$tmp_dest" \
        -- "$url"

if [ ! -s "$tmp_dest" ]; then
    echo "Downloaded signing key is empty" >&2
    exit 1
fi

if [ -n "$expected_sha256" ]; then
    normalized_expected="$(printf '%s' "$expected_sha256" | tr '[:upper:]' '[:lower:]')"
    if [[ ! "$normalized_expected" =~ ^[0-9a-f]{64}$ ]]; then
        echo "Invalid IDE_SIGNING_KEY_SHA256 value: expected a 64-character hexadecimal SHA-256 digest" >&2
        exit 1
    fi
    if command -v sha256sum >/dev/null 2>&1; then
        actual_sha256="$(sha256sum -- "$tmp_dest" | awk '{print tolower($1)}')"
    elif command -v shasum >/dev/null 2>&1; then
        actual_sha256="$(shasum -a 256 -- "$tmp_dest" | awk '{print tolower($1)}')"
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

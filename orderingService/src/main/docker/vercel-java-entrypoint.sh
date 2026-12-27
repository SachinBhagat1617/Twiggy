#!/bin/sh
set -eu

# Pass extra runtime CA certificates to the Temurin system trust importer.
if [ -s "${SSL_CERT_FILE:-}" ] || [ -s "${NODE_EXTRA_CA_CERTS:-}" ]; then
    mkdir -p /tmp/twiggy-java-ca
    system_anchors=$(mktemp)
    trust extract --overwrite --format=pem-bundle --filter=ca-anchors --purpose=server-auth "$system_anchors"
    runtime_anchors=/tmp/twiggy-java-ca/runtime.crt
    {
        if [ -s "${SSL_CERT_FILE:-}" ]; then cat "$SSL_CERT_FILE"; fi
        if [ -s "${NODE_EXTRA_CA_CERTS:-}" ]; then cat "$NODE_EXTRA_CA_CERTS"; fi
    } | awk '
        { sub(/\r$/, "") }
        /^-----BEGIN CERTIFICATE-----$/ { block = $0 ORS; body = ""; next }
        block && /^-----END CERTIFICATE-----$/ {
            if (!seen[body]++ && FILENAME != ARGV[1]) printf "%s%s\n", block, $0
            block = ""
            next
        }
        block { block = block $0 ORS; body = body $0 }
    ' "$system_anchors" - > "$runtime_anchors"
    rm -f "$system_anchors"
    if [ ! -s "$runtime_anchors" ]; then rm -f "$runtime_anchors"; fi
fi

exec /__cacert_entrypoint.sh "$@"

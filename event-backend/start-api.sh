#!/bin/sh
set -eu

# An external defense database supplies its dedicated CA as a Render secret file.
if [ -n "${MYSQL_CA_FILE:-}" ]; then
    umask 077
    trust_dir="$(mktemp -d)"
    trust_store="$trust_dir/mysql-ca.p12"
    keytool -importcert -noprompt -alias defense-mysql-ca \
        -file "$MYSQL_CA_FILE" -keystore "$trust_store" \
        -storetype PKCS12 -storepass changeit

    case "${SPRING_DATASOURCE_URL:?Set SPRING_DATASOURCE_URL}" in
        *\?*|*\#*)
            echo "For MYSQL_CA_FILE, set SPRING_DATASOURCE_URL to a JDBC URL without query parameters." >&2
            exit 1 ;;
    esac

    export SPRING_DATASOURCE_URL="${SPRING_DATASOURCE_URL}?sslMode=VERIFY_CA&trustCertificateKeyStoreUrl=file:${trust_store}&trustCertificateKeyStoreType=PKCS12&trustCertificateKeyStorePassword=changeit&fallbackToSystemTrustStore=false"
fi

# Run Java as the unprivileged app user. Root was needed only to read the secret file above.
if [ "$(id -u)" = "0" ] && id app >/dev/null 2>&1; then
    if [ -n "${trust_dir:-}" ]; then
        chown -R app:app "$trust_dir"
    fi
    if command -v setpriv >/dev/null 2>&1; then
        exec setpriv --reuid=app --regid=app --init-groups java -jar /app/app.jar "$@"
    fi
    echo "setpriv is not available; starting Java as root." >&2
fi

exec java -jar /app/app.jar "$@"

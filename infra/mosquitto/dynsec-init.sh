#!/bin/sh
# Builds the first dynamic-security.json from the existing passwd file: every broker account keeps its password, so no machine has to be
# set up again. POSIX sh + awk: runs inside the eclipse-mosquitto image (called by enable-dynsec.sh).
# Usage: dynsec-init.sh <passwd> <dynamic-security.json> [backend user]
set -eu
passwd="$1"; out="$2"; backend="${3:-backend}"
[ ! -e "$out" ] || { echo "$out already exists: kept as it is" >&2; exit 0; }
umask 077
awk -v backend="$backend" '
function acl(type, topic) { return "{\"acltype\":\"" type "\",\"topic\":\"" topic "\",\"priority\":0,\"allow\":true}" }
BEGIN { FS = ":" }
/^[ \t\r]*$/ { next }
{
    sub(/\r$/, "", $2)
    # $7$<iterations>$<salt>$<hash>: PBKDF2-SHA512, the format the plugin stores too.
    if ($1 !~ /^[A-Za-z0-9_-]+$/ || split($2, p, "$") != 5 || p[2] != "7" || p[3] !~ /^[0-9]+$/) {
        print "Account on line " NR " of the password file cannot be converted (not a $7$ hash): set its password again with mosquitto_passwd first" > "/dev/stderr"
        failed = 1; exit 1
    }
    role = $1 == backend ? "backend" : "machine-" $1
    if ($1 == backend) found = 1
    else {
        t = "vending/" $1 "/"
        roles = roles ",{\"rolename\":\"" role "\",\"acls\":[" acl("subscribeLiteral", t "commands") "," acl("publishClientSend", t "events") "," \
            acl("publishClientSend", t "status") "," acl("publishClientSend", t "heartbeat") "," acl("publishClientSend", t "telemetry") "]}"
    }
    clients = clients (clients == "" ? "" : ",") "{\"username\":\"" $1 "\",\"roles\":[{\"rolename\":\"" role "\"}],\"password\":\"" p[5] \
        "\",\"salt\":\"" p[4] "\",\"iterations\":" p[3] "}"
    count++
}
END {
    if (failed) exit 1
    if (!found) { print "The password file has no account " backend ": the backend could not manage the broker" > "/dev/stderr"; exit 1 }
    print "{\"defaultACLAccess\":{\"publishClientSend\":false,\"publishClientReceive\":true,\"subscribe\":false,\"unsubscribe\":true}," \
        "\"clients\":[" clients "],\"groups\":[],\"roles\":[{\"rolename\":\"backend\",\"acls\":[" acl("publishClientSend", "vending/#") "," \
        acl("subscribePattern", "vending/#") "," acl("publishClientSend", "$CONTROL/dynamic-security/v1") "," \
        acl("subscribePattern", "$CONTROL/dynamic-security/v1/response") "," acl("publishClientReceive", "$CONTROL/dynamic-security/v1/response") "," acl("subscribePattern", "$SYS/#") "]}" roles "]}"
    print count " accounts converted" > "/dev/stderr"
}' "$passwd" > "$out.tmp"
mv "$out.tmp" "$out"

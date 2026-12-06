#!/bin/sh
cd "$(dirname "$0")" || exit 1
JAR=target/banco-virtual.jar
[ -f "$JAR" ] || ./mvnw -q clean package || exit 1
exec java -Djava.net.preferIPv4Stack=true \
    -Dbanco.nomes="${NOMES:-localhost}" \
    -Dbanco.replica="${REPLICA:-1}" \
    -Dbanco.quorum="${QUORUM:-2}" \
    ${IP:+-Djava.rmi.server.hostname=$IP -Djgroups.bind_addr=$IP} \
    -jar "$JAR" "$@"

# Debezium on Kafka Connect, plus the library that reports its metrics to Prometheus. Debezium's image has the
# setting for it (ENABLE_JMX_EXPORTER) but not the library
FROM quay.io/debezium/connect:3.8.0.Final
# Only MongoDB is used. The other connectors slow down the start and bring security holes of their own
RUN find /kafka/connect -mindepth 1 -maxdepth 1 ! -name debezium-connector-mongodb -exec rm -r {} + && \
    rm -r /kafka/external_libs/*
ADD --chown=1001:1001 --chmod=644 \
    --checksum=sha256:7d61f737fd661610ccc14aea79764faa1ea94a340cbc8f0029b3d2edea3d80c1 \
    https://repo1.maven.org/maven2/io/prometheus/jmx/jmx_prometheus_javaagent/1.0.1/jmx_prometheus_javaagent-1.0.1.jar \
    /kafka/libs/

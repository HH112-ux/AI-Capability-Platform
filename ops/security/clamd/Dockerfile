# Required: approved ClamAV base image, preferably pinned by sha256 digest.
ARG CLAMAV_BASE
FROM ${CLAMAV_BASE}

USER root
RUN addgroup --system --gid 10001 clawshare \
    && install -d -o clamav -g clawshare -m 2770 /run/clamav \
    && chown -R clamav:clawshare /var/log/clamav /var/lib/clamav

COPY clamd.conf /etc/clamav/clamd.conf
RUN chmod 0644 /etc/clamav/clamd.conf
USER 100:10001

# The base image's /init waits only for clamd.sock or /tmp/clamd.sock. Start
# clamd directly so the hardened LocalSocket path has no startup timeout.
ENTRYPOINT ["clamd", "--foreground", "--config-file=/etc/clamav/clamd.conf"]
